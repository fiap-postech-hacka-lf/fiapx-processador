package br.com.fiap.soat.fiapx.processador.adapters.out.ffmpeg;

import br.com.fiap.soat.fiapx.processador.domain.processamento.CodigoErro;
import br.com.fiap.soat.fiapx.processador.domain.processamento.FalhaPermanenteException;
import br.com.fiap.soat.fiapx.processador.domain.processamento.MetadadosVideo;
import br.com.fiap.soat.fiapx.processador.domain.processamento.RegrasVideo;
import br.com.fiap.soat.fiapx.processador.domain.processamento.ResultadoExtracao;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** O adapter contra o ffmpeg e o ffprobe reais (local 4.4, CI 6.1, imagem 8.1). As fixtures vêm do gerar-fixtures.sh. */
class FfmpegExtratorAdapterIT {

    private static final Path FIXTURES = Path.of("src/test/resources/fixtures");

    @TempDir
    Path tmp;

    private final FfmpegExtratorAdapter adapter =
            new FfmpegExtratorAdapter("ffmpeg", "ffprobe", Duration.ofSeconds(30), Duration.ofMinutes(2), 1080);

    /** Copia a fixture para o diretório do job (o ffprobe grava stdout/stderr ao lado do arquivo). */
    private Path fixture(String nome) throws IOException {
        return Files.copy(FIXTURES.resolve(nome), tmp.resolve(nome));
    }

    private static CodigoErro codigoDe(Throwable t) {
        assertThat(t).isInstanceOf(FalhaPermanenteException.class);
        return ((FalhaPermanenteException) t).codigo();
    }

    private static BufferedImage ler(Path png) throws IOException {
        return ImageIO.read(png.toFile());
    }

    @Test
    void validoDe3SegundosGera3FramesComONomeEsperado() throws IOException {
        Path video = fixture("valido-3s.mp4");

        MetadadosVideo m = adapter.analisar(video);
        ResultadoExtracao r = adapter.extrair(video, tmp.resolve("frames"), null);

        assertThat(m.formatName()).contains("mp4");
        assertThat(m.duracao()).isBetween(Duration.ofMillis(2900), Duration.ofMillis(3100));
        assertThat(m.temFaixaDeVideo()).isTrue();
        assertThat(new RegrasVideo().avaliar(m, "mp4").aceito()).isTrue();
        assertThat(r.qtdFrames()).isBetween(2, 4); // CA03.1 / QF5-03: ± 1 frame entre as versões do ffmpeg
        for (int i = 1; i <= r.qtdFrames(); i++) {
            assertThat(r.diretorio().resolve("frame_%04d.png".formatted(i))).isRegularFile();
        }
        assertThat(ler(r.diretorio().resolve("frame_0001.png")).getWidth()).isEqualTo(320);
    }

    @Test
    void quatroKViraFullHd() throws IOException {
        Path video = fixture("4k-2s.mp4");

        ResultadoExtracao r = adapter.extrair(video, tmp.resolve("frames"), null);

        BufferedImage png = ler(r.diretorio().resolve("frame_0001.png"));
        assertThat(png.getWidth()).isEqualTo(1920);
        assertThat(png.getHeight()).isEqualTo(1080);
    }

    @Test
    void setecentosEVinteNaoAmplia() throws IOException {
        Path video = gerar("720p.mp4", "1280x720");

        ResultadoExtracao r = adapter.extrair(video, tmp.resolve("frames"), null);

        BufferedImage png = ler(r.diretorio().resolve("frame_0001.png"));
        assertThat(png.getWidth()).isEqualTo(1280);
        assertThat(png.getHeight()).isEqualTo(720);
    }

    @Test
    void retratoLimitaOLadoMenorA1080() throws IOException {
        Path video = gerar("retrato.mp4", "2160x3840");

        ResultadoExtracao r = adapter.extrair(video, tmp.resolve("frames"), null);

        BufferedImage png = ler(r.diretorio().resolve("frame_0001.png"));
        assertThat(png.getWidth()).isEqualTo(1080);
        assertThat(png.getHeight()).isEqualTo(1920);
    }

