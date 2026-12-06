package br.com.fiap.soat.fiapx.processador.adapters.in.messaging;

import br.com.fiap.soat.fiapx.processador.adapters.out.messaging.DestinosMensageria;
import br.com.fiap.soat.fiapx.processador.application.mensageria.ContextoRastreamento;
import br.com.fiap.soat.fiapx.processador.application.mensageria.MensagemEnvelope;
import br.com.fiap.soat.fiapx.processador.application.mensageria.ProcessadorMensagem;
import br.com.fiap.soat.fiapx.processador.config.observability.Mdc;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Poller SQS (AWS SDK v2): um laço por fila de {@code app.messaging.consumidor.filas}, cada um numa
 * virtual thread. Sucesso apaga a mensagem; exceção, JSON inválido ou envelope incompleto deixam a
 * mensagem voltar depois do visibility timeout, até a fila mandá-la para a DLQ.
 * <p>
 * Só inicia se houver um bean {@link ProcessadorMensagem}. O bean é buscado pelo {@link ObjectProvider}
 * porque {@code @ConditionalOnBean} em componente escaneado depende da ordem de registro.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.messaging.consumidor.enabled", havingValue = "true")
public class SqsConsumidor implements SmartLifecycle {

    static final Duration PAUSA_APOS_ERRO = Duration.ofSeconds(5);
    static final String METRICA_ATRASO = "fiapx.mensagem.atraso";

    /**
     * @param maxMensagens        mensagens por recebimento (1 a 10); um worker de job longo usa 1
     * @param visibilidadeSegundos tempo que a mensagem recebida fica invisível para os outros consumidores
     */
    public record Ajustes(List<String> filas, int maxMensagens, int esperaSegundos, int visibilidadeSegundos) {

        public Ajustes {
            filas = filas.stream().filter(fila -> !fila.isBlank()).toList();
            if (maxMensagens < 1 || maxMensagens > 10) {
                throw new IllegalArgumentException("app.messaging.consumidor.max-mensagens deve estar entre 1 e 10");
            }
        }
    }

    private final SqsClient sqs;
    private final ObjectMapper objectMapper;
    private final ProcessadorMensagem processador;
    private final MeterRegistry registry;
    private final Clock clock;
    private final Ajustes ajustes;
    private final List<Thread> lacos = new ArrayList<>();
    private volatile boolean rodando;

    @Autowired
    public SqsConsumidor(
            SqsClient sqs,
            ObjectMapper objectMapper,
            ObjectProvider<ProcessadorMensagem> processador,
            MeterRegistry registry,
            Clock clock,
            @Value("${app.messaging.consumidor.filas:}") List<String> filas,
            @Value("${app.messaging.consumidor.max-mensagens:10}") int maxMensagens,
            @Value("${app.messaging.consumidor.espera-segundos:20}") int esperaSegundos,
            @Value("${app.messaging.consumidor.visibilidade-segundos:30}") int visibilidadeSegundos) {
        this(sqs, objectMapper, processador.getIfAvailable(), registry, clock,
                new Ajustes(filas, maxMensagens, esperaSegundos, visibilidadeSegundos));
    }

    SqsConsumidor(SqsClient sqs, ObjectMapper objectMapper, ProcessadorMensagem processador,
                  MeterRegistry registry, Clock clock, Ajustes ajustes) {
        this.sqs = sqs;
        this.objectMapper = objectMapper;
        this.processador = processador;
        this.registry = registry;
        this.clock = clock;
        this.ajustes = ajustes;
    }

    @Override
    public synchronized void start() {
        if (processador == null || ajustes.filas().isEmpty()) {
            log.atInfo().addKeyValue("event", "consumidor_inativo")
                    .addKeyValue("filas", ajustes.filas().size())
                    .addKeyValue("temProcessador", processador != null)
                    .log("Consumidor SQS nao iniciado");
            return;
        }
        rodando = true;
        for (String fila : ajustes.filas()) {
            lacos.add(Thread.ofVirtual()
                    .name("sqs-" + DestinosMensageria.nomeDaFila(fila))
                    .start(() -> consumir(fila)));
        }
        log.atInfo().addKeyValue("event", "consumidor_iniciado")
                .addKeyValue("filas", ajustes.filas().stream().map(DestinosMensageria::nomeDaFila).toList())
                .log("Consumidor SQS iniciado");
    }

