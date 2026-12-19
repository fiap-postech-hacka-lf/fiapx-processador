package br.com.fiap.soat.fiapx.processador.application.processamento;

import br.com.fiap.soat.fiapx.processador.application.processamento.port.ArmazenamentoPort;
import br.com.fiap.soat.fiapx.processador.application.processamento.port.AreaTrabalhoPort;
import br.com.fiap.soat.fiapx.processador.application.processamento.port.EventosProcessamentoPort;
import br.com.fiap.soat.fiapx.processador.application.processamento.port.ExtratorFramesPort;
import br.com.fiap.soat.fiapx.processador.domain.processamento.CodigoErro;
import br.com.fiap.soat.fiapx.processador.domain.processamento.Desfecho;
import br.com.fiap.soat.fiapx.processador.domain.processamento.FalhaPermanenteException;
import br.com.fiap.soat.fiapx.processador.domain.processamento.FalhaTransitoriaException;
import br.com.fiap.soat.fiapx.processador.domain.processamento.JobProcessamento;
import br.com.fiap.soat.fiapx.processador.domain.processamento.MetadadosVideo;
import br.com.fiap.soat.fiapx.processador.domain.processamento.PoliticaErro;
import br.com.fiap.soat.fiapx.processador.domain.processamento.Recebimento;
import br.com.fiap.soat.fiapx.processador.domain.processamento.RegrasVideo;
import br.com.fiap.soat.fiapx.processador.domain.processamento.RegrasVideo.Avaliacao;
import br.com.fiap.soat.fiapx.processador.domain.processamento.ResultadoExtracao;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.unit.DataSize;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * O job inteiro (seção 3.3 do plano). Publica os eventos e devolve o {@link Desfecho} para o consumidor, que
 * só apaga ou devolve a mensagem. Uma thread interrompida (encerramento sem tempo) devolve a mensagem já.
 */
@Slf4j
@Service
public class ProcessarVideoUseCase {

    private static final String NOME_ORIGINAL = "original";

    private final ArmazenamentoPort armazenamento;
    private final ExtratorFramesPort extrator;
    private final EventosProcessamentoPort eventos;
    private final AreaTrabalhoPort area;
    private final MetricasProcessamento metricas;
    private final RegrasVideo regras;
    private final PoliticaErro politica;
    private final Clock clock;
    private final long margemDisco;
    private final Duration visibilidadeAposErro;

    public ProcessarVideoUseCase(ArmazenamentoPort armazenamento, ExtratorFramesPort extrator,
                                 EventosProcessamentoPort eventos, AreaTrabalhoPort area,
                                 MetricasProcessamento metricas, Clock clock,
                                 @Value("${fiapx.processador.duracao-maxima:PT5M}") Duration duracaoMaxima,
                                 @Value("${fiapx.processador.tolerancia-duracao:PT1S}") Duration tolerancia,
                                 @Value("${fiapx.processador.consumidor.visibilidade-apos-erro:PT30S}")
                                 Duration visibilidadeAposErro,
                                 @Value("${fiapx.processador.margem-disco:1GB}") DataSize margemDisco) {
        this.armazenamento = armazenamento;
        this.extrator = extrator;
        this.eventos = eventos;
        this.area = area;
        this.metricas = metricas;
        this.clock = clock;
        this.regras = new RegrasVideo(duracaoMaxima, tolerancia);
        this.politica = new PoliticaErro(visibilidadeAposErro);
        this.margemDisco = margemDisco.toBytes();
        this.visibilidadeAposErro = visibilidadeAposErro;
    }

    public Desfecho processar(JobProcessamento job, Recebimento recebimento) {
        Instant inicio = clock.instant();
        publicarIniciado(job);
        Path diretorio = null;
        Desfecho desfecho;
        CodigoErro codigo = null;
        try {
            diretorio = area.criar(job);
            Saida resultado = executar(job, diretorio);
            long tamanhoZip = resultado.tamanhoZipBytes();
            eventos.concluido(job, resultado.extracao(), tamanhoZip);
            log.atInfo().addKeyValue("event", "processamento_concluido")
                    .addKeyValue("qtdFrames", resultado.extracao().qtdFrames())
                    .addKeyValue("tamanhoZipBytes", tamanhoZip).log("Vídeo processado");
            desfecho = Desfecho.concluido();
        } catch (RuntimeException e) {
            desfecho = tratarFalha(job, recebimento, e);
            codigo = desfecho.publicaFalha().orElse(null);
        } finally {
            area.limpar(diretorio);
        }
        registrar(desfecho, codigo, Duration.between(inicio, clock.instant()));
        return desfecho;
    }

