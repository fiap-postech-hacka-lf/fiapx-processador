package br.com.fiap.soat.fiapx.processador.domain.processamento;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RegrasVideoTest {

    static final String MP4 = "mov,mp4,m4a,3gp,3g2,mj2";
    static final String MKV = "matroska,webm";

    private final RegrasVideo regras = new RegrasVideo();

    private static MetadadosVideo meta(String formato, Duration duracao, boolean video) {
        return new MetadadosVideo(formato, duracao, video, 1280, 720);
    }

    @ParameterizedTest
    @CsvSource({"'mov,mp4,m4a,3gp,3g2,mj2',mp4", "'mov,mp4,m4a,3gp,3g2,mj2',mov", "avi,avi",
            "'matroska,webm',mkv", "'matroska,webm',webm"})
    void aceitaOsContaineresDosCincoFormatos(String formatName, String declarado) {
        RegrasVideo.Avaliacao a = regras.avaliar(meta(formatName, Duration.ofSeconds(3), true), declarado);

        assertThat(a.aceito()).isTrue();
        assertThat(a.formatoDivergente()).isFalse();
        assertThat(a.duracaoDesconhecida()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"hls", "concat", "image2", "mpegts", "", "flv"})
    void recusaContainerForaDaLista(String formatName) {
        RegrasVideo.Avaliacao a = regras.avaliar(meta(formatName, Duration.ofSeconds(3), true), "mp4");

        assertThat(a.rejeicao()).contains(CodigoErro.FORMATO_NAO_SUPORTADO);
    }

    @Test
    void formatNameNuloEFormatoNaoSuportado() {
        assertThat(regras.avaliar(meta(null, Duration.ofSeconds(3), true), "mp4").rejeicao())
                .contains(CodigoErro.FORMATO_NAO_SUPORTADO);
    }

    @Test
    void mkvRenomeadoParaMp4EDivergenciaENaoErro() {
        RegrasVideo.Avaliacao a = regras.avaliar(meta(MKV, Duration.ofSeconds(3), true), "mp4");

        assertThat(a.aceito()).isTrue();
        assertThat(a.formatoDivergente()).isTrue();
    }

    @Test
    void semFaixaDeVideoEVideoInvalido() {
        assertThat(regras.avaliar(meta(MP4, Duration.ofSeconds(3), false), "mp4").rejeicao())
                .contains(CodigoErro.VIDEO_INVALIDO);
    }

    @Test
    void formatoTemPrecedenciaSobreFaixaEDuracao() {
        assertThat(regras.avaliar(meta("hls", Duration.ofMinutes(10), false), "mp4").rejeicao())
                .contains(CodigoErro.FORMATO_NAO_SUPORTADO);
    }

    @ParameterizedTest
    @CsvSource({"300000,true", "301000,true", "301001,false", "360000,false"})
    void duracaoComToleranciaDeUmSegundo(long millis, boolean aceito) {
        RegrasVideo.Avaliacao a = regras.avaliar(meta(MP4, Duration.ofMillis(millis), true), "mp4");

        assertThat(a.aceito()).isEqualTo(aceito);
        if (!aceito) {
            assertThat(a.rejeicao()).contains(CodigoErro.DURACAO_EXCEDIDA);
        }
    }

    @Test
    void duracaoAusenteAceitaEPedeLimite() {
        RegrasVideo.Avaliacao a = regras.avaliar(meta(MKV, null, true), "webm");

        assertThat(a.aceito()).isTrue();
        assertThat(a.duracaoDesconhecida()).isTrue();
        assertThat(regras.limiteExtracao()).isEqualTo(Duration.ofSeconds(301));
    }

    @Test
    void limitesConfiguraveis() {
        RegrasVideo curta = new RegrasVideo(Duration.ofSeconds(10), Duration.ZERO);

        assertThat(curta.avaliar(meta(MP4, Duration.ofSeconds(11), true), "mp4").rejeicao())
                .contains(CodigoErro.DURACAO_EXCEDIDA);
    }

    @Test
    void metadadosExpoemADuracaoOpcional() {
        assertThat(meta(MP4, null, true).duracaoOpcional()).isEmpty();
        assertThat(meta(MP4, Duration.ofSeconds(1), true).duracaoOpcional()).contains(Duration.ofSeconds(1));
    }

    @Test
    void resultadoDaExtracaoUsaADuracaoOuAQuantidadeDeFrames() {
        assertThat(new ResultadoExtracao(3, Path.of("/x"), Duration.ofMillis(3500)).duracaoSegundos()).isEqualTo(3.5);
        assertThat(new ResultadoExtracao(7, Path.of("/x"), null).duracaoSegundos()).isEqualTo(7.0);
        assertThatThrownBy(() -> new ResultadoExtracao(0, Path.of("/x"), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void chaveDoZip() {
        assertThat(ChavesArmazenamento.zip("u1", java.util.UUID.fromString(JobProcessamentoTest.VIDEO)))
                .isEqualTo("zips/u1/" + JobProcessamentoTest.VIDEO + "/frames.zip");
    }
}
