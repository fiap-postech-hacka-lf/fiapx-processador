package br.com.fiap.soat.fiapx.processador.domain.processamento;

/** Falha que uma nova tentativa pode resolver (timeout, disco cheio, processo morto por sinal, erro de I/O). */
public class FalhaTransitoriaException extends RuntimeException {

    public FalhaTransitoriaException(String message) {
        super(message);
    }

    public FalhaTransitoriaException(String message, Throwable causa) {
        super(message, causa);
    }
}