    @Test
    void longoDeSeisMinutosEhRejeitadoPelasRegrasSemChamarOFfmpeg() throws IOException {
        Path video = fixture("longo-6min.mp4");
        Path marcador = tmp.resolve("ffmpeg-foi-chamado");
        Path ffmpegFalso = tmp.resolve("ffmpeg");
        Files.writeString(ffmpegFalso, "#!/bin/sh\ntouch '" + marcador + "'\n");
        Files.setPosixFilePermissions(ffmpegFalso, PosixFilePermissions.fromString("rwxr-xr-x"));
        FfmpegExtratorAdapter comFalso =
                new FfmpegExtratorAdapter(ffmpegFalso.toString(), "ffprobe", Duration.ofSeconds(30), Duration.ofMinutes(2), 1080);

        MetadadosVideo m = comFalso.analisar(video);
        var avaliacao = new RegrasVideo().avaliar(m, "mp4");

        assertThat(m.duracao()).isBetween(Duration.ofSeconds(359), Duration.ofSeconds(361));
        assertThat(avaliacao.rejeicao()).contains(CodigoErro.DURACAO_EXCEDIDA);
        assertThat(marcador).doesNotExist(); // quem decide extrair é o caso de uso, depois das regras
    }

    @Test
    void corrompidoEhVideoInvalido() throws IOException {
        Path video = fixture("corrompido.mp4");

        assertThat(catchThrowable(() -> adapter.analisar(video))).satisfies(t -> assertThat(codigoDe(t)).isEqualTo(CodigoErro.VIDEO_INVALIDO));
        assertThat(catchThrowable(() -> adapter.extrair(video, tmp.resolve("frames"), null)))
                .satisfies(t -> {
                    assertThat(codigoDe(t)).isEqualTo(CodigoErro.VIDEO_INVALIDO);
                    assertThat(t.getMessage()).doesNotContain("moov", "Invalid data", tmp.toString()); // o stderr fica só no log
                });
    }

    /**
     * QF5-02: com o ffmpeg real, "sem quadros decodificáveis" termina com código ≠ 0 nas 3 versões, então o
     * resultado é VIDEO_INVALIDO. O SEM_FRAMES (saída 0 sem PNG) é coberto no teste com o ffmpeg falso.
     */
    @Test
    void semFramesDecodificaveisTerminaComSaidaDiferenteDeZero() throws IOException {
        Path video = fixture("sem-frames.mp4");

        MetadadosVideo m = adapter.analisar(video); // o moov está íntegro: o ffprobe lê o cabeçalho
        assertThat(m.temFaixaDeVideo()).isTrue();
        assertThat(catchThrowable(() -> adapter.extrair(video, tmp.resolve("frames"), null)))
                .satisfies(t -> assertThat(codigoDe(t)).isEqualTo(CodigoErro.VIDEO_INVALIDO));
        assertThat(tmp.resolve("frames")).isEmptyDirectory();
    }

    /** QF5-01 e TM-08: o ffprobe falha antes de informar o formato (VIDEO_INVALIDO) e ninguém conecta na porta. */
    @Test
    void playlistDisfarcadaFalhaSemAbrirConexao() throws Exception {
        Path video = fixture("playlist-disfarcada.mp4");
        AtomicInteger conexoes = new AtomicInteger();
        try (ServerSocket servidor = new ServerSocket(18089, 5, InetAddress.getLoopbackAddress())) {
            servidor.setSoTimeout(200);
            Thread aceitador = Thread.ofVirtual().start(() -> aceitar(servidor, conexoes));

            assertThat(catchThrowable(() -> adapter.analisar(video))).satisfies(t -> assertThat(codigoDe(t)).isEqualTo(CodigoErro.VIDEO_INVALIDO));
            assertThat(catchThrowable(() -> adapter.extrair(video, tmp.resolve("frames"), null)))
                    .satisfies(t -> assertThat(codigoDe(t)).isEqualTo(CodigoErro.VIDEO_INVALIDO));
            Thread.sleep(500);
            servidor.close();
            aceitador.join();
        }

        assertThat(conexoes).hasValue(0);
    }

    private static void aceitar(ServerSocket servidor, AtomicInteger conexoes) {
        while (!servidor.isClosed()) {
            try (Socket s = servidor.accept()) {
                conexoes.incrementAndGet();
            } catch (java.net.SocketTimeoutException e) {
                // só dá a volta no laço
            } catch (IOException e) {
                return;
            }
        }
    }

    private Path gerar(String nome, String tamanho) throws IOException {
        Path saida = tmp.resolve(nome);
        Process p = new ProcessBuilder("ffmpeg", "-hide_banner", "-nostdin", "-loglevel", "error", "-y", "-f", "lavfi",
                "-i", "testsrc=duration=2:size=" + tamanho + ":rate=5", "-pix_fmt", "yuv420p", "-c:v", "libx264",
                "-preset", "ultrafast", "-crf", "35", saida.toString()).inheritIO().start();
        try {
            assertThat(p.waitFor()).isZero();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return saida;
    }

    private static Throwable catchThrowable(Runnable r) {
        return org.assertj.core.api.Assertions.catchThrowable(r::run);
    }
}
