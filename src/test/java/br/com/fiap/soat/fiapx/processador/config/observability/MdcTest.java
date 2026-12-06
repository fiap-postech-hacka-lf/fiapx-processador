package br.com.fiap.soat.fiapx.processador.config.observability;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.slf4j.spi.LoggingEventBuilder;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class MdcTest {

    @AfterEach
    void limpar() {
        MDC.clear();
    }

    @Test
    void abreEscopoIgnorandoNulosERestauraNoFechamento() {
        MDC.put(Mdc.CORRELATION_ID, "anterior");
        UUID videoId = UUID.randomUUID();
        Map<String, Object> valores = new HashMap<>();
        valores.put(Mdc.CORRELATION_ID, "novo");
        valores.put(Mdc.VIDEO_ID, videoId);
        valores.put(Mdc.MESSAGE_ID, null);

        try (Mdc.Escopo ignored = Mdc.abrir(valores)) {
            assertThat(MDC.get(Mdc.CORRELATION_ID)).isEqualTo("novo");
            assertThat(MDC.get(Mdc.VIDEO_ID)).isEqualTo(videoId.toString());
            assertThat(MDC.get(Mdc.MESSAGE_ID)).isNull();
        }

        assertThat(MDC.get(Mdc.CORRELATION_ID)).isEqualTo("anterior");
        assertThat(MDC.get(Mdc.VIDEO_ID)).isNull();
    }

    @Test
    void parChaveValorSoEntraNoLogQuandoOMdcNaoTemAChave() {
        LoggingEventBuilder evento = mock(LoggingEventBuilder.class);

        Mdc.comChaveAusente(evento, Mdc.VIDEO_ID, "v1");
        MDC.put(Mdc.VIDEO_ID, "v2");
        Mdc.comChaveAusente(evento, Mdc.VIDEO_ID, "v3");

        verify(evento).addKeyValue(Mdc.VIDEO_ID, (Object) "v1");
        verify(evento, never()).addKeyValue(Mdc.VIDEO_ID, (Object) "v3");
    }

    @Test
    void correlationIdLeDoMdc() {
        assertThat(Mdc.correlationId()).isNull();
        MDC.put(Mdc.CORRELATION_ID, "corr-1");
        assertThat(Mdc.correlationId()).isEqualTo("corr-1");
    }
}
