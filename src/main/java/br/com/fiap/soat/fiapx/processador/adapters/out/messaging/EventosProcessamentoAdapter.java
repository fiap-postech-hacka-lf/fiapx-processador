package br.com.fiap.soat.fiapx.processador.adapters.out.messaging;

import br.com.fiap.soat.fiapx.processador.application.mensageria.MensagemFactory;
import br.com.fiap.soat.fiapx.processador.application.processamento.port.EventosProcessamentoPort;
import br.com.fiap.soat.fiapx.processador.domain.processamento.CodigoErro;
import br.com.fiap.soat.fiapx.processador.domain.processamento.JobProcessamento;
import br.com.fiap.soat.fiapx.processador.domain.processamento.ResultadoExtracao;
import com.fasterxml.jackson.annotation.JsonFormat;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Os 3 eventos do Processador no tópico {@code processamento-eventos}. O {@code videoId}, o
 * {@code correlationId} e o {@code causationId} vêm do MDC da mensagem em processamento (a {@link MensagemFactory}).
 */
@Component
public class EventosProcessamentoAdapter implements EventosProcessamentoPort {

    static final String DESTINO = "processamento-eventos";

    private final MensagemFactory fabrica;
    private final SnsSqsPublicador publicador;
    private final Clock clock;

    public EventosProcessamentoAdapter(MensagemFactory fabrica, SnsSqsPublicador publicador, Clock clock) {
        this.fabrica = fabrica;
        this.publicador = publicador;
        this.clock = clock;
    }

    @Override
    public void iniciado(JobProcessamento job) {
        publicar("ProcessamentoIniciado", job, new Iniciado(job.videoId(), job.tentativa(), clock.instant()));
    }

    @Override
    public void concluido(JobProcessamento job, ResultadoExtracao resultado, long tamanhoZipBytes) {
        publicar("ProcessamentoConcluido", job, new Concluido(job.videoId(), job.tentativa(), job.chaveZip(),
                resultado.qtdFrames(), resultado.duracaoSegundos(), tamanhoZipBytes, clock.instant()));
    }

    @Override
    public void falhou(JobProcessamento job, CodigoErro codigo) {
        publicar("ProcessamentoFalhou", job, new Falhou(job.videoId(), job.tentativa(), codigo,
                codigo.permanente(), clock.instant()));
    }

    private void publicar(String tipo, JobProcessamento job, Object payload) {
        publicador.publicar(DESTINO, fabrica.criar(tipo, 1, job.videoId(), payload));
    }

    record Iniciado(UUID videoId, int tentativa, @JsonFormat(shape = JsonFormat.Shape.STRING) Instant iniciadoEm) {
    }

    record Concluido(UUID videoId, int tentativa, String chaveZip, int qtdFrames, double duracaoSegundos,
                     long tamanhoZipBytes, @JsonFormat(shape = JsonFormat.Shape.STRING) Instant concluidoEm) {
    }

    record Falhou(UUID videoId, int tentativa, CodigoErro codigoErro, boolean permanente,
                  @JsonFormat(shape = JsonFormat.Shape.STRING) Instant falhouEm) {
    }
}
