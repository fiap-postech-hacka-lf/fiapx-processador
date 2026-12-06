package br.com.fiap.soat.fiapx.processador.support;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Access tokens no formato do Cognito, assinados com um par RSA gerado em memória (nenhuma chave versionada). */
public final class JwtTestTokens {

    public static final String ISSUER = "https://cognito-idp.us-east-1.amazonaws.com/us-east-1_Teste";
    public static final String CLIENT_ID = "client-de-teste";

    private static final RSAKey PAR = gerarPar("teste");
    private static final RSAKey OUTRO_PAR = gerarPar("teste");

    private JwtTestTokens() {
    }

    /** Arquivo temporário com a chave pública em PEM. */
    public static Path arquivoDaChavePublica() {
        try {
            String base64 = Base64.getMimeEncoder(64, "\n".getBytes())
                    .encodeToString(PAR.toRSAPublicKey().getEncoded());
            Path arquivo = Files.createTempFile("jwt-teste", ".pem");
            arquivo.toFile().deleteOnExit();
            return Files.writeString(arquivo, "-----BEGIN PUBLIC KEY-----\n" + base64 + "\n-----END PUBLIC KEY-----\n");
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static String jwks() {
        return new JWKSet(PAR.toPublicJWK()).toString();
    }

    public static String valido(String sub) {
        return token().claim("sub", sub).gerar();
    }

    public static Builder token() {
        return new Builder();
    }

    /** Parte de um token válido; {@code claim(nome, null)} remove o claim. */
    public static final class Builder {

        private final Map<String, Object> claims = new LinkedHashMap<>();
        private boolean outraChave;

        private Builder() {
            claims.put("sub", UUID.randomUUID().toString());
            claims.put("iss", ISSUER);
            claims.put("token_use", "access");
            claims.put("client_id", CLIENT_ID);
            claims.put("exp", Date.from(Instant.now().plus(Duration.ofHours(1))));
        }

        public Builder claim(String nome, Object valor) {
            claims.put(nome, valor);
            return this;
        }

        public Builder expiraEm(Instant instante) {
            return claim("exp", Date.from(instante));
        }

        public Builder assinadoComOutraChave() {
            this.outraChave = true;
            return this;
        }

        public String gerar() {
            JWTClaimsSet.Builder conteudo = new JWTClaimsSet.Builder();
            claims.forEach((nome, valor) -> {
                if (valor != null) {
                    conteudo.claim(nome, valor);
                }
            });
            RSAKey chave = outraChave ? OUTRO_PAR : PAR;
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(chave.getKeyID()).build(),
                    conteudo.build());
            try {
                jwt.sign(new RSASSASigner(chave));
            } catch (JOSEException e) {
                throw new IllegalStateException(e);
            }
            return jwt.serialize();
        }
    }

    private static RSAKey gerarPar(String kid) {
        try {
            return new RSAKeyGenerator(2048).keyID(kid).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }
}
