package br.com.fiap.soat.fiapx.processador.adapters.in.messaging;

import br.com.fiap.soat.fiapx.processador.application.mensageria.MensagemEnvelope;
import br.com.fiap.soat.fiapx.processador.application.mensageria.ProcessadorMensagem;
import br.com.fiap.soat.fiapx.processador.config.observability.Mdc;
import br.com.fiap.soat.fiapx.processador.support.IntegracaoTest;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.trace.Span;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * Consumidor com uma fila própria e um ProcessadorMensagem de teste (independe da variante).
 * A idempotência ponta a ponta fica no ProcessadorMensagemSqlIT.
 */
class SqsConsumidorIT extends IntegracaoTest {

    private static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";

    @Autowired
    private ObjectMapper objectMapper;

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final List<MensagemEnvelope> processadas = new CopyOnWriteArrayList<>();
    private final List<Map<String, String>> mdcDurante = new CopyOnWriteArrayList<>();
    private final List<String> traceDurante = new CopyOnWriteArrayList<>();
    private volatile boolean falhar;
    private String fila;
    private SqsConsumidor consumidor;

    @BeforeEach
    void iniciar() {
        fila = criarFila("consumidor");
        ProcessadorMensagem processador = envelope -> {
            mdcDurante.add(MDC.getCopyOfContextMap());
            traceDurante.add(Span.current().getSpanContext().getTraceId());
            processadas.add(envelope);
            if (falhar) {
                throw new IllegalStateException("falha de teste");
            }
        };
        consumidor = consumidor(processador, List.of(fila));
        consumidor.start();
    }

    @AfterEach
    void parar() {
        consumidor.stop();
        SQS.deleteQueue(r -> r.queueUrl(fila));
    }

    @Test
    void sucessoApagaAMensagemEAbreOContextoDoEnvelope() throws Exception {
        MensagemEnvelope envelope = envelope();
        enviar(objectMapper.writeValueAsString(envelope));

        await().until(() -> processadas.size() == 1 && mensagensNaFila(fila) == 0);

        assertThat(processadas.getFirst()).isEqualTo(envelope);
        assertThat(mdcDurante.getFirst())
                .containsEntry(Mdc.CORRELATION_ID, "corr-consumidor")
                .containsEntry(Mdc.MESSAGE_ID, envelope.messageId().toString())
                .containsEntry(Mdc.VIDEO_ID, envelope.videoId().toString());
        assertThat(traceDurante).containsExactly(TRACE_ID);
        assertThat(registry.get(SqsConsumidor.METRICA_ATRASO).tag("tipo", "TesteConsumidor").timer().count())
                .isEqualTo(1);
    }

    @Test
    void falhaNoProcessamentoNaoApagaAMensagem() throws Exception {
        falhar = true;
        enviar(objectMapper.writeValueAsString(envelope()));

        await().until(() -> processadas.size() == 1);

        assertThat(mensagensEmVoo(fila)).isEqualTo(1);
    }

    @Test
    void jsonInvalidoNaoChegaNoProcessadorENaoEApagado() {
        enviar("isto nao e json");

        await().until(() -> mensagensEmVoo(fila) == 1);

        assertThat(processadas).isEmpty();
    }

    @Test
    void envelopeSemOsObrigatoriosNaoChegaNoProcessadorENaoEApagado() {
        enviar("{\"type\":\"TesteConsumidor\",\"version\":1}");

        await().until(() -> mensagensEmVoo(fila) == 1);

        assertThat(processadas).isEmpty();
    }

    @Test
    void stopEncerraOsLacos() {
        assertThat(consumidor.isRunning()).isTrue();

        consumidor.stop();

        assertThat(consumidor.isRunning()).isFalse();
    }

    @Test
    void semProcessadorOuSemFilasNaoInicia() {
        SqsConsumidor semProcessador = consumidor(null, List.of(fila));
        SqsConsumidor semFilas = consumidor(envelope -> { }, List.of(""));

        semProcessador.start();
        semFilas.start();

        assertThat(semProcessador.isRunning()).isFalse();
        assertThat(semFilas.isRunning()).isFalse();
    }

    @Test
    void maximoDeMensagensForaDoLimiteDoSqsImpedeASubida() {
        List<String> filas = List.of();

        assertThatThrownBy(() -> new SqsConsumidor.Ajustes(filas, 11, 1, 30))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private SqsConsumidor consumidor(ProcessadorMensagem processador, List<String> filas) {
        return new SqsConsumidor(SQS, objectMapper, processador, registry, Clock.systemUTC(),
                new SqsConsumidor.Ajustes(filas, 1, 1, 30));
    }

    private void enviar(String corpo) {
        SQS.sendMessage(r -> r.queueUrl(fila).messageBody(corpo));
    }

    private MensagemEnvelope envelope() {
        return new MensagemEnvelope(UUID.randomUUID(), "TesteConsumidor", 1, "fiapx-teste", UUID.randomUUID(),
                "corr-consumidor", null, Instant.parse("2026-12-05T12:00:00Z"),
                "00-" + TRACE_ID + "-b7ad6b7169203331-01",
                objectMapper.createObjectNode().put("campo", "valor"));
    }
}
