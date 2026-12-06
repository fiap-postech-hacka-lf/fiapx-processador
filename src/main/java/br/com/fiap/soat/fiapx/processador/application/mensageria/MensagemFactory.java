package br.com.fiap.soat.fiapx.processador.application.mensageria;

import br.com.fiap.soat.fiapx.processador.config.observability.Mdc;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.UUID;

/**
 * Cria envelopes com messageId novo e o contexto da execução atual: producer = nome da aplicação,
 * correlationId do MDC (requisição HTTP ou mensagem em processamento), causationId = messageId da
 * mensagem em processamento e traceparent do span atual (nulo sem o agente OpenTelemetry).
 */
@Component
public class MensagemFactory {

    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final String producer;

    public MensagemFactory(ObjectMapper objectMapper, Clock clock,
                           @Value("${spring.application.name}") String producer) {
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.producer = producer;
    }

    public MensagemEnvelope criar(String tipo, int versao, UUID videoId, Object payload) {
        return new MensagemEnvelope(
                UUID.randomUUID(),
                tipo,
                versao,
                producer,
                videoId,
                correlationId(),
                uuidDoMdc(Mdc.MESSAGE_ID),
                clock.instant(),
                ContextoRastreamento.traceparentAtual(),
                objectMapper.valueToTree(payload));
    }

    /** Igual a {@link #criar(String, int, UUID, Object)}, herdando o videoId da mensagem em processamento. */
    public MensagemEnvelope criar(String tipo, int versao, Object payload) {
        return criar(tipo, versao, uuidDoMdc(Mdc.VIDEO_ID), payload);
    }

    private static String correlationId() {
        String atual = Mdc.correlationId();
        return atual != null ? atual : UUID.randomUUID().toString();
    }

    private static UUID uuidDoMdc(String chave) {
        String valor = MDC.get(chave);
        if (valor == null) {
            return null;
        }
        try {
            return UUID.fromString(valor);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
