package br.com.fiap.soat.fiapx.processador.adapters.out.ffmpeg;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import br.com.fiap.soat.fiapx.processador.domain.processamento.MetadadosVideo;

import java.time.Duration;
import java.util.Optional;

/** JSON do {@code ffprobe -print_format json -show_format -show_streams} → {@link MetadadosVideo}. */
final class FfprobeSaidaMapper {

    private static final ObjectMapper JSON = new ObjectMapper();

    private FfprobeSaidaMapper() {
    }

    /** @return vazio se o JSON não traz o {@code format_name} (o ffprobe não reconheceu o arquivo) */
    static Optional<MetadadosVideo> de(String json) {
        JsonNode raiz;
        try {
            raiz = JSON.readTree(json);
        } catch (JsonProcessingException e) {
            return Optional.empty();
        }
        if (raiz == null) {
            return Optional.empty();
        }
        JsonNode format = raiz.path("format");
        String formatName = format.path("format_name").asText(null);
        if (formatName == null || formatName.isBlank()) {
            return Optional.empty();
        }
        JsonNode video = primeiraFaixaDeVideo(raiz.path("streams"));
        Duration duracao = duracao(format.path("duration"));
        if (duracao == null && video != null) {
            duracao = duracao(video.path("duration"));
        }
        return Optional.of(new MetadadosVideo(formatName, duracao, video != null,
                video == null ? 0 : video.path("width").asInt(0),
                video == null ? 0 : video.path("height").asInt(0)));
    }

    /** Capa de áudio (imagem anexada) não é faixa de vídeo. */
    private static JsonNode primeiraFaixaDeVideo(JsonNode streams) {
        for (JsonNode stream : streams) {
            boolean video = "video".equals(stream.path("codec_type").asText());
            boolean capa = stream.path("disposition").path("attached_pic").asInt(0) == 1;
            if (video && !capa) {
                return stream;
            }
        }
        return null;
    }

    /** O ffprobe escreve a duração como texto em segundos; ausente ou {@code N/A} → nula. */
    private static Duration duracao(JsonNode no) {
        if (no.isMissingNode() || no.isNull()) {
            return null;
        }
        try {
            double segundos = Double.parseDouble(no.asText());
            return Double.isFinite(segundos) && segundos >= 0 ? Duration.ofNanos(Math.round(segundos * 1_000_000_000d)) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
