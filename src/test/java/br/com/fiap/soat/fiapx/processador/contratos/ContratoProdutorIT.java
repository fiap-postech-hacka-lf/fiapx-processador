package br.com.fiap.soat.fiapx.processador.contratos;

import br.com.fiap.soat.fiapx.processador.adapters.out.armazenamento.S3ArmazenamentoAdapter;
import br.com.fiap.soat.fiapx.processador.adapters.out.disco.AreaTrabalhoAdapter;
import br.com.fiap.soat.fiapx.processador.adapters.out.ffmpeg.FfmpegExtratorAdapter;
import br.com.fiap.soat.fiapx.processador.adapters.out.messaging.EventosProcessamentoAdapter;
import br.com.fiap.soat.fiapx.processador.application.processamento.MetricasProcessamento;
import br.com.fiap.soat.fiapx.processador.application.processamento.ProcessarVideoUseCase;
import br.com.fiap.soat.fiapx.processador.application.processamento.port.ArmazenamentoPort;
import br.com.fiap.soat.fiapx.processador.config.observability.Mdc;
import br.com.fiap.soat.fiapx.processador.domain.processamento.Desfecho;
import br.com.fiap.soat.fiapx.processador.domain.processamento.JobProcessamento;
import br.com.fiap.soat.fiapx.processador.domain.processamento.Recebimento;
import br.com.fiap.soat.fiapx.processador.support.IntegracaoTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.unit.DataSize;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.sqs.model.Message;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Contrato do produtor: os 3 eventos gerados pelo <b>código de produção</b> (caso de uso + adapter de eventos +
 * SNS), capturados na fila assinante, validam contra os schemas do fiapx-arquitetura. Também confere as
 * métricas da seção 3.5 depois de um job de sucesso e de um de falha.
 */
class ContratoProdutorIT extends IntegracaoTest {

    private static final String USUARIO = "a4c8e4d8-1071-4f2a-9b1c-2d3e4f5a6b7c";
    private static final UUID MENSAGEM = UUID.fromString("10000000-0000-4000-8000-000000000001");

    @Autowired ObjectMapper objectMapper;
    @Autowired AreaTrabalhoAdapter area;
    @Autowired FfmpegExtratorAdapter ffmpeg;
    @Autowired S3ArmazenamentoAdapter s3Adapter;
    @Autowired EventosProcessamentoAdapter eventos;
    @Autowired MetricasProcessamento metricas;
    @Autowired MeterRegistry registry;
    @Autowired Clock clock;

    @BeforeEach
    void preparar() {
        receber(MENSAGERIA.filaAssinante());
        MDC.put(Mdc.CORRELATION_ID, "5d9e3b1a-2c4f-4e6a-8b7c-9d0e1f2a3b4c");
        MDC.put(Mdc.MESSAGE_ID, MENSAGEM.toString());
    }

    @AfterEach
    void limparMdc() {
        MDC.clear();
    }

    private ProcessarVideoUseCase useCase(ArmazenamentoPort armazenamento) {
        return new ProcessarVideoUseCase(armazenamento, ffmpeg, eventos, area, metricas, clock,
                Duration.ofMinutes(5), Duration.ofSeconds(1), Duration.ofSeconds(30), DataSize.ofMegabytes(1));
    }

    private JobProcessamento enviar(String fixture) throws IOException {
        UUID videoId = UUID.randomUUID();
        String chave = "videos/" + USUARIO + "/" + videoId + "/original.mp4";
        S3.putObject(r -> r.bucket(BUCKET).key(chave),
                RequestBody.fromFile(new ClassPathResource("fixtures/" + fixture).getFile()));
        MDC.put(Mdc.VIDEO_ID, videoId.toString());
        return JobProcessamento.de(videoId.toString(), USUARIO, 1, chave, "mp4", 14_266L, 1);
    }

    private List<JsonNode> capturar(int quantidade) throws IOException {
        List<JsonNode> eventos = new ArrayList<>();
        long limite = System.currentTimeMillis() + 15_000;
        while (eventos.size() < quantidade && System.currentTimeMillis() < limite) {
            for (Message m : receber(MENSAGERIA.filaAssinante())) {
                eventos.add(objectMapper.readTree(m.body()));
            }
        }
        assertThat(eventos).hasSize(quantidade);
        return eventos;
    }

