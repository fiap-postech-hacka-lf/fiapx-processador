package br.com.fiap.soat.fiapx.processador.domain.processamento;

import java.time.Duration;

/** Erro permanente ou transitório (F5-e): a tabela de desfechos da seção 3.3 do plano. */
public class PoliticaErro {

    public static final Duration VISIBILIDADE_APOS_ERRO = Duration.ofSeconds(30);

    private final Duration visibilidadeAposErro;

    public PoliticaErro(Duration visibilidadeAposErro) {
        this.visibilidadeAposErro = visibilidadeAposErro;
    }

    public Desfecho decidir(Throwable erro, Recebimento recebimento) {
        if (erro instanceof FalhaPermanenteException permanente) {
            return Desfecho.apagarComFalha(permanente.codigo());
        }
        if (recebimento.ultimo()) {
            // Visibilidade 0: a mensagem vai logo para a DLQ (HS-09) e o usuário é avisado
            return Desfecho.devolverComFalha(CodigoErro.ERRO_INTERNO, Duration.ZERO);
        }
        return Desfecho.devolver(visibilidadeAposErro);
    }
}
