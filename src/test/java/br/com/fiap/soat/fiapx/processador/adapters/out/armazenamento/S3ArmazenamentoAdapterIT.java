package br.com.fiap.soat.fiapx.processador.adapters.out.armazenamento;

import br.com.fiap.soat.fiapx.processador.domain.processamento.CodigoErro;
import br.com.fiap.soat.fiapx.processador.domain.processamento.FalhaPermanenteException;
import br.com.fiap.soat.fiapx.processador.support.IntegracaoTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.core.sync.ResponseTransformer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class S3ArmazenamentoAdapterIT extends IntegracaoTest {

    @Autowired
    S3ArmazenamentoAdapter adapter;

    @TempDir
    Path tmp;

    private Path gerarPngs(int quantidade, int bytesCada) throws IOException {
        Path dir = Files.createDirectories(tmp.resolve("frames"));
        Random aleatorio = new Random(42);
        for (int i = 1; i <= quantidade; i++) {
            byte[] dados = new byte[bytesCada];
            aleatorio.nextBytes(dados); // o conteúdo não precisa ser um PNG válido: o zip só carrega bytes
            Files.write(dir.resolve("frame_%04d.png".formatted(i)), dados);
        }
        return dir;
    }

    private static String chaveNova() {
        return "zips/usuario-1/" + UUID.randomUUID() + "/frames.zip";
    }

    private static String unzip(String... args) throws Exception {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "unzip";
        System.arraycopy(args, 0, cmd, 1, args.length);
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String saida = new String(p.getInputStream().readAllBytes());
        assertThat(p.waitFor()).as(saida).isZero();
        return saida;
    }

    @Test
    void sessentaPngsViramUmZipStoredEmTresPartes() throws Exception {
        Path frames = gerarPngs(60, 350_000); // ≈ 21 MB: 3 partes de 8 MiB
        String chave = chaveNova();

        long tamanho = adapter.enviarZip(chave, frames);

        Path baixado = tmp.resolve("baixado.zip");
        S3.getObject(r -> r.bucket(BUCKET).key(chave), ResponseTransformer.toFile(baixado));
        assertThat(tamanho).isEqualTo(Files.size(baixado)).isGreaterThan(20_000_000L);
        String lista = unzip("-v", baixado.toString());
        assertThat(lista).contains("frame_0001.png", "frame_0060.png").doesNotContain("Defl");
        assertThat(lista.lines().filter(l -> l.contains(" Stored ") && l.contains("frame_")).count()).isEqualTo(60);
        assertThat(unzip("-t", baixado.toString())).contains("No errors detected");
        // o conteúdo extraído é idêntico ao original (CRC confere)
        Path extraido = Files.createDirectories(tmp.resolve("extraido"));
        unzip("-q", baixado.toString(), "-d", extraido.toString());
        assertThat(Files.readAllBytes(extraido.resolve("frame_0042.png"))).isEqualTo(Files.readAllBytes(frames.resolve("frame_0042.png")));
    }

    @Test
    void segundoEnvioNaMesmaChaveSobrescreve() throws Exception {
        String chave = chaveNova();
        Path primeiros = gerarPngs(2, 1000);
        long um = adapter.enviarZip(chave, primeiros);
        Files.delete(primeiros.resolve("frame_0002.png"));

        long dois = adapter.enviarZip(chave, primeiros);

        assertThat(dois).isLessThan(um);
        assertThat(S3.headObject(r -> r.bucket(BUCKET).key(chave)).contentLength()).isEqualTo(dois);
    }

    @Test
    void baixaOOriginalParaArquivo() throws IOException {
        String chave = "videos/usuario-1/" + UUID.randomUUID() + "/original.mp4";
        S3.putObject(r -> r.bucket(BUCKET).key(chave), RequestBody.fromBytes("conteudo".getBytes()));
        Path destino = tmp.resolve("original.mp4");

        adapter.baixarOriginal(chave, destino);

        assertThat(destino).hasContent("conteudo");
    }

    @Test
    void chaveInexistenteEhArquivoExpirado() {
        assertThatThrownBy(() -> adapter.baixarOriginal("videos/nao/existe/original.mp4", tmp.resolve("x.mp4")))
                .isInstanceOfSatisfying(FalhaPermanenteException.class, e -> assertThat(e.codigo()).isEqualTo(CodigoErro.ARQUIVO_EXPIRADO));
    }
}