    private static void validar(JsonNode evento) {
        String tipo = evento.get("type").asText();
        assertThat(ContratoSchemaTest.validar(tipo + ".v1", evento.toString()))
                .as("o evento " + tipo + " tem de respeitar o schema: " + evento).isEmpty();
    }

    @Test
    void sucessoGeraIniciadoEConcluidoValidosNoContrato() throws IOException {
        JobProcessamento job = enviar("valido-3s.mp4");

        Desfecho desfecho = useCase(s3Adapter).processar(job, new Recebimento(1, 3));

        assertThat(desfecho).isEqualTo(Desfecho.concluido());
        List<JsonNode> eventos = capturar(2);
        eventos.forEach(ContratoProdutorIT::validar);
        assertThat(eventos).extracting(e -> e.get("type").asText())
                .containsExactly("ProcessamentoIniciado", "ProcessamentoConcluido");
        assertThat(eventos).allSatisfy(e -> {
            assertThat(e.get("causationId").asText()).isEqualTo(MENSAGEM.toString());
            assertThat(e.get("videoId").asText()).isEqualTo(job.videoId().toString());
        });
        assertThat(eventos.get(1).get("payload").get("chaveZip").asText()).isEqualTo(job.chaveZip());
    }

    @Test
    void falhaPermanenteGeraFalhouComPermanenteVerdadeiro() throws IOException {
        JobProcessamento job = enviar("corrompido.mp4");

        useCase(s3Adapter).processar(job, new Recebimento(1, 3));

        List<JsonNode> eventos = capturar(2);
        eventos.forEach(ContratoProdutorIT::validar);
        JsonNode falhou = eventos.get(1);
        assertThat(falhou.get("type").asText()).isEqualTo("ProcessamentoFalhou");
        assertThat(falhou.get("payload").get("codigoErro").asText()).isEqualTo("VIDEO_INVALIDO");
        assertThat(falhou.get("payload").get("permanente").asBoolean()).isTrue();
    }

    @Test
    void ultimoRecebimentoTransitorioGeraErroInternoComPermanenteFalso() throws IOException {
        JobProcessamento job = enviar("valido-3s.mp4");
        S3ArmazenamentoAdapter bucketErrado = new S3ArmazenamentoAdapter(S3, "bucket-que-nao-existe",
                DataSize.ofMegabytes(8));

        Desfecho desfecho = useCase(bucketErrado).processar(job, new Recebimento(3, 3));

        assertThat(desfecho.visibilidade()).isEqualTo(Duration.ZERO);
        List<JsonNode> eventos = capturar(2);
        eventos.forEach(ContratoProdutorIT::validar);
        JsonNode falhou = eventos.get(1);
        assertThat(falhou.get("payload").get("codigoErro").asText()).isEqualTo("ERRO_INTERNO");
        assertThat(falhou.get("payload").get("permanente").asBoolean()).isFalse();
    }

    @Test
    void asMetricasDaSecao35SaemNumJobDeSucessoENumDeFalha() throws IOException {
        useCase(s3Adapter).processar(enviar("valido-3s.mp4"), new Recebimento(1, 3));
        useCase(s3Adapter).processar(enviar("corrompido.mp4"), new Recebimento(1, 3));

        assertThat(registry.find("fiapx.processamento.duracao").tag("resultado", "concluido").timer().count())
                .isPositive();
        assertThat(registry.find("fiapx.processamento.duracao").tag("resultado", "falhou").timer().count())
                .isPositive();
        for (String etapa : List.of("download", "ffprobe", "ffmpeg", "zip")) {
            assertThat(registry.find("fiapx.processamento.etapa").tag("etapa", etapa).timer().count())
                    .as("etapa " + etapa).isPositive();
        }
        assertThat(registry.find("fiapx.processamento.resultado").tag("resultado", "concluido").counter().count())
                .isPositive();
        assertThat(registry.find("fiapx.processamento.resultado").tag("codigo", "VIDEO_INVALIDO").counter().count())
                .isPositive();
        capturar(4).forEach(ContratoProdutorIT::validar);
    }
}
