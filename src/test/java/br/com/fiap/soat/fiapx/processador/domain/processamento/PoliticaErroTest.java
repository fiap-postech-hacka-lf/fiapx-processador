package br.com.fiap.soat.fiapx.processador.domain.processamento;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PoliticaErroTest {

    private final PoliticaErro politica = new PoliticaErro(PoliticaErro.VISIBILIDADE_APOS_ERRO);

    @ParameterizedTest
    @CsvSource({"1,3", "2,3", "3,3", "1,1"})
    void permanenteApagaEPublicaEmQualquerRecebimento(int numero, int max) {
        Desfecho d = politica.decidir(new FalhaPermanenteException(CodigoErro.VIDEO_INVALIDO, "x"),
                new Recebimento(numero, max));

        assertThat(d.acao()).isEqualTo(Desfecho.Acao.APAGAR);
        assertThat(d.publicaFalha()).contains(CodigoErro.VIDEO_INVALIDO);
    }

    @ParameterizedTest
    @EnumSource(value = CodigoErro.class, names = "ERRO_INTERNO", mode = EnumSource.Mode.EXCLUDE)
    void permanentePublicaOPropriocodigo(CodigoErro codigo) {
        assertThat(politica.decidir(new FalhaPermanenteException(codigo, "x"), new Recebimento(1, 3)).publicaFalha())
                .contains(codigo);
    }

    @ParameterizedTest
    @CsvSource({"1,3", "2,3"})
    void transitorioAntesDoUltimoDevolveCom30sSemPublicar(int numero, int max) {
        Desfecho d = politica.decidir(new IllegalStateException("s3 fora"), new Recebimento(numero, max));

        assertThat(d.acao()).isEqualTo(Desfecho.Acao.DEVOLVER);
        assertThat(d.visibilidade()).isEqualTo(Duration.ofSeconds(30));
        assertThat(d.publicaFalha()).isEmpty();
    }

    @Test
    void transitorioNoUltimoPublicaErroInternoEDevolveCom0() {
        Desfecho d = politica.decidir(new RuntimeException("x"), new Recebimento(3, 3));

        assertThat(d.acao()).isEqualTo(Desfecho.Acao.DEVOLVER);
        assertThat(d.visibilidade()).isEqualTo(Duration.ZERO);
        assertThat(d.publicaFalha()).contains(CodigoErro.ERRO_INTERNO);
        assertThat(CodigoErro.ERRO_INTERNO.permanente()).isFalse();
    }

    @Test
    void comMaxReceiveCountUmOPrimeiroJaEOUltimo() {
        Desfecho d = politica.decidir(new RuntimeException("x"), new Recebimento(1, 1));

        assertThat(d.publicaFalha()).contains(CodigoErro.ERRO_INTERNO);
        assertThat(d.visibilidade()).isEqualTo(Duration.ZERO);
    }

    @Test
    void usaAVisibilidadeConfigurada() {
        Desfecho d = new PoliticaErro(Duration.ofSeconds(5)).decidir(new RuntimeException(), new Recebimento(1, 3));

        assertThat(d.visibilidade()).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void sucessoEInterrupcao() {
        assertThat(Desfecho.concluido().acao()).isEqualTo(Desfecho.Acao.APAGAR);
        assertThat(Desfecho.concluido().publicaFalha()).isEqualTo(Optional.empty());
        Desfecho interrompido = Desfecho.interrompido();
        assertThat(interrompido.acao()).isEqualTo(Desfecho.Acao.DEVOLVER);
        assertThat(interrompido.visibilidade()).isEqualTo(Duration.ZERO);
        assertThat(interrompido.publicaFalha()).isEmpty();
    }

    @Test
    void recebimentoValidaOsLimites() {
        assertThatThrownBy(() -> new Recebimento(0, 3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Recebimento(1, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new Recebimento(2, 3).ultimo()).isFalse();
        assertThat(new Recebimento(3, 3).ultimo()).isTrue();
        assertThat(new Recebimento(4, 3).ultimo()).isTrue();
    }
}
