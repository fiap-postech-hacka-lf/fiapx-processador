package br.com.fiap.soat.fiapx.processador.config.seguranca;

import br.com.fiap.soat.fiapx.processador.support.JwtTestTokens;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtDecoderConfigTest {

    private final JwtDecoderConfig config = new JwtDecoderConfig();

    @Test
    void semEmissorRecusaTodoToken() {
        JwtDecoder decoder = config.jwtDecoder(new SegurancaProperties(null, List.of(JwtTestTokens.CLIENT_ID), null));

        assertThatThrownBy(() -> decoder.decode(JwtTestTokens.valido("abc")))
                .isInstanceOf(BadJwtException.class);
    }

    @Test
    void semClientIdsRecusaTodoToken() {
        JwtDecoder decoder = config.jwtDecoder(new SegurancaProperties(JwtTestTokens.ISSUER, null,
                new FileSystemResource(JwtTestTokens.arquivoDaChavePublica())));

        assertThatThrownBy(() -> decoder.decode(JwtTestTokens.valido("abc")))
                .isInstanceOf(JwtException.class)
                .hasMessageContaining("client_id");
    }

    /** Caminho da AWS: sem chave configurada, as chaves vêm do JWKS do emissor. */
    @Test
    void semChaveLocalBuscaOJwksDoEmissor() throws IOException {
        HttpServer cognito = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        cognito.createContext("/pool" + JwtDecoderConfig.CAMINHO_JWKS, troca -> {
            byte[] corpo = JwtTestTokens.jwks().getBytes(StandardCharsets.UTF_8);
            troca.getResponseHeaders().add("Content-Type", "application/json");
            troca.sendResponseHeaders(200, corpo.length);
            try (OutputStream saida = troca.getResponseBody()) {
                saida.write(corpo);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        cognito.start();
        try {
            String issuer = "http://127.0.0.1:" + cognito.getAddress().getPort() + "/pool";
            JwtDecoder decoder = config.jwtDecoder(
                    new SegurancaProperties(issuer, List.of(JwtTestTokens.CLIENT_ID), null));

            String token = JwtTestTokens.token().claim("iss", issuer).claim("sub", "abc-123").gerar();

            assertThat(decoder.decode(token).getSubject()).isEqualTo("abc-123");
            String forjado = JwtTestTokens.token().claim("iss", issuer).assinadoComOutraChave().gerar();
            assertThatThrownBy(() -> decoder.decode(forjado)).isInstanceOf(BadJwtException.class);
        } finally {
            cognito.stop(0);
        }
    }

    @Test
    void chaveLocalInexistenteImpedeASubida() {
        SegurancaProperties propriedades = new SegurancaProperties(JwtTestTokens.ISSUER, List.of(),
                new FileSystemResource(Path.of("target", "nao-existe.pem")));

        assertThatThrownBy(() -> config.jwtDecoder(propriedades))
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining("gerar-chaves-dev.sh");
    }
}
