package br.com.fiap.soat.fiapx.processador.config.seguranca;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.security.interfaces.RSAPublicKey;

/**
 * Decoder do access token (só RS256). Na AWS as chaves vêm do JWKS em
 * {@code <issuer>/.well-known/jwks.json}, buscado no primeiro token (a subida não depende do Cognito).
 * No ambiente local, {@code app.seguranca.public-key-location} aponta para a chave de desenvolvimento.
 * Sem emissor configurado, a aplicação sobe e recusa todo token.
 */
@Slf4j
@Configuration
public class JwtDecoderConfig {

    static final String CAMINHO_JWKS = "/.well-known/jwks.json";

    @Bean
    public JwtDecoder jwtDecoder(SegurancaProperties propriedades) {
        if (propriedades.issuer().isEmpty()) {
            log.atWarn().addKeyValue("event", "seguranca_sem_emissor")
                    .log("app.seguranca.issuer vazio: todo token sera recusado");
            return token -> {
                throw new BadJwtException("Emissor de tokens não configurado");
            };
        }
        NimbusJwtDecoder decoder = propriedades.publicKeyLocation() != null
                ? NimbusJwtDecoder.withPublicKey(lerChave(propriedades.publicKeyLocation()))
                        .signatureAlgorithm(SignatureAlgorithm.RS256).build()
                : NimbusJwtDecoder.withJwkSetUri(propriedades.issuer() + CAMINHO_JWKS)
                        .jwsAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(ValidadoresCognito.criar(propriedades.issuer(), propriedades.clientIds()));
        return decoder;
    }

    private static RSAPublicKey lerChave(Resource local) {
        try (InputStream pem = local.getInputStream()) {
            return RsaKeyConverters.x509().convert(pem);
        } catch (IOException e) {
            throw new UncheckedIOException("Chave pública não encontrada em " + local.getDescription()
                    + " (no ambiente local, gere com local/jwt/gerar-chaves-dev.sh do fiapx-infra)", e);
        }
    }
}
