package br.com.fiap.soat.fiapx.processador.domain.processamento;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

/** Saída do ffmpeg: os PNGs ({@code frame_0001.png} em diante) e a duração do ffprobe, se houve. */
public record ResultadoExtracao(int qtdFrames, Path diretorio, Duration duracao) {

    public ResultadoExtracao {
        if (qtdFrames < 1) {
            throw new IllegalArgumentException("Extração sem frames é SEM_FRAMES, não um resultado");
        }
    }

    /** O adapter do ffmpeg não conhece a duração; quem chama acrescenta a do ffprobe. */
    public ResultadoExtracao comDuracao(Duration duracaoFfprobe) {
        return new ResultadoExtracao(qtdFrames, diretorio, duracaoFfprobe);
    }

    /** Valor do {@code duracaoSegundos} do evento: sem duração, a quantidade de frames (1 fps). */
    public double duracaoSegundos() {
        return Optional.ofNullable(duracao).map(d -> d.toMillis() / 1000.0).filter(s -> s > 0).orElse((double) qtdFrames);
    }
}
