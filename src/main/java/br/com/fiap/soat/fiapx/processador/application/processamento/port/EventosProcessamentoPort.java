package br.com.fiap.soat.fiapx.processador.application.processamento.port;

import br.com.fiap.soat.fiapx.processador.domain.processamento.CodigoErro;
import br.com.fiap.soat.fiapx.processador.domain.processamento.JobProcessamento;
import br.com.fiap.soat.fiapx.processador.domain.processamento.ResultadoExtracao;

/** Os 3 eventos do Processador (eventos, 4.2 a 4.4). Qualquer falha de publicação sobe como exceção. */
public interface EventosProcessamentoPort {

    void iniciado(JobProcessamento job);

    void concluido(JobProcessamento job, ResultadoExtracao resultado, long tamanhoZipBytes);

    void falhou(JobProcessamento job, CodigoErro codigo);
}
