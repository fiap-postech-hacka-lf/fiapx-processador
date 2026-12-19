package br.com.fiap.soat.fiapx.processador.adapters.in.messaging;

import br.com.fiap.soat.fiapx.processador.adapters.in.messaging.JobsConsumidor.Ajustes;
import br.com.fiap.soat.fiapx.processador.application.processamento.MetricasProcessamento;
import br.com.fiap.soat.fiapx.processador.application.processamento.ProcessarVideoUseCase;
import br.com.fiap.soat.fiapx.processador.application.processamento.port.AreaTrabalhoPort;
import br.com.fiap.soat.fiapx.processador.domain.processamento.Desfecho;
import br.com.fiap.soat.fiapx.processador.domain.processamento.Recebimento;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Os caminhos de falha do consumidor que o LocalStack não provoca: SQS fora na hora de apagar, devolver e renovar. */
class JobsConsumidorTest {

    private static final String FILA = "http://sqs.us-east-1.localhost.localstack.cloud:4566/000000000000/fiapx-processamento";

    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private SqsClient sqs;
    private ProcessarVideoUseCase useCase;
    private SimpleMeterRegistry registry;
    private JobsConsumidor consumidor;

    @BeforeEach
    void preparar() {
        sqs = mock(SqsClient.class);
        useCase = mock(ProcessarVideoUseCase.class);
        registry = new SimpleMeterRegistry();
        consumidor = new JobsConsumidor(sqs, new JobMensagemMapper(objectMapper), useCase, mock(AreaTrabalhoPort.class),
                new MetricasProcessamento(registry), registry, Clock.systemUTC(),
                new Ajustes(FILA, 1, Duration.ofMinutes(5), Duration.ofMillis(50), Duration.ofSeconds(5)));
    }

    @AfterEach
    void parar() {
        consumidor.stop();
    }

    private Message mensagem(String corpo) {
        return Message.builder().messageId("sqs-1").receiptHandle("recibo-1").body(corpo)
                .attributes(Map.of(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT, "2")).build();
    }

    private String exemplo() throws IOException {
        try (var in = getClass().getResourceAsStream("/contratos/exemplos/VideoProntoParaProcessar.v1.json")) {
            return new String(in.readAllBytes());
        }
    }

    @Test
    void usaOContadorDeRecebimentoDaMensagemParaDecidir() throws IOException {
        when(useCase.processar(any(), any())).thenReturn(Desfecho.concluido());

        consumidor.tratar(mensagem(exemplo()));

        ArgumentCaptor<Recebimento> recebimento = ArgumentCaptor.forClass(Recebimento.class);
        verify(useCase).processar(any(), recebimento.capture());
        assertThat(recebimento.getValue().numero()).isEqualTo(2);
        verify(sqs).deleteMessage(any(Consumer.class));
    }

    @Test
    void desfechoDevolverAlteraAVisibilidadeEHeartbeatNaoRodaDepoisDoFim() throws IOException {
        when(useCase.processar(any(), any())).thenReturn(Desfecho.devolver(Duration.ofSeconds(30)));

        consumidor.tratar(mensagem(exemplo()));

        verify(sqs).changeMessageVisibility(any(Consumer.class));
        verify(sqs, never()).deleteMessage(any(Consumer.class));
    }

    @Test
    void falhaAoApagarOuDevolverNaoDerrubaOLaco() throws IOException {
        doThrow(new RuntimeException("sqs fora")).when(sqs).deleteMessage(any(Consumer.class));
        doThrow(new RuntimeException("sqs fora")).when(sqs).changeMessageVisibility(any(Consumer.class));
        when(useCase.processar(any(), any())).thenReturn(Desfecho.concluido(), Desfecho.devolver(Duration.ZERO));

        consumidor.tratar(mensagem(exemplo()));
        consumidor.tratar(mensagem(exemplo()));

        verify(sqs).deleteMessage(any(Consumer.class));
    }

    @Test
    void falhaDoHeartbeatViraMetricaELogEOJobSegue() throws IOException {
        doThrow(new RuntimeException("sqs fora")).when(sqs).changeMessageVisibility(any(Consumer.class));
        when(useCase.processar(any(), any())).thenAnswer(i -> {
            Thread.sleep(400);
            return Desfecho.concluido();
        });

        consumidor.tratar(mensagem(exemplo()));

        assertThat(registry.get("fiapx.processamento.heartbeat_falhou").counter().count()).isPositive();
        verify(sqs).deleteMessage(any(Consumer.class));
    }

    @Test
    void excecaoInesperadaDoCasoDeUsoDevolveAMensagem() throws IOException {
        when(useCase.processar(any(), any())).thenThrow(new IllegalStateException("bug"));

        consumidor.tratar(mensagem(exemplo()));

        verify(sqs, never()).deleteMessage(any(Consumer.class));
        verify(sqs).changeMessageVisibility(any(Consumer.class));
    }

    @Test
    void mensagemRecusadaNaoApagaNemDevolveNemChamaOCasoDeUso() {
        consumidor.tratar(mensagem("{\"type\":\"VideoProntoParaProcessar\"}"));

        verify(useCase, never()).processar(any(), any());
        verify(sqs, never()).deleteMessage(any(Consumer.class));
        verify(sqs, never()).changeMessageVisibility(any(Consumer.class));
    }

    @Test
    void contadorDeRecebimentoIlegivelValeUm() throws IOException {
        when(useCase.processar(any(), any())).thenReturn(Desfecho.concluido());
        Message semContador = Message.builder().messageId("sqs-1").receiptHandle("r").body(exemplo()).build();

        consumidor.tratar(semContador);

        ArgumentCaptor<Recebimento> recebimento = ArgumentCaptor.forClass(Recebimento.class);
        verify(useCase).processar(any(), recebimento.capture());
        assertThat(recebimento.getValue().numero()).isEqualTo(1);
    }
}
