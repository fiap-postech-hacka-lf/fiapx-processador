package br.com.fiap.soat.fiapx.processador.adapters.out.disco;

import br.com.fiap.soat.fiapx.processador.domain.processamento.JobProcessamento;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AreaTrabalhoAdapterTest {

    private static final String USUARIO = "a4c8e4d8-1071-4f2a-9b1c-2d3e4f5a6b7c";

    @TempDir
    Path tmp;

    private Path raiz;
    private AreaTrabalhoAdapter area;
    private JobProcessamento job;

    @BeforeEach
    void preparar() {
        raiz = tmp.resolve("trabalho");
        area = new AreaTrabalhoAdapter(raiz);
        UUID video = UUID.randomUUID();
        job = JobProcessamento.de(video.toString(), USUARIO, 2, "videos/" + USUARIO + "/" + video + "/original.mp4",
                "mp4", 10L, 1);
    }

    @Test
    void criaUmDiretorioPorJobComVideoETentativaNoNome() {
        Path um = area.criar(job);
        Path outro = area.criar(job);

        assertThat(um).isDirectory().isNotEqualTo(outro);
        assertThat(um.getParent()).isEqualTo(raiz.toAbsolutePath());
        assertThat(um.getFileName().toString()).startsWith(job.videoId() + "-2-");
    }

    @Test
    void limparApagaATodaArvoreENuncaFalhaComNuloOuInexistente() throws IOException {
        Path dir = area.criar(job);
        Files.createDirectories(dir.resolve("frames"));
        Files.writeString(dir.resolve("frames/frame_0001.png"), "x");

        area.limpar(dir);
        area.limpar(dir);
        area.limpar(null);

        assertThat(dir).doesNotExist();
        assertThat(raiz).isDirectory();
    }

    @Test
    void limparNaoSaiDaAreaDeTrabalho() throws IOException {
        Path fora = Files.createDirectory(tmp.resolve("fora"));
        Files.writeString(fora.resolve("a.txt"), "x");

        area.limpar(fora);
        area.limpar(raiz);

        assertThat(fora.resolve("a.txt")).exists();
    }

    @Test
    void esvaziarRemoveSobrasDeUmRestartMasMantemARaiz() throws IOException {
        Path sobra = Files.createDirectories(raiz.resolve("antigo/frames"));
        Files.writeString(sobra.resolve("frame_0001.png"), "x");
        Files.writeString(raiz.resolve("solto.mp4"), "x");

        area.esvaziar();

        assertThat(raiz).isDirectory();
        assertThat(raiz).isEmptyDirectory();
    }

    @Test
    void espacoLivreEPositivo() {
        assertThat(area.espacoLivreBytes()).isPositive();
    }
}
