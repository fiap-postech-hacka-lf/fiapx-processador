package br.com.fiap.soat.fiapx.processador.config.exception;

import br.com.fiap.soat.fiapx.processador.config.observability.Mdc;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

/** Monta o corpo de erro da API ({@code application/problem+json}) com {@code codigo} e {@code correlationId}. */
public final class Problemas {

    public static final String REQUISICAO_INVALIDA = "REQUISICAO_INVALIDA";
    public static final String NAO_AUTENTICADO = "NAO_AUTENTICADO";
    public static final String RECURSO_NAO_ENCONTRADO = "RECURSO_NAO_ENCONTRADO";
    public static final String METODO_NAO_SUPORTADO = "METODO_NAO_SUPORTADO";
    public static final String ERRO_INESPERADO = "ERRO_INESPERADO";

    static final String CODIGO = "codigo";
    static final String CORRELATION_ID = "correlationId";

    private Problemas() {
    }

    public static ProblemDetail criar(HttpStatusCode status, String codigo, String titulo, String detalhe) {
        ProblemDetail problema = ProblemDetail.forStatusAndDetail(status, detalhe);
        problema.setTitle(titulo);
        completar(problema, codigo);
        return problema;
    }

    static void completar(ProblemDetail problema, String codigo) {
        problema.setProperty(CODIGO, codigo);
        String correlationId = Mdc.correlationId();
        if (correlationId != null) {
            problema.setProperty(CORRELATION_ID, correlationId);
        }
    }
}
