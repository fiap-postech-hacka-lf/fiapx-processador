package br.com.fiap.soat.fiapx.processador.application.mensageria;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;

import java.util.List;

/**
 * Campo {@code traceparent} do envelope: grava o span atual e restaura o contexto na publicação do
 * outbox e no consumo, quando a propagação automática se perde.
 */
public final class ContextoRastreamento {

    private static final String CAMPO = "traceparent";

    private static final TextMapGetter<String> GETTER = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(String carrier) {
            return List.of(CAMPO);
        }

        @Override
        public String get(String carrier, String key) {
            return CAMPO.equals(key) ? carrier : null;
        }
    };

    private ContextoRastreamento() {
    }

    /** @return o traceparent W3C do span atual, ou null se não houver span válido */
    public static String traceparentAtual() {
        SpanContext span = Span.current().getSpanContext();
        if (!span.isValid()) {
            return null;
        }
        return "00-" + span.getTraceId() + "-" + span.getSpanId() + "-" + span.getTraceFlags().asHex();
    }

    /** @return o contexto descrito pelo traceparent, ou {@link Context#root()} se faltar ou for inválido */
    public static Context de(String traceparent) {
        if (traceparent == null) {
            return Context.root();
        }
        return W3CTraceContextPropagator.getInstance().extract(Context.root(), traceparent, GETTER);
    }
}
