package br.com.fiap.soat.fiapx.processador.application.processamento.port;

import java.nio.file.Path;

/**
 * O bucket de vídeos. Chave inexistente ao baixar é {@code FalhaPermanenteException(ARQUIVO_EXPIRADO)};
 * qualquer outra falha é {@code FalhaTransitoriaException}.
 */
public interface ArmazenamentoPort {

    /** Baixa o objeto para {@code destino}, que não pode existir. */
    void baixarOriginal(String chave, Path destino);

    /**
     * Envia os PNGs de {@code frames} (na ordem dos nomes) como um zip {@code STORED}, em streaming, para a chave.
     * Sobrescreve o que já existir (idempotência, ADR-H-08).
     *
     * @return o tamanho do objeto, conferido com um {@code HeadObject}
     */
    long enviarZip(String chave, Path frames);
}