    /**
     * Para de buscar mensagens e espera o laço terminar o lote atual (o long polling acaba em até
     * {@code espera-segundos}). Só interrompe a thread se ela passar desse prazo.
     */
    @Override
    public synchronized void stop() {
        rodando = false;
        Duration prazo = Duration.ofSeconds(ajustes.esperaSegundos() + 5L);
        for (Thread laco : lacos) {
            try {
                if (!laco.join(prazo)) {
                    laco.interrupt();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        lacos.clear();
    }

    @Override
    public boolean isRunning() {
        return rodando;
    }

    private void consumir(String fila) {
        while (rodando) {
            List<Message> mensagens;
            try {
                mensagens = sqs.receiveMessage(r -> r.queueUrl(fila)
                        .waitTimeSeconds(ajustes.esperaSegundos())
                        .maxNumberOfMessages(ajustes.maxMensagens())
                        .visibilityTimeout(ajustes.visibilidadeSegundos())).messages();
            } catch (RuntimeException e) {
                if (!rodando) {
                    return;
                }
                log.atWarn().addKeyValue("event", "sqs_receive_falhou")
                        .addKeyValue("fila", DestinosMensageria.nomeDaFila(fila))
                        .addKeyValue("erro", e.getMessage())
                        .log("Falha ao buscar mensagens; nova tentativa em {}", PAUSA_APOS_ERRO);
                if (!pausar()) {
                    return;
                }
                continue;
            }
            mensagens.forEach(mensagem -> tratar(fila, mensagem));
        }
    }

    void tratar(String fila, Message mensagem) {
        MensagemEnvelope envelope;
        try {
            envelope = objectMapper.readValue(mensagem.body(), MensagemEnvelope.class);
        } catch (JsonProcessingException e) {
            recusar(fila, mensagem, "json_invalido");
            return;
        }
        if (!completo(envelope)) {
            recusar(fila, mensagem, "envelope_incompleto");
            return;
        }

        try (var ignoredMdc = Mdc.abrir(contexto(envelope));
             Scope ignoredTrace = rastreamento(envelope).makeCurrent()) {
            registrarAtraso(fila, envelope);
            processador.processar(envelope);
            sqs.deleteMessage(r -> r.queueUrl(fila).receiptHandle(mensagem.receiptHandle()));
            log.atDebug().addKeyValue("event", "mensagem_processada")
                    .addKeyValue("fila", DestinosMensageria.nomeDaFila(fila))
                    .addKeyValue("tipo", envelope.type())
                    .log("Mensagem processada");
        } catch (RuntimeException e) {
            // O escopo do MDC já fechou aqui; reabre para o erro sair com o contexto da mensagem.
            try (var ignored = Mdc.abrir(contexto(envelope))) {
                log.atError().addKeyValue("event", "mensagem_falhou")
                        .addKeyValue("fila", DestinosMensageria.nomeDaFila(fila))
                        .addKeyValue("tipo", envelope.type())
                        .addKeyValue("motivo", "processamento")
                        .setCause(e)
                        .log("Falha ao processar a mensagem; ela volta para a fila");
            }
        }
    }

    private static boolean completo(MensagemEnvelope envelope) {
        return envelope != null && envelope.messageId() != null && envelope.type() != null
                && envelope.version() >= 1 && envelope.correlationId() != null && envelope.payload() != null;
    }

    /** Não registra o corpo: ele pode carregar dado do usuário. */
    private static void recusar(String fila, Message mensagem, String motivo) {
        log.atError().addKeyValue("event", "mensagem_falhou")
                .addKeyValue("fila", DestinosMensageria.nomeDaFila(fila))
                .addKeyValue("sqsMessageId", mensagem.messageId())
                .addKeyValue("motivo", motivo)
                .log("Mensagem recusada; ela volta para a fila");
    }

    /** O contexto do agente vale quando existe; sem ele, o traceparent do envelope mantém o trace. */
    private static Context rastreamento(MensagemEnvelope envelope) {
        return Span.current().getSpanContext().isValid()
                ? Context.current()
                : ContextoRastreamento.de(envelope.traceparent());
    }

    /** Atraso desde a criação da mensagem (inclui o tempo no outbox e na fila), medido antes do handler. */
    private void registrarAtraso(String fila, MensagemEnvelope envelope) {
        if (envelope.occurredAt() == null) {
            return;
        }
        Duration atraso = Duration.between(envelope.occurredAt(), clock.instant());
        Timer.builder(METRICA_ATRASO)
                .description("Tempo entre a criacao da mensagem e o inicio do seu processamento")
                .tag("fila", DestinosMensageria.nomeDaFila(fila))
                .tag("tipo", envelope.type())
                .register(registry)
                .record(atraso.isNegative() ? Duration.ZERO : atraso);
    }

    private static Map<String, Object> contexto(MensagemEnvelope envelope) {
        Map<String, Object> valores = new HashMap<>();
        valores.put(Mdc.CORRELATION_ID, envelope.correlationId());
        valores.put(Mdc.VIDEO_ID, envelope.videoId());
        valores.put(Mdc.MESSAGE_ID, envelope.messageId());
        return valores;
    }

    private boolean pausar() {
        try {
            Thread.sleep(PAUSA_APOS_ERRO);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
