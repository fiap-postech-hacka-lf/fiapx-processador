package br.com.fiap.soat.fiapx.processador.adapters.out.armazenamento;

import br.com.fiap.soat.fiapx.processador.domain.processamento.FalhaTransitoriaException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code OutputStream} que vira um upload multipart (F5-g): guarda no máximo uma parte em memória, envia quando
 * ela enche e completa no {@link #close()}. Qualquer falha aborta o upload; depois de abortado, nada é completado.
 * Não é thread-safe.
 */
public class ZipMultipartOutputStream extends OutputStream {

    private final S3Client s3;
    private final String bucket;
    private final String chave;
    private final byte[] buffer;
    private final List<CompletedPart> partes = new ArrayList<>();
    private final String uploadId;
    private int usado;
    private long total;
    private boolean encerrado;

    public ZipMultipartOutputStream(S3Client s3, String bucket, String chave, int tamanhoParte) {
        this.s3 = s3;
        this.bucket = bucket;
        this.chave = chave;
        this.buffer = new byte[tamanhoParte];
        try {
            this.uploadId = s3.createMultipartUpload(CreateMultipartUploadRequest.builder()
                    .bucket(bucket).key(chave).contentType("application/zip").build()).uploadId();
        } catch (RuntimeException e) {
            throw new FalhaTransitoriaException("Não foi possível iniciar o upload do zip", e);
        }
    }

    @Override
    public void write(int b) throws IOException {
        write(new byte[] {(byte) b}, 0, 1);
    }

    @Override
    public void write(byte[] origem, int inicio, int tamanho) throws IOException {
        exigirAberto();
        int restante = tamanho;
        int posicao = inicio;
        while (restante > 0) {
            int n = Math.min(restante, buffer.length - usado);
            System.arraycopy(origem, posicao, buffer, usado, n);
            usado += n;
            posicao += n;
            restante -= n;
            total += n;
            if (usado == buffer.length) {
                enviarParte();
            }
        }
    }

    /** Bytes escritos no zip até agora. */
    public long bytesEscritos() {
        return total;
    }

    /** Envia o que sobrou como última parte e completa o upload. Depois de {@link #abort()} não faz nada. */
    @Override
    public void close() {
        if (encerrado) {
            return;
        }
        try {
            if (usado > 0 || partes.isEmpty()) {
                enviarParte();
            }
            s3.completeMultipartUpload(CompleteMultipartUploadRequest.builder().bucket(bucket).key(chave).uploadId(uploadId)
                    .multipartUpload(CompletedMultipartUpload.builder().parts(partes).build()).build());
            encerrado = true;
        } catch (IOException | RuntimeException e) {
            abort();
            throw new FalhaTransitoriaException("Não foi possível completar o upload do zip", e);
        }
    }

    /** Descarta o upload. Pode ser chamado mais de uma vez; nunca lança. */
    public void abort() {
        if (encerrado) {
            return;
        }
        encerrado = true;
        try {
            s3.abortMultipartUpload(AbortMultipartUploadRequest.builder().bucket(bucket).key(chave).uploadId(uploadId).build());
        } catch (RuntimeException ignorada) {
            // o lifecycle de 1 dia do bucket apaga o upload incompleto
        }
    }

    private void enviarParte() throws IOException {
        int numero = partes.size() + 1;
        try {
            String etag = s3.uploadPart(UploadPartRequest.builder().bucket(bucket).key(chave).uploadId(uploadId)
                            .partNumber(numero).contentLength((long) usado).build(),
                    RequestBody.fromInputStream(new ByteArrayInputStream(buffer, 0, usado), usado)).eTag();
            partes.add(CompletedPart.builder().partNumber(numero).eTag(etag).build());
            usado = 0;
        } catch (RuntimeException e) {
            abort();
            throw new IOException("Falha ao enviar a parte " + numero + " do zip", e);
        }
    }

    private void exigirAberto() throws IOException {
        if (encerrado) {
            throw new IOException("Upload do zip já encerrado");
        }
    }
}
