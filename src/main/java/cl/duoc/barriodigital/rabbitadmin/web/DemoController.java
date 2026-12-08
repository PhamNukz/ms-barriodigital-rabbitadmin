package cl.duoc.barriodigital.rabbitadmin.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Panel del sistema (solo Admin, como todo /admin/**): estado del cluster,
 * publicacion de comandos de prueba que fallan a proposito y lectura de las DLQ.
 * El cluster y los mensajes solo se ven por la API HTTP de management (puerto 15672), no por AMQP.
 */
@RestController
@RequestMapping("/admin/demo")
public class DemoController {

    /** cola corta -> {routing key del exchange direct, routing key que calza con el patron del topic}. */
    private static final Map<String, String[]> RUTAS = Map.of(
            "email", new String[]{"email.send", "email.panel"},
            "crew", new String[]{"crew.ticket", "crew.panel.prueba"},
            "certificate", new String[]{"certificate.gen", "certificate.panel"});

    private final RabbitTemplate rabbit;
    private final ObjectMapper json;
    private final RestClient management;

    public DemoController(RabbitTemplate rabbit, ObjectMapper json,
                          @Value("${barriodigital.rabbitadmin.management-url}") String url,
                          @Value("${spring.rabbitmq.username}") String usuario,
                          @Value("${spring.rabbitmq.password}") String clave) {
        this.rabbit = rabbit;
        this.json = json;
        this.management = RestClient.builder().baseUrl(url)
                .defaultHeaders(h -> h.setBasicAuth(usuario, clave)).build();
    }

    @GetMapping("/cluster")
    public Map<String, Object> cluster() {
        return Map.of(
                "nodos", leer("/api/nodes?columns=name,running,mem_used,uptime,partitions"),
                "colas", leer("/api/queues?columns=name,type,leader,members,online,messages,consumers,arguments"),
                "exchanges", leer("/api/exchanges?columns=name,type"),
                "bindings", leer("/api/bindings?columns=source,destination,routing_key"));
    }

    public record Publicacion(String cola, String modo, String exchange) {}

    /**
     * modo "ok": se procesa y hace ACK. "reintentos": notify falla 3 veces y recien entonces va a la
     * DLQ. "definitivo": al payload le falta 'tramiteId', va directo a la DLQ.
     */
    @PostMapping("/publicar")
    public Map<String, Object> publicar(@RequestBody Publicacion p) throws JsonProcessingException {
        String[] claves = ruta(p.cola());
        if (!List.of("ok", "reintentos", "definitivo").contains(String.valueOf(p.modo()))) {
            throw new IllegalArgumentException("modo debe ser ok, reintentos o definitivo");
        }
        boolean topic = "topic".equals(p.exchange());
        String exchange = topic ? "cmd.topic" : "cmd.direct";
        String routingKey = claves[topic ? 1 : 0];

        // Sin 'destinatario': nunca se envia un correo real desde el panel.
        Map<String, Object> data = new HashMap<>(Map.of("tipoNotificacion", "PRUEBA", "motivo", "prueba desde el panel", "origen", "Panel Sistema"));
        if (!"definitivo".equals(p.modo())) data.put("tramiteId", "PRUEBA");
        if ("reintentos".equals(p.modo())) data.put("simularFalla", true);

        String eventId = "prueba-" + UUID.randomUUID();
        Map<String, Object> sobre = Map.of("type", routingKey, "eventId", eventId,
                "timestamp", Instant.now().toString(), "traceId", eventId, "correlationId", "PRUEBA", "data", data);
        rabbit.send(exchange, routingKey, MessageBuilder
                .withBody(json.writeValueAsString(sobre).getBytes(StandardCharsets.UTF_8))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .build());
        return Map.of("eventId", eventId, "exchange", exchange, "routingKey", routingKey, "mensaje", sobre);
    }

    /**
     * Lee la DLQ entera sin sacar nada (los mensajes se devuelven a la cola). La API entrega
     * primero los mas antiguos, asi que se piden muchos: con pocos, los nuevos no se verian.
     * ponytail: tope de 1000; la pantalla avisa si hay mas.
     */
    @GetMapping("/dlq/{cola}")
    public Object dlq(@PathVariable String cola) {
        ruta(cola);
        return management.post().uri("/api/queues/{vhost}/{nombre}/get", "/", "q.cmd." + cola + ".dlq")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("count", 1000, "ackmode", "ack_requeue_true", "encoding", "auto"))
                .retrieve().body(Object.class);
    }

    private static String[] ruta(String cola) {
        String[] claves = cola == null ? null : RUTAS.get(cola);
        if (claves == null) throw new IllegalArgumentException("cola debe ser email, crew o certificate");
        return claves;
    }

    private Object leer(String path) {
        return management.get().uri(path).retrieve().body(Object.class);
    }
}
