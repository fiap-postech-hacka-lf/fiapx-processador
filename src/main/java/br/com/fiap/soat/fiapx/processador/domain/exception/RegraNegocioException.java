package br.com.fiap.soat.fiapx.processador.domain.exception;

/** Vira 409 na API; o {@code codigo} é o do contrato e o frontend o traduz. */
public class RegraNegocioException extends RuntimeException {

    private final String codigo;

    public RegraNegocioException(String codigo, String message) {
        super(message);
        this.codigo = codigo;
    }

    public String getCodigo() {
        return codigo;
    }
}
