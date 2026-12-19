package br.com.fiap.soat.fiapx.processador.adapters.out.armazenamento;

import br.com.fiap.soat.fiapx.processador.application.processamento.port.ArmazenamentoPort;
import br.com.fiap.soat.fiapx.processador.domain.processamento.CodigoErro;
import br.com.fiap.soat.fiapx.processador.domain.processamento.FalhaPermanenteException;
import br.com.fiap.soat.fiapx.processador.domain.processamento.FalhaTransitoriaException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.stream.Stream;

/** Download do original e zip em streaming (F5-g): entradas {@code STORED} com o CRC32 de uma primeira leitura. */
@Component
public class S3ArmazenamentoAdapter implements ArmazenamentoPort {

    private final S3Client s3;
    private final String bucket;
    private final int tamanhoParte;

    public S3ArmazenamentoAdapter(S3Client s3,
                                  @Value("${fiapx.processador.bucket}") String bucket,
                                  @Value("${fiapx.processador.multipart.tamanho-parte:8MB}") DataSize tamanhoParte) {
        this.s3 = s3;
        this.bucket = bucket;
        this.tamanhoParte = (int) tamanhoParte.toBytes();
    }

    @Override
    public void baixarOriginal(String chave, Path destino) {
        try {
            s3.getObject(r -> r.bucket(bucket).key(chave), ResponseTransformer.toFile(destino));
        } catch (NoSuchKeyException e) {
            throw new FalhaPermanenteException(CodigoErro.ARQUIVO_EXPIRADO, "O vídeo original não existe mais no bucket");
        } catch (RuntimeException e) {
            throw new FalhaTransitoriaException("Falha ao baixar o vídeo original", e);
        }
    }

    @Override
    public long enviarZip(String chave, Path frames) {
        List<Path> pngs = listarPngs(frames);
        ZipMultipartOutputStream saida = new ZipMultipartOutputStream(s3, bucket, chave, tamanhoParte);
        try {
            ZipOutputStream zip = new ZipOutputStream(saida);
            zip.setLevel(0);
            for (Path png : pngs) {
                zip.putNextEntry(entradaStored(png));
                Files.copy(png, zip);
                zip.closeEntry();
            }
            zip.close(); // finish + close do stream, que completa o multipart
            long escritos = saida.bytesEscritos();
            long noBucket = s3.headObject(r -> r.bucket(bucket).key(chave)).contentLength();
            if (noBucket != escritos) {
                throw new FalhaTransitoriaException("O zip no bucket tem " + noBucket + " bytes; o esperado era " + escritos);
            }
            return noBucket;
        } catch (IOException e) {
            saida.abort();
            throw new FalhaTransitoriaException("Falha ao gerar o zip dos frames", e);
        } catch (RuntimeException e) {
            saida.abort();
            throw e instanceof FalhaTransitoriaException ? e : new FalhaTransitoriaException("Falha ao enviar o zip", e);
        }
    }

    /** {@code STORED} exige tamanho e CRC32 antes da entrada: a primeira leitura (já no cache de páginas) calcula. */
    private static ZipEntry entradaStored(Path png) throws IOException {
        CRC32 crc = new CRC32();
        byte[] bloco = new byte[64 * 1024];
        long tamanho = 0;
        try (var in = Files.newInputStream(png)) {
            int n;
            while ((n = in.read(bloco)) > 0) {
                crc.update(bloco, 0, n);
                tamanho += n;
            }
        }
        ZipEntry entrada = new ZipEntry(png.getFileName().toString());
        entrada.setMethod(ZipEntry.STORED);
        entrada.setSize(tamanho);
        entrada.setCompressedSize(tamanho);
        entrada.setCrc(crc.getValue());
        return entrada;
    }

    private static List<Path> listarPngs(Path frames) {
        try (Stream<Path> arquivos = Files.list(frames)) {
            return arquivos.filter(p -> p.getFileName().toString().endsWith(".png")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
