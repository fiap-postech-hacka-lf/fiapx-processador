package br.com.fiap.soat.fiapx.processador.adapters.in.messaging;

import br.com.fiap.soat.fiapx.processador.adapters.in.messaging.JobMensagemMapper.Ignorar;
import br.com.fiap.soat.fiapx.processador.adapters.in.messaging.JobMensagemMapper.Job;
import br.com.fiap.soat.fiapx.processador.adapters.in.messaging.JobMensagemMapper.Recusada;
import br.com.fiap.soat.fiapx.processador.adapters.out.messaging.DestinosMensageria;
import br.com.fiap.soat.fiapx.processador.application.mensageria.ContextoRastreamento;
import br.com.fiap.soat.fiapx.processador.application.mensageria.MensagemEnvelope;
import br.com.fiap.soat.fiapx.processador.application.processamento.MetricasProcessamento;
import br.com.fiap.soat.fiapx.processador.application.processamento.ProcessarVideoUseCase;
import br.com.fiap.soat.fiapx.processador.application.processamento.port.AreaTrabalhoPort;
import br.com.fiap.soat.fiapx.processador.config.observability.Mdc;
import br.com.fiap.soat.fiapx.processador.domain.processamento.Desfecho;
import br.com.fiap.soat.fiapx.processador.domain.processamento.Recebimento;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Consumidor da fila {@code fiapx-processamento} (F5-c a F5-f): <b>uma mensagem por vez</b>, com heartbeat
 * ({@code ChangeMessageVisibility}) enquanto o job roda, e o desfecho da {@code PoliticaErro} aplicado ao fim
 * (apaga ou devolve com a visibilidade certa). No encerramento, para de buscar e espera o job atual.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "fiapx.processador.consumidor.enabled", havingValue = "true")
public class JobsConsumidor implements SmartLifecycle {

    static final Duration PAUSA_APOS_ERRO = Duration.ofSeconds(5);
    static final String METRICA_ATRASO = "fiapx.mensagem.atraso";

    /**
     * @param visibilidade tempo que a mensagem recebida fica invisível (renovado pelo heartbeat)
     * @param heartbeat    intervalo do {@code ChangeMessageVisibility}
     * @param esperaEncerramento quanto o {@code stop()} espera o job atual antes de interromper
     */
    public record Ajustes(String fila, int esperaSegundos, Duration visibilidade, Duration heartbeat,
                          Duration esperaEncerramento) {

        public Ajustes {
            if (fila == null || fila.isBlank()) {
                throw new IllegalStateException("fiapx.processador.consumidor.fila é obrigatória (FIAPX_PROCESSADOR_FILA)");
            }
        }
    }

