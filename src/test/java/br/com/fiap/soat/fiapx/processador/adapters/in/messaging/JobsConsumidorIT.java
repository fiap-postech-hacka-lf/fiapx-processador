package br.com.fiap.soat.fiapx.processador.adapters.in.messaging;

import br.com.fiap.soat.fiapx.processador.adapters.in.messaging.JobsConsumidor.Ajustes;
import br.com.fiap.soat.fiapx.processador.adapters.out.armazenamento.S3ArmazenamentoAdapter;
import br.com.fiap.soat.fiapx.processador.adapters.out.disco.AreaTrabalhoAdapter;
import br.com.fiap.soat.fiapx.processador.adapters.out.ffmpeg.FfmpegExtratorAdapter;
import br.com.fiap.soat.fiapx.processador.adapters.out.messaging.EventosProcessamentoAdapter;
import br.com.fiap.soat.fiapx.processador.application.processamento.MetricasProcessamento;
import br.com.fiap.soat.fiapx.processador.application.processamento.ProcessarVideoUseCase;
import br.com.fiap.soat.fiapx.processador.application.processamento.port.ArmazenamentoPort;
import br.com.fiap.soat.fiapx.processador.application.processamento.port.ExtratorFramesPort;
import br.com.fiap.soat.fiapx.processador.domain.processamento.FalhaTransitoriaException;
import br.com.fiap.soat.fiapx.processador.domain.processamento.MetadadosVideo;
import br.com.fiap.soat.fiapx.processador.domain.processamento.ResultadoExtracao;
import br.com.fiap.soat.fiapx.processador.support.IntegracaoTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.unit.DataSize;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * O consumidor de verdade contra o LocalStack e o ffmpeg do host. O consumidor do contexto compartilhado fica
 * desligado (propriedade {@code enabled=false}); cada teste monta o seu, com a fila e os tempos que quer.
 */
class JobsConsumidorIT extends IntegracaoTest {

    private static final String USUARIO = "a4c8e4d8-1071-4f2a-9b1c-2d3e4f5a6b7c";

    @Autowired ObjectMapper objectMapper;
    @Autowired JobMensagemMapper mapper;
    @Autowired AreaTrabalhoAdapter area;
    @Autowired FfmpegExtratorAdapter ffmpeg;
    @Autowired S3ArmazenamentoAdapter s3Adapter;
    @Autowired EventosProcessamentoAdapter eventosAdapter;
    @Autowired MetricasProcessamento metricas;
    @Autowired MeterRegistry registry;
    @Autowired Clock clock;

    private JobsConsumidor consumidor;
    private String fila;
    private String dlq;

    @BeforeEach
    void preparar() {
        receber(MENSAGERIA.filaAssinante());
        dlq = criarFila("jobs-dlq");
        String arnDlq = SQS.getQueueAttributes(r -> r.queueUrl(dlq).attributeNames(QueueAttributeName.QUEUE_ARN))
                .attributes().get(QueueAttributeName.QUEUE_ARN);
        fila = SQS.createQueue(r -> r.queueName("processador-teste-jobs-" + UUID.randomUUID())
                .attributes(Map.of(
                        QueueAttributeName.VISIBILITY_TIMEOUT, "5",
                        QueueAttributeName.REDRIVE_POLICY,
                        "{\"deadLetterTargetArn\":\"" + arnDlq + "\",\"maxReceiveCount\":3}"))).queueUrl();
    }

    @AfterEach
    void parar() {
        if (consumidor != null) {
            consumidor.stop();
        }
    }

    private ProcessarVideoUseCase useCase(ArmazenamentoPort armazenamento, ExtratorFramesPort extrator) {
        return new ProcessarVideoUseCase(armazenamento, extrator, eventosAdapter, area, metricas, clock,
                Duration.ofMinutes(5), Duration.ofSeconds(1), Duration.ofSeconds(1), DataSize.ofMegabytes(1));
    }

    private JobsConsumidor iniciar(ProcessarVideoUseCase useCase, Duration heartbeat, Duration esperaEncerramento) {
        consumidor = new JobsConsumidor(SQS, mapper, useCase, area, metricas, registry, clock,
                new Ajustes(fila, 1, Duration.ofSeconds(5), heartbeat, esperaEncerramento));
        consumidor.start();
        return consumidor;
    }

