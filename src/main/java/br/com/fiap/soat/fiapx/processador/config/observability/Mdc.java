package br.com.fiap.soat.fiapx.processador.config.observability;

import org.slf4j.MDC;
import org.slf4j.spi.LoggingEventBuilder;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Chaves de MDC usadas nos logs estruturados e helpers para abrir e fechar escopos.
 * O correlationId acompanha a requisição HTTP e as mensagens derivadas dela.
 */
public final class Mdc {

    public static final String CORRELATION_ID = "correlationId";
    public static final String MESSAGE_ID = "messageId";
    public static final String VIDEO_ID = "videoId";
    public static final String TENTATIVA = "tentativa";
    public static final String RECEBIMENTO = "recebimento";

    private Mdc() {
    }

    public static String correlationId() {
        return MDC.get(CORRELATION_ID);
    }

    /**
     * Acrescenta o par ao evento de log só quando o MDC ainda não tem a chave. O encoder estruturado
     * escreve o MDC e os pares chave-valor no mesmo objeto JSON e descarta a linha inteira se uma chave
     * se repetir (é o caso do {@code videoId} durante o consumo).
     */
    public static LoggingEventBuilder comChaveAusente(LoggingEventBuilder evento, String chave, Object valor) {
        return MDC.get(chave) == null ? evento.addKeyValue(chave, valor) : evento;
    }

    /**
     * Coloca os valores não nulos no MDC e devolve um escopo que restaura os valores
     * anteriores no {@code close()}. Uso: {@code try (var ignored = Mdc.abrir(Map.of(...))) { ... }}.
     */
    public static Escopo abrir(Map<String, ?> valores) {
        Map<String, String> anteriores = new HashMap<>();
        Map<String, String> novos = new LinkedHashMap<>();
        valores.forEach((chave, valor) -> {
            if (valor != null) {
                anteriores.put(chave, MDC.get(chave));
                novos.put(chave, valor.toString());
            }
        });
        novos.forEach(MDC::put);
        return new Escopo(anteriores);
    }

    public static final class Escopo implements AutoCloseable {

        private final Map<String, String> anteriores;

        private Escopo(Map<String, String> anteriores) {
            this.anteriores = anteriores;
        }

        @Override
        public void close() {
            anteriores.forEach((chave, valor) -> {
                if (valor == null) {
                    MDC.remove(chave);
                } else {
                    MDC.put(chave, valor);
                }
            });
        }
    }
}