    private final SqsClient sqs;
    private final JobMensagemMapper mapper;
    private final ProcessarVideoUseCase useCase;
    private final AreaTrabalhoPort area;
    private final MetricasProcessamento metricas;
    private final MeterRegistry registry;
    private final Clock clock;
    private final Ajustes ajustes;
    private final ScheduledExecutorService agenda = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "heartbeat-sqs");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean rodando;
    private volatile int maxReceiveCount;
    private Thread laco;

    @Autowired
    public JobsConsumidor(SqsClient sqs, JobMensagemMapper mapper, ProcessarVideoUseCase useCase,
                          AreaTrabalhoPort area, MetricasProcessamento metricas, MeterRegistry registry, Clock clock,
                          @Value("${fiapx.processador.consumidor.fila:}") String fila,
                          @Value("${fiapx.processador.consumidor.espera-segundos:20}") int esperaSegundos,
                          @Value("${fiapx.processador.consumidor.visibilidade:PT5M}") Duration visibilidade,
                          @Value("${fiapx.processador.consumidor.heartbeat:PT1M}") Duration heartbeat,
                          @Value("${fiapx.processador.encerramento.espera:PT9M}") Duration esperaEncerramento) {
        this(sqs, mapper, useCase, area, metricas, registry, clock,
                new Ajustes(fila, esperaSegundos, visibilidade, heartbeat, esperaEncerramento));
    }

    JobsConsumidor(SqsClient sqs, JobMensagemMapper mapper, ProcessarVideoUseCase useCase, AreaTrabalhoPort area,
                   MetricasProcessamento metricas, MeterRegistry registry, Clock clock, Ajustes ajustes) {
        this.sqs = sqs;
        this.mapper = mapper;
        this.useCase = useCase;
        this.area = area;
        this.metricas = metricas;
        this.registry = registry;
        this.clock = clock;
        this.ajustes = ajustes;
    }

    /** Sem o {@code maxReceiveCount} da fila a aplicação não sobe (F5-d): o último recebimento depende dele. */
    @Override
    public synchronized void start() {
        maxReceiveCount = lerMaxReceiveCount();
        area.esvaziar();
        rodando = true;
        String nome = DestinosMensageria.nomeDaFila(ajustes.fila());
        laco = Thread.ofVirtual().name("sqs-" + nome).start(this::consumir);
        log.atInfo().addKeyValue("event", "consumidor_iniciado").addKeyValue("fila", nome)
                .addKeyValue("maxReceiveCount", maxReceiveCount).log("Consumidor de jobs iniciado");
    }

    /**
     * Para de buscar mensagens e espera o job atual até {@code encerramento.espera}; passado o prazo, interrompe
     * a thread (o executor mata o ffmpeg) e o laço devolve a mensagem com visibilidade 0 (F5-f).
     */
    @Override
    public synchronized void stop() {
        rodando = false;
        if (laco != null) {
            try {
                if (!laco.join(ajustes.esperaEncerramento())) {
                    log.atWarn().addKeyValue("event", "encerramento_estourou")
                            .log("O job não terminou a tempo; interrompendo");
                    laco.interrupt();
                    laco.join(Duration.ofSeconds(ajustes.esperaSegundos() + 10L));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            laco = null;
        }
        agenda.shutdownNow();
    }

    @Override
    public boolean isRunning() {
        return rodando;
    }

    private int lerMaxReceiveCount() {
        String politica = sqs.getQueueAttributes(r -> r.queueUrl(ajustes.fila())
                        .attributeNames(QueueAttributeName.REDRIVE_POLICY))
                .attributes().get(QueueAttributeName.REDRIVE_POLICY);
        if (politica == null || politica.isBlank()) {
            throw new IllegalStateException("A fila " + ajustes.fila() + " não tem RedrivePolicy (maxReceiveCount)");
        }
        try {
            // A AWS aceita o número como inteiro ou como texto ("3", como no LocalStack local)
            JsonNode max = new ObjectMapper().readTree(politica).get("maxReceiveCount");
            int valor = max == null ? 0 : max.asInt(0);
            if (valor < 1) {
                throw new IllegalStateException("RedrivePolicy sem maxReceiveCount válido");
            }
            return valor;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("RedrivePolicy ilegível", e);
        }
    }

    private void consumir() {
        while (rodando) {
            try {
                sqs.receiveMessage(r -> r.queueUrl(ajustes.fila())
                                .waitTimeSeconds(ajustes.esperaSegundos())
                                .maxNumberOfMessages(1)
                                .visibilityTimeout((int) ajustes.visibilidade().toSeconds())
                                .messageSystemAttributeNames(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT))
                        .messages()
                        .forEach(this::tratar);
            } catch (RuntimeException e) {
                if (!rodando) {
                    return;
                }
                log.atWarn().addKeyValue("event", "sqs_receive_falhou").addKeyValue("erro", e.getMessage())
                        .log("Falha ao buscar mensagens; nova tentativa em {}", PAUSA_APOS_ERRO);
                if (!pausar()) {
                    return;
                }
            }
        }
    }

    void tratar(Message mensagem) {
        switch (mapper.mapear(mensagem.body())) {
            case Recusada recusada -> recusar(mensagem, recusada);
            case Ignorar ignorar -> ignorar(mensagem, ignorar.envelope());
            case Job job -> processar(mensagem, job);
        }
    }

    /** Não apaga: a fila a manda para a DLQ no 3º recebimento. Não registra o corpo (dado do usuário). */
    private void recusar(Message mensagem, Recusada recusada) {
        log.atError().addKeyValue("event", "mensagem_recusada")
                .addKeyValue("sqsMessageId", mensagem.messageId()).addKeyValue("motivo", recusada.motivo())
                .addKeyValue("recebimento", recebimentoBruto(mensagem))
                .log("Mensagem fora do contrato; não será apagada");
    }

    private void ignorar(Message mensagem, MensagemEnvelope envelope) {
        log.atWarn().addKeyValue("event", "mensagem_ignorada").addKeyValue("tipo", envelope.type())
                .addKeyValue("versao", envelope.version()).log("Tipo ou versão desconhecidos; mensagem apagada");
        apagar(mensagem);
    }

    private void processar(Message mensagem, Job pedido) {
        int recebimentoNumero = recebimentoBruto(mensagem);
        Recebimento recebimento = new Recebimento(recebimentoNumero, Math.max(maxReceiveCount, 1));
        MensagemEnvelope envelope = pedido.envelope();
        try (var ignoredMdc = Mdc.abrir(contexto(pedido, recebimentoNumero));
             Scope ignoredTrace = rastreamento(envelope).makeCurrent()) {
            registrarAtraso(envelope);
            log.atInfo().addKeyValue("event", "job_recebido").log("Job recebido");
            Desfecho desfecho = executarComHeartbeat(mensagem, pedido, recebimento);
            aplicar(mensagem, desfecho);
        }
    }

    private Desfecho executarComHeartbeat(Message mensagem, Job pedido, Recebimento recebimento) {
        long periodo = ajustes.heartbeat().toMillis();
        ScheduledFuture<?> heartbeat = agenda.scheduleAtFixedRate(() -> renovar(mensagem), periodo, periodo,
                TimeUnit.MILLISECONDS);
        try {
            return useCase.processar(pedido.job(), recebimento);
        } catch (RuntimeException e) {
            // O caso de uso não deixa escapar nada; se escapar, vale como erro transitório.
            log.atError().addKeyValue("event", "job_erro_inesperado").setCause(e).log("Erro inesperado no job");
            return Desfecho.devolver(Duration.ofSeconds(30));
        } finally {
            // Antes de apagar ou devolver: o heartbeat não pode "ressuscitar" a visibilidade depois
            heartbeat.cancel(false);
        }
    }

    private void aplicar(Message mensagem, Desfecho desfecho) {
        boolean interrompido = Thread.interrupted();
        if (desfecho.acao() == Desfecho.Acao.APAGAR) {
            apagar(mensagem);
            return;
        }
        if (interrompido) {
            log.atWarn().addKeyValue("event", "encerramento_devolveu")
                    .log("Encerramento com o job inacabado; a mensagem volta para a fila");
        }
        try {
            sqs.changeMessageVisibility(r -> r.queueUrl(ajustes.fila()).receiptHandle(mensagem.receiptHandle())
                    .visibilityTimeout((int) desfecho.visibilidade().toSeconds()));
        } catch (RuntimeException e) {
            log.atWarn().addKeyValue("event", "devolucao_falhou").addKeyValue("erro", e.getMessage())
                    .log("Não foi possível devolver a mensagem; ela volta quando a visibilidade expirar");
        }
    }

    private void apagar(Message mensagem) {
        try {
            sqs.deleteMessage(r -> r.queueUrl(ajustes.fila()).receiptHandle(mensagem.receiptHandle()));
        } catch (RuntimeException e) {
            log.atError().addKeyValue("event", "delete_falhou").addKeyValue("erro", e.getMessage())
                    .log("Não foi possível apagar a mensagem; ela voltará e o job é idempotente");
        }
    }

    private void renovar(Message mensagem) {
        try {
            sqs.changeMessageVisibility(r -> r.queueUrl(ajustes.fila()).receiptHandle(mensagem.receiptHandle())
                    .visibilityTimeout((int) ajustes.visibilidade().toSeconds()));
        } catch (RuntimeException e) {
            metricas.heartbeatFalhou();
            log.atWarn().addKeyValue("event", "heartbeat_falhou").addKeyValue("erro", e.getMessage())
                    .log("Falha no heartbeat; uma duplicata é inofensiva (idempotência)");
        }
    }

    private static int recebimentoBruto(Message mensagem) {
        try {
            return Math.max(1, Integer.parseInt(
                    mensagem.attributes().get(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT)));
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    private static Map<String, Object> contexto(Job pedido, int recebimento) {
        Map<String, Object> valores = new HashMap<>();
        valores.put(Mdc.CORRELATION_ID, pedido.envelope().correlationId());
        valores.put(Mdc.VIDEO_ID, pedido.job().videoId());
        valores.put(Mdc.MESSAGE_ID, pedido.envelope().messageId());
        valores.put(Mdc.TENTATIVA, pedido.job().tentativa());
        valores.put(Mdc.RECEBIMENTO, recebimento);
        return valores;
    }

    /** O contexto do agente vale quando existe; sem ele, o traceparent do envelope mantém o trace. */
    private static Context rastreamento(MensagemEnvelope envelope) {
        return Span.current().getSpanContext().isValid()
                ? Context.current()
                : ContextoRastreamento.de(envelope.traceparent());
    }

    private void registrarAtraso(MensagemEnvelope envelope) {
        if (envelope.occurredAt() == null) {
            return;
        }
        Duration atraso = Duration.between(envelope.occurredAt(), clock.instant());
        Timer.builder(METRICA_ATRASO)
                .description("Tempo entre a criacao da mensagem e o inicio do seu processamento")
                .tag("fila", DestinosMensageria.nomeDaFila(ajustes.fila()))
                .tag("tipo", envelope.type())
                .register(registry)
                .record(atraso.isNegative() ? Duration.ZERO : atraso);
    }

    private boolean pausar() {
        try {
            Thread.sleep(PAUSA_APOS_ERRO);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            rodando = false;
            return false;
        }
    }
}
