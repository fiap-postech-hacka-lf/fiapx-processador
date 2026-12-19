package br.com.fiap.soat.fiapx.processador.adapters.in.messaging;

import br.com.fiap.soat.fiapx.processador.application.mensageria.MensagemEnvelope;
import br.com.fiap.soat.fiapx.processador.domain.processamento.JobProcessamento;
import br.com.fiap.soat.fiapx.processador.domain.processamento.PayloadInvalidoException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

/**
 * Corpo da mensagem → {@link JobProcessamento}. Três desfechos para o consumidor: um job, uma mensagem a
 * ignorar (tipo ou versão que este serviço não conhece: apaga) ou uma mensagem recusada (envelope ou payload
 * fora do contrato: não apaga, e a fila a manda para a DLQ no 3º recebimento).
 */
@Component
public class JobMensagemMapper {

    static final String TIPO = "VideoProntoParaProcessar";
    static final int VERSAO = 1;

    public sealed interface Mapeamento permits Job, Ignorar, Recusada {
    }

    public record Job(MensagemEnvelope envelope, JobProcessamento job) implements Mapeamento {
    }

    public record Ignorar(MensagemEnvelope envelope) implements Mapeamento {
    }

    /** Sem o corpo: ele pode trazer dado do usuário. */
    public record Recusada(String motivo, MensagemEnvelope envelope) implements Mapeamento {
    }

    private final ObjectMapper objectMapper;

    public JobMensagemMapper(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public Mapeamento mapear(String corpo) {
        MensagemEnvelope envelope;
        try {
            envelope = objectMapper.readValue(corpo, MensagemEnvelope.class);
        } catch (JsonProcessingException | RuntimeException e) {
            return new Recusada("json_invalido", null);
        }
        if (envelope == null || envelope.messageId() == null || envelope.type() == null || envelope.version() < 1
                || envelope.correlationId() == null || envelope.payload() == null) {
            return new Recusada("envelope_incompleto", envelope);
        }
        if (!TIPO.equals(envelope.type()) || envelope.version() != VERSAO) {
            return new Ignorar(envelope);
        }
        try {
            JsonNode p = envelope.payload();
            JobProcessamento job = JobProcessamento.de(texto(p, "videoId"), texto(p, "usuarioId"),
                    inteiro(p, "tentativa"), texto(p, "chaveVideo"), texto(p, "formato"),
                    p.hasNonNull("tamanhoBytes") && p.get("tamanhoBytes").canConvertToLong()
                            ? p.get("tamanhoBytes").asLong() : null,
                    inteiro(p, "fps"));
            return new Job(envelope, job);
        } catch (PayloadInvalidoException e) {
            return new Recusada("payload_fora_do_contrato", envelope);
        }
    }

    private static String texto(JsonNode p, String campo) {
        return p.hasNonNull(campo) && p.get(campo).isTextual() ? p.get(campo).asText() : null;
    }

    private static Integer inteiro(JsonNode p, String campo) {
        return p.hasNonNull(campo) && p.get(campo).canConvertToInt() && p.get(campo).isIntegralNumber()
                ? p.get(campo).asInt() : null;
    }
}
