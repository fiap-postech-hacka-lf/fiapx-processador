package br.com.fiap.soat.fiapx.processador.adapters.in.messaging;

import br.com.fiap.soat.fiapx.processador.adapters.in.messaging.JobMensagemMapper.Ignorar;
import br.com.fiap.soat.fiapx.processador.adapters.in.messaging.JobMensagemMapper.Job;
import br.com.fiap.soat.fiapx.processador.adapters.in.messaging.JobMensagemMapper.Recusada;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class JobMensagemMapperTest {

    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private final JobMensagemMapper mapper = new JobMensagemMapper(objectMapper);

    private ObjectNode exemplo(String nome) throws IOException {
        try (var in = getClass().getResourceAsStream("/contratos/exemplos/" + nome)) {
            return (ObjectNode) objectMapper.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void oExemploDoContratoViraUmJob() throws IOException {
        var resultado = mapper.mapear(exemplo("VideoProntoParaProcessar.v1.json").toString());

        assertThat(resultado).isInstanceOfSatisfying(Job.class, job -> {
            assertThat(job.job().videoId().toString()).isEqualTo("3f1c9a2e-8b7d-4c6e-9f10-2a3b4c5d6e7f");
            assertThat(job.job().formato()).isEqualTo("mp4");
            assertThat(job.envelope().messageId().toString()).isEqualTo("10000000-0000-4000-8000-000000000001");
        });
    }

    @Test
    void usuarioComCaminhoEhRecusado() throws IOException {
        var resultado = mapper.mapear(exemplo("invalidos/VideoProntoParaProcessar.v1.usuario-com-caminho.json").toString());

        assertThat(resultado).isInstanceOfSatisfying(Recusada.class,
                r -> assertThat(r.motivo()).isEqualTo("payload_fora_do_contrato"));
    }

    @Test
    void tipoDesconhecidoEIgnorado() throws IOException {
        ObjectNode envelope = exemplo("VideoProntoParaProcessar.v1.json");
        envelope.put("type", "OutroEvento");

        assertThat(mapper.mapear(envelope.toString())).isInstanceOf(Ignorar.class);
    }

    @Test
    void versaoDesconhecidaEIgnorada() throws IOException {
        ObjectNode envelope = exemplo("VideoProntoParaProcessar.v1.json");
        envelope.put("version", 2);

        assertThat(mapper.mapear(envelope.toString())).isInstanceOf(Ignorar.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"não é json", "[]", "{\"type\":\"VideoProntoParaProcessar\"}", "null", ""})
    void envelopeInvalidoEhRecusado(String corpo) {
        assertThat(mapper.mapear(corpo)).isInstanceOf(Recusada.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"videoId", "usuarioId", "tentativa", "chaveVideo", "formato", "tamanhoBytes", "fps"})
    void campoObrigatorioAusenteNoPayloadEhRecusado(String campo) throws IOException {
        ObjectNode envelope = exemplo("VideoProntoParaProcessar.v1.json");
        ((ObjectNode) envelope.get("payload")).remove(campo);

        assertThat(mapper.mapear(envelope.toString())).isInstanceOfSatisfying(Recusada.class,
                r -> assertThat(r.motivo()).isEqualTo("payload_fora_do_contrato"));
    }

    @Test
    void campoComTipoErradoNoPayloadEhRecusado() throws IOException {
        ObjectNode envelope = exemplo("VideoProntoParaProcessar.v1.json");
        JsonNode payload = envelope.get("payload");
        ((ObjectNode) payload).put("tentativa", "1");
        ((ObjectNode) payload).put("fps", 1.5);

        assertThat(mapper.mapear(envelope.toString())).isInstanceOf(Recusada.class);
    }
}