    private JobsConsumidor iniciarPadrao() {
        return iniciar(useCase(s3Adapter, ffmpeg), Duration.ofSeconds(2), Duration.ofSeconds(30));
    }

    /** Sobe o vídeo no bucket e enfileira o {@code VideoProntoParaProcessar} do exemplo do contrato. */
    private UUID enviar(String fixture) throws IOException {
        UUID videoId = UUID.randomUUID();
        String chave = "videos/" + USUARIO + "/" + videoId + "/original.mp4";
        S3.putObject(r -> r.bucket(BUCKET).key(chave), RequestBody.fromFile(fixture(fixture)));
        enfileirar(mensagem(videoId, chave, null));
        return videoId;
    }

    private static Path fixture(String nome) throws IOException {
        return new ClassPathResource("fixtures/" + nome).getFile().toPath();
    }

    private ObjectNode mensagem(UUID videoId, String chave, String tipo) throws IOException {
        try (var in = new ClassPathResource("contratos/exemplos/VideoProntoParaProcessar.v1.json").getInputStream()) {
            ObjectNode envelope = (ObjectNode) objectMapper.readTree(in);
            envelope.put("messageId", UUID.randomUUID().toString());
            envelope.put("videoId", videoId.toString());
            ObjectNode payload = (ObjectNode) envelope.get("payload");
            payload.put("videoId", videoId.toString());
            payload.put("usuarioId", USUARIO);
            payload.put("chaveVideo", chave);
            payload.put("tamanhoBytes", 100_000);
            if (tipo != null) {
                envelope.put("type", tipo);
            }
            return envelope;
        }
    }

    private void enfileirar(JsonNode corpo) {
        SQS.sendMessage(r -> r.queueUrl(fila).messageBody(corpo.toString()));
    }

    /** Eventos recebidos até agora na fila assinante do tópico, em ordem de chegada. */
    private final List<JsonNode> recebidos = new ArrayList<>();

