package br.com.fiap.soat.fiapx.processador.application.processamento.port;

import br.com.fiap.soat.fiapx.processador.domain.processamento.MetadadosVideo;
import br.com.fiap.soat.fiapx.processador.domain.processamento.ResultadoExtracao;

import java.nio.file.Path;
import java.time.Duration;

/**
 * Único ponto de contato com o ffprobe e o ffmpeg. Falha permanente: {@code FalhaPermanenteException};
 * qualquer outra falha é transitória ({@code FalhaTransitoriaException}).
 */
public interface ExtratorFramesPort {

    /** Roda o ffprobe. Arquivo que ele não consegue ler é {@code VIDEO_INVALIDO}. */
    MetadadosVideo analisar(Path arquivo);

    /**
     * Extrai 1 frame por segundo para {@code destino} ({@code frame_0001.png} em diante).
     *
     * @param limite quando não nulo, só os primeiros {@code limite} do vídeo (usado sem duração no ffprobe, F5-i)
     * @return o resultado, com a duração em branco (o chamador acrescenta a do ffprobe)
     * @throws br.com.fiap.soat.fiapx.processador.domain.processamento.FalhaPermanenteException
     *         {@code VIDEO_INVALIDO} (ffmpeg falhou) ou {@code SEM_FRAMES} (terminou bem e não gerou PNG)
     */
    ResultadoExtracao extrair(Path arquivo, Path destino, Duration limite);
}
