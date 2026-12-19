package br.com.fiap.soat.fiapx.processador.adapters.out.ffmpeg;

import br.com.fiap.soat.fiapx.processador.domain.processamento.MetadadosVideo;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class FfprobeSaidaMapperTest {

    @Test
    void mapeiaFormatoDuracaoEDimensoes() {
        String json = """
                {"streams":[{"codec_type":"audio"},{"codec_type":"video","width":320,"height":240,"duration":"2.5"}],
                 "format":{"format_name":"mov,mp4,m4a,3gp,3g2,mj2","duration":"3.000000"}}""";

        MetadadosVideo m = FfprobeSaidaMapper.de(json).orElseThrow();

        assertThat(m.formatName()).isEqualTo("mov,mp4,m4a,3gp,3g2,mj2");
        assertThat(m.duracao()).isEqualTo(Duration.ofSeconds(3));
        assertThat(m.temFaixaDeVideo()).isTrue();
        assertThat(m.largura()).isEqualTo(320);
        assertThat(m.altura()).isEqualTo(240);
    }

    @Test
    void semDuracaoNoFormatoUsaADaFaixa() {
        String json = """
                {"streams":[{"codec_type":"video","width":10,"height":10,"duration":"1.5"}],
                 "format":{"format_name":"matroska,webm"}}""";

        assertThat(FfprobeSaidaMapper.de(json).orElseThrow().duracao()).isEqualTo(Duration.ofMillis(1500));
    }

    @Test
    void duracaoAusenteOuInvalidaFicaNula() {
        for (String duracao : new String[] {"", ",\"duration\":\"N/A\"", ",\"duration\":\"-1\"", ",\"duration\":\"NaN\""}) {
            String json = "{\"streams\":[{\"codec_type\":\"video\"}],\"format\":{\"format_name\":\"matroska,webm\"" + duracao + "}}";
            assertThat(FfprobeSaidaMapper.de(json).orElseThrow().duracaoOpcional()).as(duracao).isEmpty();
        }
    }

    @Test
    void capaDeAudioNaoContaComoFaixaDeVideo() {
        String json = """
                {"streams":[{"codec_type":"audio"},{"codec_type":"video","disposition":{"attached_pic":1}}],
                 "format":{"format_name":"mp3","duration":"10"}}""";

        MetadadosVideo m = FfprobeSaidaMapper.de(json).orElseThrow();

        assertThat(m.temFaixaDeVideo()).isFalse();
        assertThat(m.largura()).isZero();
    }

    @Test
    void semFormatoOuComJsonInvalidoNaoMapeia() {
        assertThat(FfprobeSaidaMapper.de("{}")).isEqualTo(Optional.empty());
        assertThat(FfprobeSaidaMapper.de("{\"format\":{\"format_name\":\" \"}}")).isEmpty();
        assertThat(FfprobeSaidaMapper.de("")).isEmpty();
        assertThat(FfprobeSaidaMapper.de("não é json")).isEmpty();
    }
}
