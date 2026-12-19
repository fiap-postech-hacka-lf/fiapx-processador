package br.com.fiap.soat.fiapx.processador.application.processamento;

import br.com.fiap.soat.fiapx.processador.domain.processamento.CodigoErro;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MetricasProcessamentoTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final MetricasProcessamento metricas = new MetricasProcessamento(registry);

    @Test
    void etapaMedeOTempoEDevolveOResultado() {
        assertThat(metricas.etapa("zip", () -> 42)).isEqualTo(42);

        assertThat(registry.get("fiapx.processamento.etapa").tag("etapa", "zip").timer().count()).isEqualTo(1);
    }

    @Test
    void etapaMedeMesmoQuandoFalha() {
        assertThatThrownBy(() -> metricas.etapa("ffmpeg", () -> {
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(registry.get("fiapx.processamento.etapa").tag("etapa", "ffmpeg").timer().count()).isEqualTo(1);
    }

    @Test
    void duracaoEResultadoUsamAsTagsDoPlano() {
        metricas.duracao("devolvido", Duration.ofSeconds(2));
        metricas.resultado("falhou", CodigoErro.SEM_FRAMES);
        metricas.resultado("concluido", null);

        assertThat(registry.get("fiapx.processamento.duracao").tag("resultado", "devolvido").timer().count())
                .isEqualTo(1);
        assertThat(registry.get("fiapx.processamento.resultado").tag("codigo", "SEM_FRAMES").counter().count())
                .isEqualTo(1);
        assertThat(registry.get("fiapx.processamento.resultado").tag("codigo", "NENHUM").counter().count())
                .isEqualTo(1);
    }

    @Test
    void contadoresDeFormatoDivergenteEHeartbeat() {
        metricas.formatoDivergente();
        metricas.heartbeatFalhou();
        metricas.heartbeatFalhou();

        assertThat(registry.get("fiapx.processamento.formato_divergente").counter().count()).isEqualTo(1);
        assertThat(registry.get("fiapx.processamento.heartbeat_falhou").counter().count()).isEqualTo(2);
    }
}
