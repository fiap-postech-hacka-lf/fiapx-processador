package br.com.fiap.soat.fiapx.processador.application.mensageria;

/**
 * Trata uma versão de um tipo de mensagem. Na variante SQL roda dentro da transação do
 * {@link ProcessadorMensagem}: escritas de negócio e de outbox feitas aqui são confirmadas junto com o
 * registro de idempotência.
 */
public interface MensagemHandler {

    /** Valor de {@code type} do envelope que este handler trata (ex.: {@code ProcessamentoConcluido}). */
    String tipo();

    /** Valor de {@code version} que este handler conhece. */
    default int versao() {
        return 1;
    }

    void processar(MensagemEnvelope envelope);
}
