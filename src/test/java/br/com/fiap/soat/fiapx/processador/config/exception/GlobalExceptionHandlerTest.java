package br.com.fiap.soat.fiapx.processador.config.exception;

import br.com.fiap.soat.fiapx.processador.domain.exception.RecursoNaoEncontradoException;
import br.com.fiap.soat.fiapx.processador.domain.exception.RegraNegocioException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @AfterEach
    void limparMdc() {
        MDC.clear();
    }

    @Test
    void recursoNaoEncontradoVira404ComOCodigoDoDominio() {
        MDC.put("correlationId", "corr-404");

        ProblemDetail problema = handler.naoEncontrado(
                new RecursoNaoEncontradoException("VIDEO_NAO_ENCONTRADO", "Vídeo não encontrado"));

        assertThat(problema.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(problema.getDetail()).isEqualTo("Vídeo não encontrado");
        assertThat(problema.getProperties())
                .containsEntry("codigo", "VIDEO_NAO_ENCONTRADO")
                .containsEntry("correlationId", "corr-404");
    }

    @Test
    void regraDeNegocioVira409ComOCodigoDoDominio() {
        ProblemDetail problema = handler.regraDeNegocio(
                new RegraNegocioException("LIMITE_EM_ANDAMENTO", "Limite atingido"));

        assertThat(problema.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(problema.getProperties()).containsEntry("codigo", "LIMITE_EM_ANDAMENTO")
                .doesNotContainKey("correlationId");
    }

    @Test
    void violacaoDeRestricaoListaOsCampos() {
        ConstraintViolation<?> violacao = mock(ConstraintViolation.class);
        Path caminho = mock(Path.class);
        when(caminho.toString()).thenReturn("tamanhoBytes");
        when(violacao.getPropertyPath()).thenReturn(caminho);
        when(violacao.getMessage()).thenReturn("deve ser maior que 0");

        ProblemDetail problema = handler.violacaoDeRestricao(new ConstraintViolationException(Set.of(violacao)));

        assertThat(problema.getProperties())
                .containsEntry("codigo", "REQUISICAO_INVALIDA")
                .containsEntry("campos", List.of(
                        new GlobalExceptionHandler.CampoInvalido("tamanhoBytes", "deve ser maior que 0")));
    }

    @Test
    void erroInesperadoNaoVazaDetalheInterno() {
        ProblemDetail problema = handler.inesperado(new IllegalStateException("senha do banco: 123"));

        assertThat(problema.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR.value());
        assertThat(problema.getProperties()).containsEntry("codigo", "ERRO_INESPERADO");
        assertThat(problema.getDetail()).doesNotContain("senha");
    }
}
