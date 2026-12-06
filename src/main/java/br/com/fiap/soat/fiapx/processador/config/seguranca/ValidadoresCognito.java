package br.com.fiap.soat.fiapx.processador.config.seguranca;

import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;

import java.time.Duration;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Validações do access token do Cognito, que não tem {@code aud}: {@code iss}, {@code exp} (obrigatório,
 * com tolerância de relógio), {@code token_use = access}, {@code client_id} na lista permitida e um
 * {@code sub} no formato do contrato ({@code usuarioId}), que entra em chaves do S3.
 */
public final class ValidadoresCognito {

    static final Duration TOLERANCIA_RELOGIO = Duration.ofSeconds(30);
    static final String CLAIM_TOKEN_USE = "token_use";
    static final String CLAIM_CLIENT_ID = "client_id";
    private static final Pattern SUB = Pattern.compile("[A-Za-z0-9-]{1,64}");

    private ValidadoresCognito() {
    }

    public static OAuth2TokenValidator<Jwt> criar(String issuer, List<String> clientIds) {
        return new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(TOLERANCIA_RELOGIO),
                new JwtIssuerValidator(issuer),
                exigir("exp", jwt -> jwt.getExpiresAt() != null),
                exigir(CLAIM_TOKEN_USE, jwt -> "access".equals(jwt.getClaimAsString(CLAIM_TOKEN_USE))),
                exigir(CLAIM_CLIENT_ID, jwt -> {
                    String clientId = jwt.getClaimAsString(CLAIM_CLIENT_ID);
                    return clientId != null && clientIds.contains(clientId);
                }),
                exigir("sub", jwt -> jwt.getSubject() != null && SUB.matcher(jwt.getSubject()).matches()));
    }

    private static OAuth2TokenValidator<Jwt> exigir(String claim, Predicate<Jwt> regra) {
        OAuth2Error erro = new OAuth2Error("invalid_token", "Claim inválido: " + claim, null);
        return jwt -> regra.test(jwt) ? OAuth2TokenValidatorResult.success() : OAuth2TokenValidatorResult.failure(erro);
    }
}