    private List<JsonNode> eventosDe(UUID videoId) {
        for (Message m : receber(MENSAGERIA.filaAssinante())) {
            try {
                recebidos.add(objectMapper.readTree(m.body()));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
        return recebidos.stream().filter(e -> videoId.toString().equals(e.get("videoId").asText())).toList();
    }

    private List<String> tipos(UUID videoId) {
        return eventosDe(videoId).stream().map(e -> e.get("type").asText()).toList();
    }

    private boolean zipExiste(UUID videoId) {
        try {
            S3.headObject(r -> r.bucket(BUCKET).key("zips/" + USUARIO + "/" + videoId + "/frames.zip"));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Test
    void sucessoPublicaIniciadoEConcluidoGravaOZipEApagaAMensagem() throws IOException {
        iniciarPadrao();
        UUID videoId = enviar("valido-3s.mp4");

        await().atMost(Duration.ofSeconds(60)).until(() -> tipos(videoId).contains("ProcessamentoConcluido"));

        assertThat(tipos(videoId)).containsExactly("ProcessamentoIniciado", "ProcessamentoConcluido");
        JsonNode concluido = eventosDe(videoId).get(1);
        assertThat(concluido.get("producer").asText()).isEqualTo("fiapx-processador");
        assertThat(concluido.get("causationId").asText()).isNotBlank();
        assertThat(concluido.get("payload").get("chaveZip").asText())
                .isEqualTo("zips/" + USUARIO + "/" + videoId + "/frames.zip");
        assertThat(concluido.get("payload").get("qtdFrames").asInt()).isBetween(2, 4);
        assertThat(zipExiste(videoId)).isTrue();
        await().atMost(Duration.ofSeconds(10)).until(() -> mensagensNaFila(fila) == 0);
        assertThat(area.espacoLivreBytes()).isPositive();
    }

    @Test
    void videoCorrompidoPublicaFalhouPermanenteEApagaNoPrimeiroRecebimento() throws IOException {
        iniciarPadrao();
        UUID videoId = enviar("corrompido.mp4");

        await().atMost(Duration.ofSeconds(60)).until(() -> tipos(videoId).contains("ProcessamentoFalhou"));

        JsonNode falhou = eventosDe(videoId).get(1);
        assertThat(falhou.get("payload").get("codigoErro").asText()).isEqualTo("VIDEO_INVALIDO");
        assertThat(falhou.get("payload").get("permanente").asBoolean()).isTrue();
        assertThat(zipExiste(videoId)).isFalse();
        await().atMost(Duration.ofSeconds(10)).until(() -> mensagensNaFila(fila) == 0);
    }

    @Test
    void erroTransitorioNosTresRecebimentosVaiParaADlqComErroInterno() throws IOException {
        S3Client s3 = S3;
        S3ArmazenamentoAdapter bucketErrado = new S3ArmazenamentoAdapter(s3, "bucket-que-nao-existe",
                DataSize.ofMegabytes(8));
        iniciar(useCase(bucketErrado, ffmpeg), Duration.ofSeconds(2), Duration.ofSeconds(30));
        UUID videoId = enviar("valido-3s.mp4");

        await().atMost(Duration.ofSeconds(90)).until(() -> tipos(videoId).contains("ProcessamentoFalhou"));
        await().atMost(Duration.ofSeconds(30)).until(() -> mensagensNaFila(dlq) == 1);

        List<String> tipos = tipos(videoId);
        assertThat(tipos).containsExactly("ProcessamentoIniciado", "ProcessamentoIniciado", "ProcessamentoIniciado",
                "ProcessamentoFalhou");
        JsonNode falhou = eventosDe(videoId).get(3);
        assertThat(falhou.get("payload").get("codigoErro").asText()).isEqualTo("ERRO_INTERNO");
        assertThat(falhou.get("payload").get("permanente").asBoolean()).isFalse();
        assertThat(mensagensNaFila(fila)).isZero();
    }

    @Test
    void heartbeatMantemAMensagemInvisivelMesmoDepoisDaVisibilidadeInicial() throws IOException {
        // Visibilidade de 5 s, heartbeat de 2 s e um job de 9 s: sem o heartbeat a mensagem reapareceria em 5 s
        iniciar(useCase(s3Adapter, new ExtratorLento(ffmpeg, Duration.ofSeconds(9))),
                Duration.ofSeconds(2), Duration.ofSeconds(30));
        UUID videoId = enviar("valido-3s.mp4");

        await().atMost(Duration.ofSeconds(20)).until(() -> tipos(videoId).contains("ProcessamentoIniciado"));
        long limite = System.currentTimeMillis() + 7_500;
        while (System.currentTimeMillis() < limite) {
            assertThat(SQS.receiveMessage(r -> r.queueUrl(fila).waitTimeSeconds(1)).messages())
                    .as("a mensagem não pode reaparecer para um segundo consumidor").isEmpty();
        }

        await().atMost(Duration.ofSeconds(60)).until(() -> tipos(videoId).contains("ProcessamentoConcluido"));
        assertThat(tipos(videoId)).containsExactly("ProcessamentoIniciado", "ProcessamentoConcluido");
        await().atMost(Duration.ofSeconds(10)).until(() -> mensagensNaFila(fila) == 0);
    }

    @Test
    void tipoDesconhecidoEApagadaEJsonInvalidoNaoE() throws IOException {
        iniciarPadrao();
        enfileirar(mensagem(UUID.randomUUID(), "videos/x", "OutroEvento"));
        await().atMost(Duration.ofSeconds(20)).until(() -> mensagensNaFila(fila) == 0);

        SQS.sendMessage(r -> r.queueUrl(fila).messageBody("isto não é json"));
        await().atMost(Duration.ofSeconds(20)).until(() -> mensagensEmVoo(fila) == 1);

        assertThat(mensagensNaFila(fila)).isEqualTo(1);
        assertThat(receber(MENSAGERIA.filaAssinante())).isEmpty();
    }

    @Test
    void stopComJobEmAndamentoEsperaOJobTerminarEPublicaOResultado() throws IOException {
        iniciar(useCase(s3Adapter, new ExtratorLento(ffmpeg, Duration.ofSeconds(3))),
                Duration.ofSeconds(2), Duration.ofSeconds(30));
        UUID videoId = enviar("valido-3s.mp4");
        await().atMost(Duration.ofSeconds(20)).until(() -> tipos(videoId).contains("ProcessamentoIniciado"));

        consumidor.stop();

        assertThat(consumidor.isRunning()).isFalse();
        await().atMost(Duration.ofSeconds(10)).until(() -> tipos(videoId).contains("ProcessamentoConcluido"));
        assertThat(zipExiste(videoId)).isTrue();
        assertThat(mensagensNaFila(fila)).isZero();
    }

    @Test
    void stopQueEstouraAEsperaMataOJobEDevolveAMensagemComVisibilidadeZero() throws IOException {
        ExtratorLento lento = new ExtratorLento(ffmpeg, Duration.ofSeconds(30));
        iniciar(useCase(s3Adapter, lento), Duration.ofSeconds(2), Duration.ofSeconds(1));
        UUID videoId = enviar("valido-3s.mp4");
        await().atMost(Duration.ofSeconds(20)).until(() -> lento.emAndamento);

        long inicio = System.currentTimeMillis();
        consumidor.stop();

        assertThat(System.currentTimeMillis() - inicio).isLessThan(15_000);
        assertThat(tipos(videoId)).containsExactly("ProcessamentoIniciado");
        // Visibilidade 0: a mensagem já está disponível para outro pod (recebimento 2), sem esperar 5 s
        List<Message> volta = SQS.receiveMessage(r -> r.queueUrl(fila).waitTimeSeconds(2)).messages();
        assertThat(volta).hasSize(1);
    }

    @Test
    void stopSemJobTerminaDentroDoLongPolling() {
        iniciarPadrao();

        long inicio = System.currentTimeMillis();
        consumidor.stop();

        assertThat(System.currentTimeMillis() - inicio).isLessThan(6_000);
    }

    @Test
    void naoSobeSeAFilaNaoTemRedrivePolicy() {
        String semDlq = criarFila("sem-dlq");
        JobsConsumidor semPolitica = new JobsConsumidor(SQS, mapper, useCase(s3Adapter, ffmpeg), area, metricas,
                registry, clock, new Ajustes(semDlq, 1, Duration.ofSeconds(5), Duration.ofSeconds(2),
                Duration.ofSeconds(5)));

        org.assertj.core.api.Assertions.assertThatThrownBy(semPolitica::start)
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("RedrivePolicy");
        assertThat(semPolitica.isRunning()).isFalse();
    }

    @Test
    void aceitaOMaxReceiveCountComoTextoComoNoLocalStack() {
        String arnDlq = SQS.getQueueAttributes(r -> r.queueUrl(dlq).attributeNames(QueueAttributeName.QUEUE_ARN))
                .attributes().get(QueueAttributeName.QUEUE_ARN);
        String comTexto = SQS.createQueue(r -> r.queueName("processador-teste-texto-" + UUID.randomUUID())
                .attributes(Map.of(QueueAttributeName.REDRIVE_POLICY,
                        "{\"deadLetterTargetArn\":\"" + arnDlq + "\",\"maxReceiveCount\":\"3\"}"))).queueUrl();
        consumidor = new JobsConsumidor(SQS, mapper, useCase(s3Adapter, ffmpeg), area, metricas, registry, clock,
                new Ajustes(comTexto, 1, Duration.ofSeconds(5), Duration.ofSeconds(2), Duration.ofSeconds(5)));

        consumidor.start();

        assertThat(consumidor.isRunning()).isTrue();
    }

    @Test
    void filaEmBrancoNaoCriaOConsumidor() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new Ajustes(" ", 1, Duration.ofSeconds(5),
                        Duration.ofSeconds(2), Duration.ofSeconds(5)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("FIAPX_PROCESSADOR_FILA");
    }

    /** Um extrator que demora (e morre com a interrupção, como o {@code ExecutorProcesso}), antes de delegar ao real. */
    private static final class ExtratorLento implements ExtratorFramesPort {

        private final ExtratorFramesPort real;
        private final Duration demora;
        volatile boolean emAndamento;

        ExtratorLento(ExtratorFramesPort real, Duration demora) {
            this.real = real;
            this.demora = demora;
        }

        @Override
        public MetadadosVideo analisar(Path arquivo) {
            emAndamento = true;
            try {
                Thread.sleep(demora);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new FalhaTransitoriaException("Execução interrompida", e);
            }
            return real.analisar(arquivo);
        }

        @Override
        public ResultadoExtracao extrair(Path arquivo, Path destino, Duration limite) {
            return real.extrair(arquivo, destino, limite);
        }
    }
}
