package br.com.fiap.soat.fiapx.processador.adapters.out.ffmpeg;

import br.com.fiap.soat.fiapx.processador.adapters.out.ffmpeg.ExecutorProcesso.Resultado;
import br.com.fiap.soat.fiapx.processador.application.processamento.port.ExtratorFramesPort;
import br.com.fiap.soat.fiapx.processador.domain.processamento.CodigoErro;
import br.com.fiap.soat.fiapx.processador.domain.processamento.FalhaPermanenteException;
import br.com.fiap.soat.fiapx.processador.domain.processamento.FalhaTransitoriaException;
import br.com.fiap.soat.fiapx.processador.domain.processamento.MetadadosVideo;
import br.com.fiap.soat.fiapx.processador.domain.processamento.ResultadoExtracao;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * ffprobe e ffmpeg via {@code ProcessBuilder} (F5-j, seção 3.4). O stderr vai só para o log, truncado:
 * nunca para a exceção, que chega ao evento.
 */
@Slf4j
@Component
public class FfmpegExtratorAdapter implements ExtratorFramesPort {

    static final String PADRAO_FRAME = "frame_%04d.png";
    private static final String SEM_ESPACO = "No space left on device";
    /**
     * Morte por sinal do ambiente (128 + sinal): 137 = SIGKILL (ex.: falta de memória), 143 = SIGTERM. Não vale
     * "qualquer código ≥ 128": o ffmpeg também sai com 183, 234 etc. (o byte baixo do seu código de erro).
     */
    private static final Set<Integer> MORTE_POR_SINAL = Set.of(137, 143);

    private final ExecutorProcesso executor = new ExecutorProcesso();
    private final String ffmpeg;
    private final String ffprobe;
    private final Duration timeoutFfprobe;
    private final Duration timeoutFfmpeg;
    private final int ladoMenorMaximo;

    public FfmpegExtratorAdapter(
            @Value("${fiapx.processador.ffmpeg:ffmpeg}") String ffmpeg,
            @Value("${fiapx.processador.ffprobe:ffprobe}") String ffprobe,
            @Value("${fiapx.processador.timeout-ffprobe:PT30S}") Duration timeoutFfprobe,
            @Value("${fiapx.processador.timeout-ffmpeg:PT10M}") Duration timeoutFfmpeg,
            @Value("${fiapx.processador.lado-menor-maximo:1080}") int ladoMenorMaximo) {
        this.ffmpeg = ffmpeg;
        this.ffprobe = ffprobe;
        this.timeoutFfprobe = timeoutFfprobe;
        this.timeoutFfmpeg = timeoutFfmpeg;
        this.ladoMenorMaximo = ladoMenorMaximo;
    }

    @Override
    public MetadadosVideo analisar(Path arquivo) {
        // O ffprobe não tem -nostdin (no 4.4 ele engole a opção seguinte); o stdin já é fechado pelo executor.
        List<String> comando = List.of(ffprobe, "-v", "error", "-protocol_whitelist", "file",
                "-print_format", "json", "-show_format", "-show_streams", arquivo.toString());
        Resultado r = executor.executar(comando, arquivo.toAbsolutePath().getParent(), timeoutFfprobe);
        if (r.codigoSaida() != 0) {
            falhaDoProcesso("ffprobe", r);
        }
        return FfprobeSaidaMapper.de(r.stdoutTexto()).orElseThrow(() -> {
            log.warn("ffprobe sem formato reconhecido. stderr (final): {}", r.stderrFinal());
            return new FalhaPermanenteException(CodigoErro.VIDEO_INVALIDO, "ffprobe não reconheceu o arquivo");
        });
    }

    @Override
    public ResultadoExtracao extrair(Path arquivo, Path destino, Duration limite) {
        try {
            Files.createDirectories(destino);
        } catch (IOException e) {
            throw new FalhaTransitoriaException("Não foi possível criar o diretório dos frames", e);
        }
        Resultado r = executor.executar(comandoFfmpeg(arquivo, destino, limite), destino.getParent(), timeoutFfmpeg);
        if (r.codigoSaida() != 0) {
            falhaDoProcesso("ffmpeg", r);
        }
        int qtd = contarFrames(destino);
        if (qtd == 0) {
            log.warn("ffmpeg terminou sem gerar frames. stderr (final): {}", r.stderrFinal());
            throw new FalhaPermanenteException(CodigoErro.SEM_FRAMES, "O vídeo não gerou nenhum frame");
        }
        return new ResultadoExtracao(qtd, destino, null);
    }

    List<String> comandoFfmpeg(Path arquivo, Path destino, Duration limite) {
        List<String> comando = new ArrayList<>(List.of(ffmpeg, "-hide_banner", "-nostdin", "-loglevel", "error",
                "-protocol_whitelist", "file", "-i", arquivo.toString()));
        if (limite != null) {
            comando.addAll(List.of("-t", String.valueOf(limite.toSeconds())));
        }
        comando.add("-vf");
        comando.add("fps=1,scale=w='if(lte(iw,ih),min(iw,%1$d),-2)':h='if(lte(iw,ih),-2,min(ih,%1$d))'"
                .formatted(ladoMenorMaximo));
        comando.add(destino.resolve(PADRAO_FRAME).toString());
        return comando;
    }

    /** Saída diferente de 0: disco cheio e morte por sinal são transitórios; o resto é arquivo ruim. */
    private void falhaDoProcesso(String programa, Resultado r) {
        String stderr = r.stderrFinal();
        log.warn("{} terminou com código {}. stderr (final): {}", programa, r.codigoSaida(), stderr);
        if (MORTE_POR_SINAL.contains(r.codigoSaida()) || stderr.contains(SEM_ESPACO)) {
            throw new FalhaTransitoriaException(programa + " falhou por causa do ambiente (código " + r.codigoSaida() + ")");
        }
        throw new FalhaPermanenteException(CodigoErro.VIDEO_INVALIDO, programa + " não conseguiu ler o vídeo");
    }

    private static int contarFrames(Path destino) {
        try (Stream<Path> arquivos = Files.list(destino)) {
            return (int) arquivos.filter(p -> p.getFileName().toString().matches("frame_\\d{4,}\\.png")).count();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
