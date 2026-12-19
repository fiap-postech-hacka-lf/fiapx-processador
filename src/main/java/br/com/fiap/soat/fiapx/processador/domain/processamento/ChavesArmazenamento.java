package br.com.fiap.soat.fiapx.processador.domain.processamento;

import java.util.UUID;

/** Chaves do bucket (ADR-H-08): a mesma chave para o mesmo job, então refazer é idempotente. */
public final class ChavesArmazenamento {

    private ChavesArmazenamento() {
    }

    public static String zip(String usuarioId, UUID videoId) {
        return "zips/" + usuarioId + "/" + videoId + "/frames.zip";
    }
}
