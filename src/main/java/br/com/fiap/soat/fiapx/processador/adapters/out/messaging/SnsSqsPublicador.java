package br.com.fiap.soat.fiapx.processador.adapters.out.messaging;

import br.com.fiap.soat.fiapx.processador.application.mensageria.MensagemEnvelope;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;

import java.util.Map;

/**
 * Publica um envelope no destino lógico: ARN de tópico vai para o SNS e URL de fila vai direto para o
 * SQS. Os atributos de mensagem {@code type} e {@code version} acompanham os dois casos (as assinaturas
 * filtram pelo {@code type}; com raw delivery o SNS repassa os atributos para a fila).
 */
@Component
public class SnsSqsPublicador {

    static final String ATRIBUTO_TIPO = "type";
    static final String ATRIBUTO_VERSAO = "version";

    private final SnsClient sns;
    private final SqsClient sqs;
    private final DestinosMensageria destinos;
    private final ObjectMapper objectMapper;

    public SnsSqsPublicador(SnsClient sns, SqsClient sqs, DestinosMensageria destinos, ObjectMapper objectMapper) {
        this.sns = sns;
        this.sqs = sqs;
        this.destinos = destinos;
        this.objectMapper = objectMapper;
    }

    /** Publicação direta (sem outbox). */
    public void publicar(String destino, MensagemEnvelope envelope) {
        try {
            publicar(destino, envelope.type(), envelope.version(), objectMapper.writeValueAsString(envelope));
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Envelope não serializável: " + envelope.type(), e);
        }
    }

    /** Publica o envelope já serializado, sem alterá-lo. */
    public void publicar(String destino, String tipo, int versao, String envelopeJson) {
        String endereco = destinos.resolver(destino);
        if (endereco.startsWith("arn:aws:sns:")) {
            sns.publish(r -> r.topicArn(endereco).message(envelopeJson).messageAttributes(Map.of(
                    ATRIBUTO_TIPO, atributoSns("String", tipo),
                    ATRIBUTO_VERSAO, atributoSns("Number", Integer.toString(versao)))));
        } else if (endereco.startsWith("http://") || endereco.startsWith("https://")) {
            sqs.sendMessage(r -> r.queueUrl(endereco).messageBody(envelopeJson).messageAttributes(Map.of(
                    ATRIBUTO_TIPO, atributoSqs("String", tipo),
                    ATRIBUTO_VERSAO, atributoSqs("Number", Integer.toString(versao)))));
        } else {
            throw new IllegalStateException("Destino " + destino + " não é ARN de tópico SNS nem URL de fila SQS");
        }
    }

    private static software.amazon.awssdk.services.sns.model.MessageAttributeValue atributoSns(String tipo,
                                                                                              String valor) {
        return software.amazon.awssdk.services.sns.model.MessageAttributeValue.builder()
                .dataType(tipo).stringValue(valor).build();
    }

    private static software.amazon.awssdk.services.sqs.model.MessageAttributeValue atributoSqs(String tipo,
                                                                                              String valor) {
        return software.amazon.awssdk.services.sqs.model.MessageAttributeValue.builder()
                .dataType(tipo).stringValue(valor).build();
    }
}
