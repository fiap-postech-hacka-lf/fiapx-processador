package br.com.fiap.soat.fiapx.processador.application.processamento;

import br.com.fiap.soat.fiapx.processador.application.processamento.port.AreaTrabalhoPort;
import br.com.fiap.soat.fiapx.processador.application.processamento.port.ArmazenamentoPort;
import br.com.fiap.soat.fiapx.processador.application.processamento.port.EventosProcessamentoPort;
import br.com.fiap.soat.fiapx.processador.application.processamento.port.ExtratorFramesPort;
import br.com.fiap.soat.fiapx.processador.domain.processamento.CodigoErro;
import br.com.fiap.soat.fiapx.processador.domain.processamento.Desfecho;
import br.com.fiap.soat.fiapx.processador.domain.processamento.Desfecho.Acao;
import br.com.fiap.soat.fiapx.processador.domain.processamento.FalhaPermanenteException;
import br.com.fiap.soat.fiapx.processador.domain.processamento.FalhaTransitoriaException;
import br.com.fiap.soat.fiapx.processador.domain.processamento.JobProcessamento;
import br.com.fiap.soat.fiapx.processador.domain.processamento.MetadadosVideo;
import br.com.fiap.soat.fiapx.processador.domain.processamento.Recebimento;
import br.com.fiap.soat.fiapx.processador.domain.processamento.ResultadoExtracao;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
import org.springframework.util.unit.DataSize;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProcessarVideoUseCaseTest {

    private static final String USUARIO = "a4c8e4d8-1071-4f2a-9b1c-2d3e4f5a6b7c";
    private static final Duration APOS_ERRO = Duration.ofSeconds(30);

    @TempDir
    Path tmp;

    private ArmazenamentoPort armazenamento;
    private ExtratorFramesPort extrator;
    private EventosProcessamentoPort eventos;
    private AreaTrabalhoPort area;
    private ProcessarVideoUseCase useCase;
    private JobProcessamento job;
    private Path diretorio;
    private Path frames;

    @BeforeEach
    void preparar() throws Exception {
        armazenamento = mock(ArmazenamentoPort.class);
        extrator = mock(ExtratorFramesPort.class);
        eventos = mock(EventosProcessamentoPort.class);
        area = mock(AreaTrabalhoPort.class);
        diretorio = Files.createDirectory(tmp.resolve("job"));
        frames = diretorio.resolve("frames");
        when(area.criar(any())).thenReturn(diretorio);
        when(area.espacoLivreBytes()).thenReturn(Long.MAX_VALUE);
        useCase = novo(Duration.ofMinutes(5));
        UUID video = UUID.randomUUID();
        job = JobProcessamento.de(video.toString(), USUARIO, 1, "videos/" + USUARIO + "/" + video + "/original.mp4",
                "mp4", 1_000_000L, 1);
        when(armazenamento.enviarZip(eq(job.chaveZip()), any())).thenReturn(4096L);
    }

    @AfterEach
    void limparInterrupcao() {
        Thread.interrupted();
    }

    private ProcessarVideoUseCase novo(Duration duracaoMaxima) {
        return new ProcessarVideoUseCase(armazenamento, extrator, eventos, area,
                new MetricasProcessamento(new SimpleMeterRegistry()),
                Clock.fixed(Instant.parse("2026-12-19T12:00:00Z"), ZoneOffset.UTC),
                duracaoMaxima, Duration.ofSeconds(1), APOS_ERRO, DataSize.ofGigabytes(1));
    }

    private MetadadosVideo mp4(Duration duracao) {
        return new MetadadosVideo("mov,mp4,m4a,3gp,3g2,mj2", duracao, true, 1280, 720);
    }

    private void extratorOk(Duration duracao, int frames) {
        when(extrator.analisar(any())).thenReturn(mp4(duracao));
        when(extrator.extrair(any(), any(), any())).thenReturn(new ResultadoExtracao(frames, this.frames, null));
    }

    @Test
    void sucessoPublicaIniciadoEConcluidoNaOrdemEApagaOJob() {
        extratorOk(Duration.ofSeconds(3), 3);

        Desfecho desfecho = useCase.processar(job, new Recebimento(1, 3));

        assertThat(desfecho).isEqualTo(Desfecho.concluido());
        InOrder ordem = inOrder(eventos, armazenamento, extrator, area);
        ordem.verify(eventos).iniciado(job);
        ordem.verify(area).criar(job);
        ordem.verify(armazenamento).baixarOriginal(eq(job.chaveVideo()), eq(diretorio.resolve("original.mp4")));
        ordem.verify(extrator).analisar(diretorio.resolve("original.mp4"));
        ordem.verify(extrator).extrair(eq(diretorio.resolve("original.mp4")), eq(frames), isNull());
        ordem.verify(armazenamento).enviarZip(job.chaveZip(), frames);
        ordem.verify(eventos).concluido(eq(job), any(ResultadoExtracao.class), eq(4096L));
        ordem.verify(area).limpar(diretorio);
        verify(eventos, never()).falhou(any(), any());
    }

    @Test
    void concluidoLevaADuracaoDoFfprobe() {
        extratorOk(Duration.ofMillis(2800), 3);

        useCase.processar(job, new Recebimento(1, 3));

        var resultado = org.mockito.ArgumentCaptor.forClass(ResultadoExtracao.class);
        verify(eventos).concluido(eq(job), resultado.capture(), anyLong());
        assertThat(resultado.getValue().duracaoSegundos()).isEqualTo(2.8);
    }

    @Test
    void falhaAoPublicarIniciadoSoViraLog() {
        extratorOk(Duration.ofSeconds(3), 3);
        doThrow(new RuntimeException("sns fora")).when(eventos).iniciado(job);

        assertThat(useCase.processar(job, new Recebimento(1, 3))).isEqualTo(Desfecho.concluido());
        verify(eventos).concluido(eq(job), any(), anyLong());
    }

    @Test
    void arquivoExpiradoEPermanenteESemExtrair() {
        doThrow(new FalhaPermanenteException(CodigoErro.ARQUIVO_EXPIRADO, "x"))
                .when(armazenamento).baixarOriginal(any(), any());

        Desfecho desfecho = useCase.processar(job, new Recebimento(1, 3));

        assertThat(desfecho).isEqualTo(Desfecho.apagarComFalha(CodigoErro.ARQUIVO_EXPIRADO));
        verify(eventos).falhou(job, CodigoErro.ARQUIVO_EXPIRADO);
        verify(extrator, never()).analisar(any());
        verify(area).limpar(diretorio);
    }

    @Test
    void duracaoAcimaDoLimiteEncerraSemExtrair() {
        when(extrator.analisar(any())).thenReturn(mp4(Duration.ofSeconds(301).plusMillis(1)));

        Desfecho desfecho = useCase.processar(job, new Recebimento(1, 3));

        assertThat(desfecho).isEqualTo(Desfecho.apagarComFalha(CodigoErro.DURACAO_EXCEDIDA));
        verify(eventos).falhou(job, CodigoErro.DURACAO_EXCEDIDA);
        verify(extrator, never()).extrair(any(), any(), any());
        verify(armazenamento, never()).enviarZip(any(), any());
    }

    @Test
    void formatoNaoSuportadoEncerraSemExtrair() {
        when(extrator.analisar(any())).thenReturn(new MetadadosVideo("hls", Duration.ofSeconds(3), true, 1, 1));

        assertThat(useCase.processar(job, new Recebimento(1, 3)))
                .isEqualTo(Desfecho.apagarComFalha(CodigoErro.FORMATO_NAO_SUPORTADO));
        verify(extrator, never()).extrair(any(), any(), any());
    }

    @Test
    void semFaixaDeVideoEVideoInvalido() {
        when(extrator.analisar(any())).thenReturn(new MetadadosVideo("mov,mp4,m4a,3gp,3g2,mj2", Duration.ofSeconds(3),
                false, 0, 0));

        assertThat(useCase.processar(job, new Recebimento(1, 3)))
                .isEqualTo(Desfecho.apagarComFalha(CodigoErro.VIDEO_INVALIDO));
    }

    @Test
    void formatoDivergenteNaoEErro() {
        when(extrator.analisar(any())).thenReturn(new MetadadosVideo("matroska,webm", Duration.ofSeconds(3), true, 1, 1));
        when(extrator.extrair(any(), any(), any())).thenReturn(new ResultadoExtracao(3, frames, null));

        assertThat(useCase.processar(job, new Recebimento(1, 3))).isEqualTo(Desfecho.concluido());
    }

    @Test
    void semDuracaoExtraiComLimiteESePassarDe300FramesEExcedida() {
        when(extrator.analisar(any())).thenReturn(mp4(null));
        when(extrator.extrair(any(), any(), eq(Duration.ofSeconds(301))))
                .thenReturn(new ResultadoExtracao(301, frames, null));

        assertThat(useCase.processar(job, new Recebimento(1, 3)))
                .isEqualTo(Desfecho.apagarComFalha(CodigoErro.DURACAO_EXCEDIDA));
        verify(armazenamento, never()).enviarZip(any(), any());
    }

    @Test
    void semDuracaoAte300FramesConclui() {
        when(extrator.analisar(any())).thenReturn(mp4(null));
        when(extrator.extrair(any(), any(), eq(Duration.ofSeconds(301))))
                .thenReturn(new ResultadoExtracao(120, frames, null));

        assertThat(useCase.processar(job, new Recebimento(1, 3))).isEqualTo(Desfecho.concluido());
        var resultado = org.mockito.ArgumentCaptor.forClass(ResultadoExtracao.class);
        verify(eventos).concluido(eq(job), resultado.capture(), anyLong());
        assertThat(resultado.getValue().duracaoSegundos()).isEqualTo(120.0);
    }

    @Test
    void semFramesEPermanente() {
        when(extrator.analisar(any())).thenReturn(mp4(Duration.ofSeconds(3)));
        when(extrator.extrair(any(), any(), any()))
                .thenThrow(new FalhaPermanenteException(CodigoErro.SEM_FRAMES, "x"));

        assertThat(useCase.processar(job, new Recebimento(2, 3)))
                .isEqualTo(Desfecho.apagarComFalha(CodigoErro.SEM_FRAMES));
        verify(eventos).falhou(job, CodigoErro.SEM_FRAMES);
    }

    @Test
    void transitorioAntesDoUltimoRecebimentoDevolveCom30sESemEvento() {
        doThrow(new FalhaTransitoriaException("s3 fora")).when(armazenamento).baixarOriginal(any(), any());

        for (int numero : new int[]{1, 2}) {
            assertThat(useCase.processar(job, new Recebimento(numero, 3))).isEqualTo(Desfecho.devolver(APOS_ERRO));
        }
        verify(eventos, never()).falhou(any(), any());
        verify(area, org.mockito.Mockito.times(2)).limpar(diretorio);
    }

    @Test
    void transitorioNoUltimoRecebimentoPublicaErroInternoEDevolveCom0() {
        doThrow(new RuntimeException("boom")).when(armazenamento).baixarOriginal(any(), any());

        Desfecho desfecho = useCase.processar(job, new Recebimento(3, 3));

        assertThat(desfecho).isEqualTo(Desfecho.devolverComFalha(CodigoErro.ERRO_INTERNO, Duration.ZERO));
        verify(eventos).falhou(job, CodigoErro.ERRO_INTERNO);
    }

    @Test
    void discoInsuficienteETransitorioSemBaixar() {
        when(area.espacoLivreBytes()).thenReturn(DataSize.ofGigabytes(1).toBytes());

        assertThat(useCase.processar(job, new Recebimento(1, 3)).acao()).isEqualTo(Acao.DEVOLVER);
        verify(armazenamento, never()).baixarOriginal(any(), any());
        verify(area).limpar(diretorio);
    }

    @Test
    void falhaAoPublicarConcluidoVaiParaOCaminhoTransitorio() {
        extratorOk(Duration.ofSeconds(3), 3);
        doThrow(new RuntimeException("sns fora")).when(eventos).concluido(any(), any(), anyLong());

        assertThat(useCase.processar(job, new Recebimento(1, 3))).isEqualTo(Desfecho.devolver(APOS_ERRO));
        verify(area).limpar(diretorio);
    }

    @Test
    void falhaAoPublicarFalhouNaoApagaAMensagem() {
        when(extrator.analisar(any())).thenReturn(mp4(Duration.ofHours(1)));
        doThrow(new RuntimeException("sns fora")).when(eventos).falhou(any(), any());

        assertThat(useCase.processar(job, new Recebimento(1, 3))).isEqualTo(Desfecho.devolver(APOS_ERRO));
        assertThat(useCase.processar(job, new Recebimento(3, 3))).isEqualTo(Desfecho.devolver(Duration.ZERO));
    }

    @Test
    void threadInterrompidaDevolveJaSemPublicarResultado() {
        when(extrator.analisar(any())).thenAnswer(i -> {
            Thread.currentThread().interrupt();
            throw new FalhaTransitoriaException("Execução interrompida");
        });

        assertThat(useCase.processar(job, new Recebimento(1, 3))).isEqualTo(Desfecho.interrompido());
        verify(eventos, never()).falhou(any(), any());
        verify(eventos, never()).concluido(any(), any(), anyLong());
        verify(area).limpar(diretorio);
    }

    @Test
    void falhaAoCriarOAreaDeTrabalhoNaoQuebraALimpezaNula() {
        when(area.criar(any())).thenThrow(new FalhaTransitoriaException("sem disco"));

        assertThat(useCase.processar(job, new Recebimento(1, 3)).acao()).isEqualTo(Acao.DEVOLVER);
        verify(area).limpar(null);
    }
}