    private record Saida(ResultadoExtracao extracao, long tamanhoZipBytes) {
    }

    private Saida executar(JobProcessamento job, Path diretorio) {
        if (area.espacoLivreBytes() < job.tamanhoBytes() + margemDisco) {
            throw new FalhaTransitoriaException("Espaço em disco insuficiente para o job");
        }
        Path original = diretorio.resolve(NOME_ORIGINAL + "." + job.formato());
        metricas.etapa("download", () -> {
            armazenamento.baixarOriginal(job.chaveVideo(), original);
            return null;
        });

        MetadadosVideo metadados = metricas.etapa("ffprobe", () -> extrator.analisar(original));
        Avaliacao avaliacao = regras.avaliar(metadados, job.formato());
        if (!avaliacao.aceito()) {
            throw new FalhaPermanenteException(avaliacao.rejeicao().orElseThrow(), "Arquivo recusado pelas regras");
        }
        if (avaliacao.formatoDivergente()) {
            metricas.formatoDivergente();
            log.atWarn().addKeyValue("event", "formato_divergente")
                    .addKeyValue("declarado", job.formato()).addKeyValue("real", metadados.formatName())
                    .log("O contêiner real não é o formato declarado");
        }

        Path frames = diretorio.resolve("frames");
        Duration limite = avaliacao.duracaoDesconhecida() ? regras.limiteExtracao() : null;
        ResultadoExtracao extraido = metricas.etapa("ffmpeg", () -> extrator.extrair(original, frames, limite));
        if (avaliacao.duracaoDesconhecida() && extraido.qtdFrames() > RegrasVideo.DURACAO_MAXIMA.toSeconds()) {
            throw new FalhaPermanenteException(CodigoErro.DURACAO_EXCEDIDA, "Vídeo sem duração passou do limite");
        }
        ResultadoExtracao resultado = extraido.comDuracao(metadados.duracao());

        long tamanhoZip = metricas.etapa("zip", () -> armazenamento.enviarZip(job.chaveZip(), frames));
        return new Saida(resultado, tamanhoZip);
    }

    private Desfecho tratarFalha(JobProcessamento job, Recebimento recebimento, RuntimeException erro) {
        if (Thread.currentThread().isInterrupted()) {
            log.atWarn().addKeyValue("event", "job_interrompido").log("Job interrompido pelo encerramento");
            return Desfecho.interrompido();
        }
        Desfecho desfecho = politica.decidir(erro, recebimento);
        logarFalha(erro, desfecho);
        if (desfecho.publicaFalha().isEmpty()) {
            return desfecho;
        }
        try {
            eventos.falhou(job, desfecho.falha());
            return desfecho;
        } catch (RuntimeException publicacao) {
            // Falha ao publicar o ProcessamentoFalhou: trata como transitória (o último recebimento vai para a DLQ)
            log.atError().addKeyValue("event", "publicacao_falhou").setCause(publicacao)
                    .log("Não foi possível publicar o ProcessamentoFalhou");
            return Desfecho.devolver(recebimento.ultimo() ? Duration.ZERO : visibilidadeAposErro);
        }
    }

    private void publicarIniciado(JobProcessamento job) {
        try {
            eventos.iniciado(job);
        } catch (RuntimeException e) {
            log.atWarn().addKeyValue("event", "publicacao_iniciado_falhou").addKeyValue("erro", e.getMessage())
                    .log("Não foi possível publicar o ProcessamentoIniciado; o job segue");
        }
    }

    private void logarFalha(RuntimeException erro, Desfecho desfecho) {
        if (erro instanceof FalhaPermanenteException permanente) {
            log.atWarn().addKeyValue("event", "processamento_falhou").addKeyValue("codigo", permanente.codigo())
                    .addKeyValue("permanente", true).log("Vídeo recusado: {}", erro.getMessage());
        } else {
            log.atError().addKeyValue("event", "processamento_erro").addKeyValue("permanente", false)
                    .addKeyValue("acao", desfecho.acao()).setCause(erro).log("Erro transitório no job");
        }
    }

    private void registrar(Desfecho desfecho, CodigoErro codigo, Duration duracao) {
        String resultado;
        if (desfecho.acao() == Desfecho.Acao.DEVOLVER && codigo == null) {
            resultado = "devolvido";
        } else {
            resultado = codigo == null ? "concluido" : "falhou";
        }
        metricas.duracao(resultado, duracao);
        metricas.resultado(resultado, codigo);
    }
}
