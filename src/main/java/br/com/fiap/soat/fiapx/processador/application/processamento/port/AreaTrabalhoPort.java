package br.com.fiap.soat.fiapx.processador.application.processamento.port;

import br.com.fiap.soat.fiapx.processador.domain.processamento.JobProcessamento;

import java.nio.file.Path;

/** O disco de trabalho: um diretório por job (F5-k). */
public interface AreaTrabalhoPort {

    /** Cria o diretório do job ({@code <videoId>-<tentativa>-<uuid>}). */
    Path criar(JobProcessamento job);

    /** Apaga o diretório do job e tudo o que há nele; nunca lança exceção. */
    void limpar(Path diretorio);

    /** Esvazia a área inteira (partida: o {@code emptyDir} sobrevive a um restart do contêiner). */
    void esvaziar();

    long espacoLivreBytes();
}
