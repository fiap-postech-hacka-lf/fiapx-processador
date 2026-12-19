package br.com.fiap.soat.fiapx.processador.domain.processamento;

import java.time.Duration;
import java.util.Optional;

/** O que o consumidor faz com a mensagem e se publica {@code ProcessamentoFalhou} (estados, 5.2). */
public record Desfecho(Acao acao, Duration visibilidade, CodigoErro falha) {

    public enum Acao { APAGAR, DEVOLVER }

    /** Sucesso: o consumidor publica o {@code ProcessamentoConcluido} e apaga. */
    public static Desfecho concluido() {
        return new Desfecho(Acao.APAGAR, Duration.ZERO, null);
    }

    public static Desfecho apagarComFalha(CodigoErro codigo) {
        return new Desfecho(Acao.APAGAR, Duration.ZERO, codigo);
    }

    public static Desfecho devolver(Duration visibilidade) {
        return new Desfecho(Acao.DEVOLVER, visibilidade, null);
    }

    public static Desfecho devolverComFalha(CodigoErro codigo, Duration visibilidade) {
        return new Desfecho(Acao.DEVOLVER, visibilidade, codigo);
    }

    /** Encerramento com o job inacabado: devolve já, sem publicar nada e sem gastar o recebimento à toa. */
    public static Desfecho interrompido() {
        return devolver(Duration.ZERO);
    }

    public Optional<CodigoErro> publicaFalha() {
        return Optional.ofNullable(falha);
    }
}
