package br.com.fiap.soat.fiapx.processador.domain.processamento;

/** Quantas vezes a mensagem foi entregue ({@code ApproximateReceiveCount}) e o limite da fila. */
public record Recebimento(int numero, int maxReceiveCount) {

    public Recebimento {
        if (numero < 1 || maxReceiveCount < 1) {
            throw new IllegalArgumentException("numero e maxReceiveCount devem ser >= 1");
        }
    }

    /** No último recebimento a próxima falha manda a mensagem para a DLQ. */
    public boolean ultimo() {
        return numero >= maxReceiveCount;
    }
}
