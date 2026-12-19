package br.com.fiap.soat.fiapx.processador.adapters.out.ffmpeg;

import br.com.fiap.soat.fiapx.processador.domain.processamento.CodigoErro;
import br.com.fiap.soat.fiapx.processador.domain.processamento.FalhaPermanenteException;
import br.com.fiap.soat.fiapx.processador.domain.processamento.FalhaTransitoriaException;
import br.com.fiap.soat.fiapx.processador.domain.processamento.MetadadosVideo;
import br.com.fiap.soat.fiapx.processador.domain.processamento.ResultadoExtracao;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/** O adapter com "ffmpeg" e "ffprobe" falsos (scripts): o que o ffmpeg real não consegue produzir de forma estável. */
class FfmpegExtratorAdapterFalsoTest {

    @TempDir
    Path tmp;

    private Path script(String nome, String corpo) throws IOException {
        Path p = tmp.resolve(nome);
        Files.writeString(p, "#!/bin/sh\n" + corpo + "\n");
        Files.setPosixFilePermissions(p, PosixFilePermissions.fromString("rwxr-xr-x"));
        return p;
    }

    private FfmpegExtratorAdapter adapter(Path ffmpeg, Path ffprobe, Duration timeout) {
        return new FfmpegExtratorAdapter(ffmpeg.toString(), ffprobe.toString(), timeout, timeout, 1080);
    }

    private FfmpegExtratorAdapter adapterFfmpeg(String corpo) throws IOException {
        return adapter(script("ffmpeg", corpo), tmp.resolve("ffprobe-inexistente"), Duration.ofSeconds(10));
    }

    private Path entrada() throws IOException {
        return Files.writeString(tmp.resolve("entrada.mp4"), "x");
    }

    private Path frames() {
        return tmp.resolve("frames");
    }

    // O último argumento do ffmpeg é frames/frame_%04d.png; o script usa o diretório dele.
    private static final String DIR_SAIDA = "d=$(dirname \"$(eval echo \\${$#})\")\n";

    @Test
    void saidaZeroSemPngEhSemFrames() throws IOException {
        FfmpegExtratorAdapter adapter = adapterFfmpeg("exit 0");

        assertThatThrownBy(() -> adapter.extrair(entrada(), frames(), null))
                .isInstanceOfSatisfying(FalhaPermanenteException.class, e -> assertThat(e.codigo()).isEqualTo(CodigoErro.SEM_FRAMES));
    }

    @Test
    void saidaZeroComPngsDevolveAQuantidade() throws IOException {
        FfmpegExtratorAdapter adapter = adapterFfmpeg(DIR_SAIDA + "touch \"$d/frame_0001.png\" \"$d/frame_0002.png\" \"$d/outro.txt\"");

        ResultadoExtracao r = adapter.extrair(entrada(), frames(), null);

        assertThat(r.qtdFrames()).isEqualTo(2);
        assertThat(r.diretorio()).isEqualTo(frames());
        assertThat(r.duracao()).isNull();
        assertThat(r.comDuracao(Duration.ofSeconds(2)).duracaoSegundos()).isEqualTo(2.0);
    }

    @Test
    void saidaDiferenteDeZeroEhVideoInvalido() throws IOException {
        FfmpegExtratorAdapter adapter = adapterFfmpeg("echo 'Invalid data found when processing input' >&2; exit 183");

        assertThatThrownBy(() -> adapter.extrair(entrada(), frames(), null))
                .isInstanceOfSatisfying(FalhaPermanenteException.class, e -> {
                    assertThat(e.codigo()).isEqualTo(CodigoErro.VIDEO_INVALIDO);
                    assertThat(e.getMessage()).doesNotContain("Invalid data", tmp.toString());
                });
    }

    @Test
    void discoCheioEhTransitorio() throws IOException {
        FfmpegExtratorAdapter adapter = adapterFfmpeg("echo 'Error writing: No space left on device' >&2; exit 1");

        assertThatThrownBy(() -> adapter.extrair(entrada(), frames(), null)).isInstanceOf(FalhaTransitoriaException.class);
    }

    @Test
    void mortePorSinalEhTransitoria() throws IOException {
        FfmpegExtratorAdapter adapter = adapterFfmpeg("kill -9 $$");

        assertThatThrownBy(() -> adapter.extrair(entrada(), frames(), null)).isInstanceOf(FalhaTransitoriaException.class);
    }

