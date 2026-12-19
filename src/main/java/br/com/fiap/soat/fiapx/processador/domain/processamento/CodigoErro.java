package br.com.fiap.soat.fiapx.processador.domain.processamento;

/** Os 6 códigos que o Processador detecta (eventos, 4.4). Só o {@code ERRO_INTERNO} não é permanente. */
public enum CodigoErro {
    VIDEO_INVALIDO,
    FORMATO_NAO_SUPORTADO,
    DURACAO_EXCEDIDA,
    SEM_FRAMES,
    ARQUIVO_EXPIRADO,
    ERRO_INTERNO;

    public boolean permanente() {
        return this != ERRO_INTERNO;
    }
}
