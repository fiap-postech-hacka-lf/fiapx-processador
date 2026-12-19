package br.com.fiap.soat.fiapx.processador.domain.processamento;

import java.time.Duration;
import java.util.Optional;

/** O que o ffprobe informou. A duração é opcional (comum em {@code webm} gravado no navegador). */
public record MetadadosVideo(String formatName, Duration duracao, boolean temFaixaDeVideo, int largura, int altura) {

    public Optional<Duration> duracaoOpcional() {
        return Optional.ofNullable(duracao);
    }
}
