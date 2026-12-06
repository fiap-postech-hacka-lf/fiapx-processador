package br.com.fiap.soat.fiapx.processador.adapters.out.messaging;

import br.com.fiap.soat.fiapx.processador.application.mensageria.MensagemEnvelope;
import br.com.fiap.soat.fiapx.processador.application.mensageria.MensagemFactory;
import br.com.fiap.soat.fiapx.processador.support.IntegracaoTest;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import software.amazon.awssdk.services.sqs.model.Message;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

class SnsSqsPublicadorIT extends IntegracaoTest {

    @Autowired
    private SnsSqsPublicador publicador;

    @Autowired
    private MensagemFactory factory;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void publicacaoNoTopicoChegaRawNaFilaAssinadaComOsAtributos() throws Exception {
        MensagemEnvelope envelope = factory.criar("TesteTopico", 1, UUID.randomUUID(), Map.of("campo", "valor"));

        publicador.publicar("teste-eventos", envelope);

        Message recebida = aguardar(MENSAGERIA.filaAssinante(), envelope.messageId().toString());
        assertThat(recebida.body()).isEqualTo(objectMapper.writeValueAsString(envelope));
        assertThat(recebida.messageAttributes().get("type").stringValue()).isEqualTo("TesteTopico");
        assertThat(recebida.messageAttributes().get("version").stringValue()).isEqualTo("1");
        assertThat(recebida.messageAttributes().get("version").dataType()).isEqualTo("Number");
    }

    @Test
    void urlDeFilaPublicaDiretoNoSqsComOsAtributos() {
        publicador.publicar("teste-fila", "TesteFila", 2, "{\"messageId\":\"direto\"}");

        Message recebida = aguardar(MENSAGERIA.filaDireta(), "direto");
        assertThat(recebida.body()).isEqualTo("{\"messageId\":\"direto\"}");
        assertThat(recebida.messageAttributes().get("type").stringValue()).isEqualTo("TesteFila");
        assertThat(recebida.messageAttributes().get("version").stringValue()).isEqualTo("2");
    }

    @Test
    void destinoNaoConfiguradoFalha() {
        assertThatThrownBy(() -> publicador.publicar("nao-existe", "X", 1, "{}"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.messaging.destinos.nao-existe");
    }

    @Test
    void destinoQueNaoEArnNemUrlFalha() {
        SnsSqsPublicador comDestinoInvalido = new SnsSqsPublicador(SNS, SQS,
                new DestinosMensageria(Map.of("errado", "fiapx-video-eventos")), objectMapper);

        assertThatThrownBy(() -> comDestinoInvalido.publicar("errado", "X", 1, "{}"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("não é ARN");
    }

    private static Message aguardar(String fila, String trecho) {
        List<Message> encontradas = new ArrayList<>();
        await().until(() -> {
            receber(fila).stream().filter(m -> m.body().contains(trecho)).forEach(encontradas::add);
            return !encontradas.isEmpty();
        });
        return encontradas.getFirst();
    }
}
