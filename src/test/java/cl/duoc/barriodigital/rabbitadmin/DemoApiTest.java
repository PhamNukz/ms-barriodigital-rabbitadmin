package cl.duoc.barriodigital.rabbitadmin;

import cl.duoc.barriodigital.rabbitadmin.web.DemoController;
import cl.duoc.barriodigital.rabbitadmin.web.DemoController.Publicacion;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class DemoApiTest {

    private final RabbitTemplate rabbit = mock(RabbitTemplate.class);
    private final DemoController demo =
            new DemoController(rabbit, new ObjectMapper(), "http://localhost:15672", "u", "p");

    private String enviado(String exchange, String routingKey) {
        ArgumentCaptor<Message> m = ArgumentCaptor.forClass(Message.class);
        verify(rabbit).send(eq(exchange), eq(routingKey), m.capture());
        return new String(m.getValue().getBody());
    }

    @Test
    void definitivoVaSinTramiteIdParaCaerEnLaDlq() throws Exception {
        demo.publicar(new Publicacion("email", "definitivo", "direct"));
        assertThat(enviado("cmd.direct", "email.send")).doesNotContain("tramiteId", "destinatario");
    }

    @Test
    void reintentosPideLaFallaSimuladaPorElTopic() throws Exception {
        demo.publicar(new Publicacion("crew", "reintentos", "topic"));
        assertThat(enviado("cmd.topic", "crew.panel.prueba")).contains("\"simularFalla\":true", "tramiteId");
    }

    @Test
    void rechazaColasQueNoSonDeLaDemo() {
        assertThatThrownBy(() -> demo.publicar(new Publicacion("otra", "ok", "direct")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
