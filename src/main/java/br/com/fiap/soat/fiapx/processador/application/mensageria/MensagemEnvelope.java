package br.com.fiap.soat.fiapx.processador.application.mensageria;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

/**
 * Envelope comum de todas as mensagens (contrato {@code envelope.schema.json} do fiapx-arquitetura).
 * Campos opcionais nulos não são serializados, porque o schema não aceita null, e o occurredAt sai
 * sempre como texto ISO-8601, qualquer que seja a configuração do ObjectMapper.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record MensagemEnvelope(
        UUID messageId,
        String type,
        int version,
        String producer,
        UUID videoId,
        String correlationId,
        UUID causationId,
        @JsonFormat(shape = JsonFormat.Shape.STRING) Instant occurredAt,
        String traceparent,
        JsonNode payload) {
}
