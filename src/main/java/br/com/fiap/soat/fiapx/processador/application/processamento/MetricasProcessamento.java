package br.com.fiap.soat.fiapx.processador.application.processamento;

import br.com.fiap.soat.fiapx.processador.domain.processamento.CodigoErro;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.function.Supplier;

/** As métricas da seção 3.5 do plano (a F9 monta o dashboard em cima delas). */
@Component
public class MetricasProcessamento {

    static final String DURACAO = "fiapx.processamento.duracao";
    static final String ETAPA = "fiapx.processamento.etapa";
    static final String RESULTADO = "fiapx.processamento.resultado";
    static final String FORMATO_DIVERGENTE = "fiapx.processamento.formato_divergente";
    static final String HEARTBEAT_FALHOU = "fiapx.processamento.heartbeat_falhou";

    private final MeterRegistry registry;

    public MetricasProcessamento(MeterRegistry registry) {
        this.registry = registry;
    }

    /** Roda a etapa ({@code download}, {@code ffprobe}, {@code ffmpeg}, {@code zip}) e mede o tempo, mesmo se falhar. */
    public <T> T etapa(String etapa, Supplier<T> trabalho) {
        Timer.Sample amostra = Timer.start(registry);
        try {
            return trabalho.get();
        } finally {
            amostra.stop(Timer.builder(ETAPA).tag("etapa", etapa).register(registry));
        }
    }

    /** @param resultado {@code concluido}, {@code falhou} ou {@code devolvido} */
    public void duracao(String resultado, Duration duracao) {
        Timer.builder(DURACAO).tag("resultado", resultado)
                .publishPercentileHistogram().register(registry).record(duracao);
    }

    public void resultado(String resultado, CodigoErro codigo) {
        Counter.builder(RESULTADO).tag("resultado", resultado)
                .tag("codigo", codigo == null ? "NENHUM" : codigo.name()).register(registry).increment();
    }

    public void formatoDivergente() {
        registry.counter(FORMATO_DIVERGENTE).increment();
    }

    public void heartbeatFalhou() {
        registry.counter(HEARTBEAT_FALHOU).increment();
    }
}
