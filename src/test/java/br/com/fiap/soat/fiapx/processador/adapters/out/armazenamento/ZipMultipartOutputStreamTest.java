package br.com.fiap.soat.fiapx.processador.adapters.out.armazenamento;

import br.com.fiap.soat.fiapx.processador.domain.processamento.FalhaTransitoriaException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.model.UploadPartResponse;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ZipMultipartOutputStreamTest {

    private static final int PARTE = 8 * 1024 * 1024;

    private S3Client s3;

    @BeforeEach
    void preparar() {
        s3 = mock(S3Client.class);
        when(s3.createMultipartUpload(any(CreateMultipartUploadRequest.class)))
                .thenReturn(CreateMultipartUploadResponse.builder().uploadId("up-1").build());
        when(s3.uploadPart(any(UploadPartRequest.class), any(RequestBody.class)))
                .thenAnswer(i -> UploadPartResponse.builder().eTag("etag-" + i.<UploadPartRequest>getArgument(0).partNumber()).build());
    }

    private ZipMultipartOutputStream stream() {
        return new ZipMultipartOutputStream(s3, "bucket", "zips/u/v/frames.zip", PARTE);
    }

    private List<UploadPartRequest> partesEnviadas() {
        ArgumentCaptor<UploadPartRequest> captor = ArgumentCaptor.forClass(UploadPartRequest.class);
        verify(s3, org.mockito.Mockito.atLeast(0)).uploadPart(captor.capture(), any(RequestBody.class));
        return captor.getAllValues();
    }

    @Test
    void vinteMiBViraTresPartesEACompletaNoClose() throws IOException {
        ZipMultipartOutputStream out = stream();

        out.write(new byte[20 * 1024 * 1024]);
        out.close();

        assertThat(partesEnviadas()).extracting(UploadPartRequest::partNumber).containsExactly(1, 2, 3);
        assertThat(partesEnviadas()).extracting(UploadPartRequest::contentLength)
                .containsExactly((long) PARTE, (long) PARTE, 4L * 1024 * 1024); // a última é menor
        ArgumentCaptor<CompleteMultipartUploadRequest> complete = ArgumentCaptor.forClass(CompleteMultipartUploadRequest.class);
        verify(s3).completeMultipartUpload(complete.capture());
        assertThat(complete.getValue().uploadId()).isEqualTo("up-1");
        assertThat(complete.getValue().multipartUpload().parts()).extracting(p -> p.eTag())
                .containsExactly("etag-1", "etag-2", "etag-3");
        assertThat(out.bytesEscritos()).isEqualTo(20L * 1024 * 1024);
        verify(s3, never()).abortMultipartUpload(any(AbortMultipartUploadRequest.class));
    }

    @Test
    void tamanhoExatoDeUmaParteNaoGeraParteVazia() throws IOException {
        ZipMultipartOutputStream out = stream();

        out.write(new byte[PARTE]);
        out.close();

        assertThat(partesEnviadas()).hasSize(1);
        verify(s3).completeMultipartUpload(any(CompleteMultipartUploadRequest.class));
    }

    @Test
    void escritaByteAByteEPequenaMontaAParte() throws IOException {
        ZipMultipartOutputStream out = stream();

        out.write(1);
        out.write(new byte[] {1, 2, 3}, 1, 2);
        out.close();

        assertThat(partesEnviadas()).extracting(UploadPartRequest::contentLength).containsExactly(3L);
        assertThat(out.bytesEscritos()).isEqualTo(3);
    }

    @Test
    void falhaNoUploadPartAbortaENuncaCompleta() {
        when(s3.uploadPart(any(UploadPartRequest.class), any(RequestBody.class))).thenThrow(S3Exception.builder().message("boom").build());
        ZipMultipartOutputStream out = stream();

        assertThatThrownBy(() -> out.write(new byte[PARTE])).isInstanceOf(IOException.class);
        out.close(); // depois de abortado, fechar não completa nada

        verify(s3, times(1)).abortMultipartUpload(any(AbortMultipartUploadRequest.class));
        verify(s3, never()).completeMultipartUpload(any(CompleteMultipartUploadRequest.class));
        assertThatThrownBy(() -> out.write(1)).isInstanceOf(IOException.class);
    }

    @Test
    void falhaAoCompletarAbortaELancaTransitoria() {
        when(s3.completeMultipartUpload(any(CompleteMultipartUploadRequest.class))).thenThrow(S3Exception.builder().message("boom").build());
        ZipMultipartOutputStream out = stream();

        assertThatThrownBy(() -> {
            out.write(1);
            out.close();
        }).isInstanceOf(FalhaTransitoriaException.class);

        verify(s3).abortMultipartUpload(any(AbortMultipartUploadRequest.class));
    }

    @Test
    void abortEIdempotenteENuncaLanca() {
        when(s3.abortMultipartUpload(any(AbortMultipartUploadRequest.class))).thenThrow(S3Exception.builder().message("boom").build());
        ZipMultipartOutputStream out = stream();

        out.abort();
        out.abort();

        verify(s3, times(1)).abortMultipartUpload(any(AbortMultipartUploadRequest.class));
    }

    @Test
    void falhaAoIniciarOUploadEhTransitoria() {
        when(s3.createMultipartUpload(any(CreateMultipartUploadRequest.class))).thenThrow(S3Exception.builder().message("boom").build());

        assertThatThrownBy(this::stream).isInstanceOf(FalhaTransitoriaException.class);
    }
}
