package br.com.fiap.soat.fiapx.processador.domain.processamento;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JobProcessamentoTest {

    static final String VIDEO = "3f1c9a2e-8b7d-4c6e-9f10-2a3b4c5d6e7f";
    static final String USUARIO = "a4c8e4d8-1071-4f2a-9b1c-2d3e4f5a6b7c";
    static final String CHAVE = "videos/" + USUARIO + "/" + VIDEO + "/original.mp4";

    private static JobProcessamento de(String video, String usuario, Integer tentativa, String chave, String formato,
                                       Long tamanho, Integer fps) {
        return JobProcessamento.de(video, usuario, tentativa, chave, formato, tamanho, fps);
    }

    @Test
    void aceitaOExemploDoContrato() {
        JobProcessamento job = de(VIDEO, USUARIO, 1, CHAVE, "mp4", 125_829_120L, 1);

        assertThat(job.videoId()).isEqualTo(UUID.fromString(VIDEO));
        assertThat(job.chaveVideo()).isEqualTo(CHAVE);
        assertThat(job.chaveZip()).isEqualTo("zips/" + USUARIO + "/" + VIDEO + "/frames.zip");
    }

    @Test
    void aceitaOLimiteDe500Mb() {
        assertThat(de(VIDEO, USUARIO, 2, CHAVE, "mp4", 524_288_000L, 1).tamanhoBytes()).isEqualTo(524_288_000L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"mov", "avi", "mkv", "webm"})
    void aceitaOsOutrosFormatos(String formato) {
        String chave = "videos/" + USUARIO + "/" + VIDEO + "/original." + formato;
        assertThat(de(VIDEO, USUARIO, 1, chave, formato, 10L, 1).formato()).isEqualTo(formato);
    }

    @Test
    void recusaChaveComPontoPonto() {
        String chave = "videos/" + USUARIO + "/../" + USUARIO + "/" + VIDEO + "/original.mp4";
        recusa(VIDEO, USUARIO, 1, chave, "mp4", 10L, 1);
    }

    @Test
    void recusaChaveDeOutroUsuario() {
        String chave = "videos/outro-usuario/" + VIDEO + "/original.mp4";
        recusa(VIDEO, USUARIO, 1, chave, "mp4", 10L, 1);
    }

    @Test
    void recusaChaveDeOutroVideo() {
        String chave = "videos/" + USUARIO + "/" + UUID.randomUUID() + "/original.mp4";
        recusa(VIDEO, USUARIO, 1, chave, "mp4", 10L, 1);
    }

    @Test
    void recusaFormatoQueNaoCombinaComAChave() {
        recusa(VIDEO, USUARIO, 1, CHAVE, "mov", 10L, 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"a/b", "..", "", "a b", "usuario%2F"})
    void recusaUsuarioComCaractereDeCaminho(String usuario) {
        recusa(VIDEO, usuario, 1, "videos/" + usuario + "/" + VIDEO + "/original.mp4", "mp4", 10L, 1);
    }

    @Test
    void recusaUsuarioComMaisDe64Caracteres() {
        String usuario = "a".repeat(65);
        recusa(VIDEO, usuario, 1, "videos/" + usuario + "/" + VIDEO + "/original.mp4", "mp4", 10L, 1);
    }

    @Test
    void recusaFpsDiferenteDeUm() {
        recusa(VIDEO, USUARIO, 1, CHAVE, "mp4", 10L, 2);
    }

    @ParameterizedTest
    @CsvSource({"600000000", "524288001", "0", "-1"})
    void recusaTamanhoForaDoLimite(long tamanho) {
        recusa(VIDEO, USUARIO, 1, CHAVE, "mp4", tamanho, 1);
    }

    @Test
    void recusaTentativaMenorQueUm() {
        recusa(VIDEO, USUARIO, 0, CHAVE, "mp4", 10L, 1);
    }

    @Test
    void recusaVideoIdQueNaoEUuid() {
        recusa("nao-e-uuid", USUARIO, 1, CHAVE, "mp4", 10L, 1);
    }

    @Test
    void recusaCampoAusente() {
        recusa(VIDEO, USUARIO, 1, null, "mp4", 10L, 1);
        recusa(null, USUARIO, 1, CHAVE, "mp4", 10L, 1);
        recusa(VIDEO, USUARIO, 1, CHAVE, "mp4", null, 1);
    }

    private static void recusa(String video, String usuario, Integer tentativa, String chave, String formato,
                               Long tamanho, Integer fps) {
        assertThatThrownBy(() -> de(video, usuario, tentativa, chave, formato, tamanho, fps))
                .isInstanceOf(PayloadInvalidoException.class);
    }
}
