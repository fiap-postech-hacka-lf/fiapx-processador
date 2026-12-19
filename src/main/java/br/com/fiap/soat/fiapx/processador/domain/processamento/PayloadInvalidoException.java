package br.com.fiap.soat.fiapx.processador.domain.processamento;

/** Payload do {@code VideoProntoParaProcessar} fora do contrato: não há {@code videoId} confiável para o resultado. */
public class PayloadInvalidoException extends RuntimeException {

    public PayloadInvalidoException(String message) {
        super(message);
    }
}
