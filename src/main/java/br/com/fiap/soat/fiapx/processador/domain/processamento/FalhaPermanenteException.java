package br.com.fiap.soat.fiapx.processador.domain.processamento;

/** Falha que refazer não resolve. Tudo o que não é ela é tratado como transitório. */
public class FalhaPermanenteException extends RuntimeException {

    private final transient CodigoErro codigo;

    public FalhaPermanenteException(CodigoErro codigo, String message) {
        super(message);
        if (codigo == null || !codigo.permanente()) {
            throw new IllegalArgumentException("Falha permanente exige um código permanente: " + codigo);
        }
        this.codigo = codigo;
    }

    public CodigoErro codigo() {
        return codigo;
    }
}