    @Test
    void timeoutDoFfmpegEhTransitorioEOProcessoMorre() throws IOException {
        Path ffmpeg = script("ffmpeg", DIR_SAIDA + "echo $$ > \"$d/../pid\"\nsleep 60 &\necho $! > \"$d/../pid-filho\"\nwait");
        FfmpegExtratorAdapter adapter = adapter(ffmpeg, tmp.resolve("ffprobe-inexistente"), Duration.ofSeconds(2));

        long inicio = System.nanoTime();
        assertThatThrownBy(() -> adapter.extrair(entrada(), frames(), null)).isInstanceOf(FalhaTransitoriaException.class);

        assertThat(Duration.ofNanos(System.nanoTime() - inicio)).isLessThan(Duration.ofSeconds(20));
        for (String arquivo : new String[] {"pid", "pid-filho"}) {
            long pid = Long.parseLong(lerTexto(tmp.resolve(arquivo)).trim());
            await().atMost(Duration.ofSeconds(5)).until(() -> ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false) == false);
        }
    }

    @Test
    void ambienteLimpoSoComPath() throws IOException {
        FfmpegExtratorAdapter adapter = adapterFfmpeg(DIR_SAIDA + "env > \"$d/../env.txt\"\ntouch \"$d/frame_0001.png\"");

        adapter.extrair(entrada(), frames(), null);

        Set<String> variaveis = Arrays.stream(lerTexto(tmp.resolve("env.txt")).split("\n"))
                .map(l -> l.substring(0, Math.max(l.indexOf('='), 0))).collect(Collectors.toSet());
        assertThat(variaveis).contains("PATH").doesNotContain("HOME", "USER", "JAVA_HOME", "AWS_ACCESS_KEY_ID");
        assertThat(variaveis).isSubsetOf("PATH", "PWD", "SHLVL", "_", "OLDPWD");
    }

    @Test
    void comandoDoFfmpegTemOsFlagsDeSegurancaEOFiltroDaPoc() throws IOException {
        FfmpegExtratorAdapter adapter = adapterFfmpeg("exit 0");

        var comando = adapter.comandoFfmpeg(Path.of("/job/original.mp4"), Path.of("/job/frames"), Duration.ofSeconds(301));

        assertThat(comando).containsSequence("-nostdin", "-loglevel", "error", "-protocol_whitelist", "file", "-i", "/job/original.mp4", "-t", "301", "-vf");
        assertThat(comando.get(comando.indexOf("-vf") + 1))
                .isEqualTo("fps=1,scale=w='if(lte(iw,ih),min(iw,1080),-2)':h='if(lte(iw,ih),-2,min(ih,1080))'");
        assertThat(comando.getLast()).isEqualTo("/job/frames/frame_%04d.png");
        assertThat(adapter.comandoFfmpeg(Path.of("/a.mp4"), Path.of("/f"), null)).doesNotContain("-t");
    }

    @Test
    void ffprobeSemNostdinEComWhitelist() throws IOException {
        Path ffprobe = script("ffprobe", "echo \"$@\" > \"" + tmp.resolve("args.txt") + "\"\n"
                + "echo '{\"streams\":[{\"codec_type\":\"video\",\"width\":4,\"height\":2}],\"format\":{\"format_name\":\"avi\",\"duration\":\"1\"}}'");
        FfmpegExtratorAdapter adapter = adapter(tmp.resolve("ffmpeg-inexistente"), ffprobe, Duration.ofSeconds(10));

        MetadadosVideo m = adapter.analisar(entrada());

        assertThat(m.formatName()).isEqualTo("avi");
        assertThat(lerTexto(tmp.resolve("args.txt"))).startsWith("-v error -protocol_whitelist file -print_format json")
                .doesNotContain("-nostdin");
    }

    @Test
    void ffprobeComSaidaDiferenteDeZeroOuSemFormatoEhVideoInvalido() throws IOException {
        FfmpegExtratorAdapter falha = adapter(tmp.resolve("x"), script("ffprobe", "echo '{}'; exit 1"), Duration.ofSeconds(10));
        assertThatThrownBy(() -> falha.analisar(entrada()))
                .isInstanceOfSatisfying(FalhaPermanenteException.class, e -> assertThat(e.codigo()).isEqualTo(CodigoErro.VIDEO_INVALIDO));

        Path vazio = tmp.resolve("sub");
        Files.createDirectories(vazio);
        FfmpegExtratorAdapter semFormato = adapter(tmp.resolve("x"), script("ffprobe2", "echo '{}'"), Duration.ofSeconds(10));
        assertThatThrownBy(() -> semFormato.analisar(Files.writeString(vazio.resolve("a.mp4"), "x")))
                .isInstanceOfSatisfying(FalhaPermanenteException.class, e -> assertThat(e.codigo()).isEqualTo(CodigoErro.VIDEO_INVALIDO));
    }

    @Test
    void timeoutDoFfprobeEhTransitorio() throws IOException {
        FfmpegExtratorAdapter adapter = adapter(tmp.resolve("x"), script("ffprobe", "sleep 60"), Duration.ofSeconds(1));

        assertThatThrownBy(() -> adapter.analisar(entrada())).isInstanceOf(FalhaTransitoriaException.class);
    }

    @Test
    void binarioInexistenteEhTransitorio() throws IOException {
        FfmpegExtratorAdapter adapter = adapter(tmp.resolve("nao-existe"), tmp.resolve("nao-existe"), Duration.ofSeconds(1));

        assertThatThrownBy(() -> adapter.analisar(entrada())).isInstanceOf(FalhaTransitoriaException.class);
        assertThatThrownBy(() -> adapter.extrair(entrada(), frames(), null)).isInstanceOf(FalhaTransitoriaException.class);
    }

    private static String lerTexto(Path p) throws IOException {
        return Files.readString(p);
    }
}
