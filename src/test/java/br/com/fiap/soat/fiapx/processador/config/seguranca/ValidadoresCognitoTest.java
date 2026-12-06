package br.com.fiap.soat.fiapx.processador.config.seguranca;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

class ValidadoresCognitoTest {

    private static final String ISSUER = "https://emissor";

    private final OAuth2TokenValidator<Jwt> validador = ValidadoresCognito.criar(ISSUER, List.of("web", "testes"));

    @Test
    void aceitaAccessTokenDeUmClientDaLista() {
        assertThat(valida(jwt -> jwt.claim("client_id", "testes"))).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
            "token_use, id",
            "client_id, outro",
            "iss, https://outro-emissor",
            "sub, ../outro-usuario"
    })
    void recusaClaimComValorNaoPermitido(String claim, String valor) {
        assertThat(valida(jwt -> jwt.claim(claim, valor))).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"token_use", "client_id", "iss", "sub", "exp"})
    void recusaTokenSemOClaim(String claim) {
        assertThat(valida(jwt -> jwt.claims(claims -> claims.remove(claim)))).isFalse();
    }

    @Test
    void expiracaoTemToleranciaDeTrintaSegundos() {
        assertThat(valida(jwt -> jwt.expiresAt(Instant.now().minusSeconds(10)))).isTrue();
        assertThat(valida(jwt -> jwt.expiresAt(Instant.now().minusSeconds(90)))).isFalse();
    }

    private boolean valida(Consumer<Jwt.Builder> ajuste) {
        Jwt.Builder jwt = Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .claim("iss", ISSUER)
                .claim("sub", "a4c8e4d8-1071-4f2a-9b1c-2d3e4f5a6b7c")
                .claim("token_use", "access")
                .claim("client_id", "web")
                .issuedAt(Instant.now().minusSeconds(600))
                .expiresAt(Instant.now().plusSeconds(600));
        ajuste.accept(jwt);
        return !validador.validate(jwt.build()).hasErrors();
    }
}
