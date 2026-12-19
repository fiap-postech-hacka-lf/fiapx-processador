package br.com.fiap.soat.fiapx.processador.domain.processamento;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CodigoErroTest {

    @Test
    void sao6Codigos() {
        assertThat(CodigoErro.values()).hasSize(6);
    }

    @ParameterizedTest
    @EnumSource(value = CodigoErro.class, names = "ERRO_INTERNO", mode = EnumSource.Mode.EXCLUDE)
    void osOutros5SaoPermanentes(CodigoErro codigo) {
        assertThat(codigo.permanente()).isTrue();
        assertThat(new FalhaPermanenteException(codigo, "x").codigo()).isEqualTo(codigo);
    }

    @Test
    void erroInternoNaoEPermanente() {
        assertThat(CodigoErro.ERRO_INTERNO.permanente()).isFalse();
    }

    @Test
    void falhaPermanenteRecusaErroInternoENulo() {
        assertThatThrownBy(() -> new FalhaPermanenteException(CodigoErro.ERRO_INTERNO, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FalhaPermanenteException(null, "x"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
