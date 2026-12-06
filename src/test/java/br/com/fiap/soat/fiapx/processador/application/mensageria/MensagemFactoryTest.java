package br.com.fiap.soat.fiapx.processador.application.mensageria;

import br.com.fiap.soat.fiapx.processador.config.observability.Mdc;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Scope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class MensagemFactoryTest {

    private static final Instant AGORA = Instant.parse("2026-12-05T12:00:00Z");
    private static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    private static final String SPAN_ID = "b7ad6b7169203331";

    private final ObjectMapper objectMapper = Jackson2ObjectMapperBuilder.json().build();
    private final MensagemFactory factory =
            new MensagemFactory(objectMapper, Clock.fixed(AGORA, ZoneOffset.UTC), "fiapx-videos");

    @AfterEach
    void limparMdc() {
        MDC.clear();
    }

    @Test
    void herdaContextoDaMensagemEmProcessamento() {
        UUID origem = UUID.randomUUID();
        UUID videoId = UUID.randomUUID();
        MDC.put(Mdc.CORRELATION_ID, "corr-123");
        MDC.put(Mdc.MESSAGE_ID, origem.toString());
        MDC.put(Mdc.VIDEO_ID, videoId.toString());

        MensagemEnvelope envelope = factory.criar("VideoFalhou", 1, Map.of("videoId", videoId));

        assertThat(envelope.messageId()).isNotNull().isNotEqualTo(origem);
        assertThat(envelope.type()).isEqualTo("VideoFalhou");
        assertThat(envelope.version()).isEqualTo(1);
        assertThat(envelope.producer()).isEqualTo("fiapx-videos");
        assertThat(envelope.videoId()).isEqualTo(videoId);
        assertThat(envelope.correlationId()).isEqualTo("corr-123");
        assertThat(envelope.causationId()).isEqualTo(origem);
        assertThat(envelope.occurredAt()).isEqualTo(AGORA);
        assertThat(envelope.payload().get("videoId").asText()).isEqualTo(videoId.toString());
    }

    @Test
    void semContextoGeraCorrelationIdENaoTemCausaNemVideo() {
        MensagemEnvelope envelope = factory.criar("X", 1, Map.of());

        assertThat(UUID.fromString(envelope.correlationId())).isNotNull();
        assertThat(envelope.causationId()).isNull();
        assertThat(envelope.videoId()).isNull();
        assertThat(envelope.traceparent()).isNull();
    }

    @Test
    void videoIdExplicitoPrevaleceSobreOMdc() {
        UUID videoId = UUID.randomUUID();
        MDC.put(Mdc.VIDEO_ID, UUID.randomUUID().toString());

        MensagemEnvelope envelope = factory.criar("X", 2, videoId, Map.of());

        assertThat(envelope.videoId()).isEqualTo(videoId);
        assertThat(envelope.version()).isEqualTo(2);
    }

    @Test
    void valorDoMdcQueNaoEUuidEIgnorado() {
        MDC.put(Mdc.MESSAGE_ID, "nao-e-uuid");

        assertThat(factory.criar("X", 1, Map.of()).causationId()).isNull();
    }

    @Test
    void preencheTraceparentComOSpanAtualEOEnvelopeORestaura() {
        SpanContext span = SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault());
        String traceparent;
        try (Scope ignored = Span.wrap(span).makeCurrent()) {
            traceparent = factory.criar("X", 1, Map.of()).traceparent();
        }

        assertThat(traceparent).isEqualTo("00-" + TRACE_ID + "-" + SPAN_ID + "-01");
        SpanContext restaurado = Span.fromContext(ContextoRastreamento.de(traceparent)).getSpanContext();
        assertThat(restaurado.getTraceId()).isEqualTo(TRACE_ID);
        assertThat(restaurado.getSpanId()).isEqualTo(SPAN_ID);
    }

    @Test
    void traceparentAusenteOuInvalidoViraContextoVazio() {
        assertThat(Span.fromContext(ContextoRastreamento.de(null)).getSpanContext().isValid()).isFalse();
        assertThat(Span.fromContext(ContextoRastreamento.de("lixo")).getSpanContext().isValid()).isFalse();
    }
}
