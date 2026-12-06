package br.com.fiap.soat.fiapx.processador.config.exception;

import br.com.fiap.soat.fiapx.processador.domain.exception.RecursoNaoEncontradoException;
import br.com.fiap.soat.fiapx.processador.domain.exception.RegraNegocioException;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.util.List;

/**
 * Erros no formato {@code application/problem+json} com o campo estável {@code codigo}. As exceções do
 * próprio Spring MVC (corpo ilegível, parâmetro, método, rota) são tratadas pela superclasse e ganham o
 * código aqui. O erro inesperado não devolve detalhe interno.
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    static final String TITULO_REQUISICAO_INVALIDA = "Requisição inválida";
    static final String DETALHE_CAMPOS = "Um ou mais campos são inválidos.";

    /** Item de {@code campos} nas respostas {@code REQUISICAO_INVALIDA}. */
    public record CampoInvalido(String campo, String mensagem) {
    }

    @ExceptionHandler(RecursoNaoEncontradoException.class)
    public ProblemDetail naoEncontrado(RecursoNaoEncontradoException ex) {
        log.atInfo().addKeyValue("event", "resource_not_found")
                .addKeyValue("codigo", ex.getCodigo()).log("Resource not found");
        return Problemas.criar(HttpStatus.NOT_FOUND, ex.getCodigo(), "Recurso não encontrado", ex.getMessage());
    }

    @ExceptionHandler(RegraNegocioException.class)
    public ProblemDetail regraDeNegocio(RegraNegocioException ex) {
        log.atInfo().addKeyValue("event", "business_rule_rejected")
                .addKeyValue("codigo", ex.getCodigo()).log("Business rule rejected request");
        return Problemas.criar(HttpStatus.CONFLICT, ex.getCodigo(), "Operação não permitida", ex.getMessage());
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ProblemDetail violacaoDeRestricao(ConstraintViolationException ex) {
        return camposInvalidos(ex.getConstraintViolations().stream()
                .map(v -> new CampoInvalido(v.getPropertyPath().toString(), v.getMessage()))
                .toList());
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail inesperado(Exception ex) {
        log.atError().setCause(ex).addKeyValue("event", "unexpected_error").log("Unexpected application error");
        return Problemas.criar(HttpStatus.INTERNAL_SERVER_ERROR, Problemas.ERRO_INESPERADO,
                "Erro inesperado", "Erro interno inesperado.");
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<CampoInvalido> campos = ex.getBindingResult().getFieldErrors().stream()
                .map(e -> new CampoInvalido(e.getField(), e.getDefaultMessage()))
                .toList();
        return handleExceptionInternal(ex, camposInvalidos(campos), headers, status, request);
    }

    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(HandlerMethodValidationException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<CampoInvalido> campos = ex.getParameterValidationResults().stream()
                .flatMap(resultado -> resultado.getResolvableErrors().stream()
                        .map(erro -> new CampoInvalido(resultado.getMethodParameter().getParameterName(),
                                erro.getDefaultMessage())))
                .toList();
        return handleExceptionInternal(ex, camposInvalidos(campos), headers, status, request);
    }

    /** Ponto por onde passam todas as exceções do Spring MVC: garante {@code codigo} e {@code correlationId}. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        ResponseEntity<Object> resposta = super.handleExceptionInternal(ex, body, headers, status, request);
        if (resposta != null && resposta.getBody() instanceof ProblemDetail problema
                && (problema.getProperties() == null || !problema.getProperties().containsKey(Problemas.CODIGO))) {
            log.atDebug().addKeyValue("event", "request_rejected")
                    .addKeyValue("exceptionType", ex.getClass().getSimpleName()).log("Request rejected");
            Problemas.completar(problema, codigoDe(status));
        }
        return resposta;
    }

    private static ProblemDetail camposInvalidos(List<CampoInvalido> campos) {
        log.atDebug().addKeyValue("event", "request_validation_failed")
                .addKeyValue("fieldErrorCount", campos.size()).log("Request validation failed");
        ProblemDetail problema = Problemas.criar(HttpStatus.BAD_REQUEST, Problemas.REQUISICAO_INVALIDA,
                TITULO_REQUISICAO_INVALIDA, DETALHE_CAMPOS);
        problema.setProperty("campos", campos);
        return problema;
    }

    private static String codigoDe(HttpStatusCode status) {
        if (status.value() == HttpStatus.NOT_FOUND.value()) {
            return Problemas.RECURSO_NAO_ENCONTRADO;
        }
        if (status.value() == HttpStatus.METHOD_NOT_ALLOWED.value()) {
            return Problemas.METODO_NAO_SUPORTADO;
        }
        return status.is4xxClientError() ? Problemas.REQUISICAO_INVALIDA : Problemas.ERRO_INESPERADO;
    }
}
