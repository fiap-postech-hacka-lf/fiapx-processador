package br.com.fiap.soat.fiapx.processador.domain.exception;

/** Vira 404 na API; o {@code codigo} é o do contrato e o frontend o traduz. */
public class RecursoNaoEncontradoException extends RuntimeException {

    private final String codigo;

    public RecursoNaoEncontradoException(String codigo, String message) {
        super(message);
        this.codigo = codigo;
    }

    public String getCodigo() {
        return codigo;
    }
}
