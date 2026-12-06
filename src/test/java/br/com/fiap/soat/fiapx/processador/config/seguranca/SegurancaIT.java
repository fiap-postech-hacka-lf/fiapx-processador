package br.com.fiap.soat.fiapx.processador.config.seguranca;

import br.com.fiap.soat.fiapx.processador.support.IntegracaoTest;
import br.com.fiap.soat.fiapx.processador.support.JwtTestTokens;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SegurancaIT extends IntegracaoTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void healthEhPublico() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Correlation-Id"));
    }

    @Test
    void documentoOpenApiEhPublico() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("fiapx-processador"));
    }

    @Test
    void rotaProtegidaSemTokenResponde401EmProblemJson() throws Exception {
        mockMvc.perform(get("/teste/usuario").header("X-Correlation-Id", "corr-401"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.codigo").value("NAO_AUTENTICADO"))
                .andExpect(jsonPath("$.correlationId").value("corr-401"))
                .andExpect(jsonPath("$.instance").value("/teste/usuario"));
    }

    @Test
    void idTokenResponde401() throws Exception {
        recusado(JwtTestTokens.token().claim("token_use", "id").gerar());
    }

    @Test
    void clientIdForaDaListaResponde401() throws Exception {
        recusado(JwtTestTokens.token().claim("client_id", "outro-client").gerar());
    }

    @Test
    void outroEmissorResponde401() throws Exception {
        recusado(JwtTestTokens.token().claim("iss", "https://outro-emissor").gerar());
    }

    @Test
    void tokenExpiradoResponde401() throws Exception {
        recusado(JwtTestTokens.token().expiraEm(Instant.now().minusSeconds(120)).gerar());
    }

    @Test
    void assinaturaDeOutraChaveResponde401() throws Exception {
        recusado(JwtTestTokens.token().assinadoComOutraChave().gerar());
    }

    @Test
    void textoQueNaoEJwtResponde401() throws Exception {
        recusado("nao-e-um-token");
    }

    @Test
    void tokenValidoChegaNaRotaComOSubDoUsuario() throws Exception {
        comToken(JwtTestTokens.valido("usuario-123"))
                .andExpect(status().isOk())
                .andExpect(content().string("usuario-123"));
    }

    private void recusado(String token) throws Exception {
        comToken(token)
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.codigo").value("NAO_AUTENTICADO"));
    }

    private ResultActions comToken(String token) throws Exception {
        return mockMvc.perform(get("/teste/usuario").header("Authorization", "Bearer " + token));
    }
}
