package br.com.fiap.soat.fiapx.processador.config.exception;

import br.com.fiap.soat.fiapx.processador.support.IntegracaoTest;
import br.com.fiap.soat.fiapx.processador.support.JwtTestTokens;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Formato dos erros ponta a ponta, inclusive os que o próprio Spring MVC gera. */
class ErrosHttpIT extends IntegracaoTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void corpoInvalidoListaOsCampos() throws Exception {
        problema(json("{\"nome\":\"\"}"), 400, "REQUISICAO_INVALIDA")
                .andExpect(jsonPath("$.campos[0].campo").value("nome"))
                .andExpect(jsonPath("$.campos[0].mensagem").isNotEmpty())
                .andExpect(jsonPath("$.instance").value("/teste/pedidos"));
    }

    @Test
    void jsonIlegivelERequisicaoInvalida() throws Exception {
        problema(json("{"), 400, "REQUISICAO_INVALIDA");
    }

    @Test
    void parametroForaDaRestricaoListaOCampo() throws Exception {
        problema(get("/teste/paginas").param("numero", "0"), 400, "REQUISICAO_INVALIDA")
                .andExpect(jsonPath("$.campos[0].campo").value("numero"));
    }

    @Test
    void parametroDeOutroTipoERequisicaoInvalida() throws Exception {
        problema(get("/teste/paginas").param("numero", "abc"), 400, "REQUISICAO_INVALIDA");
    }

    @Test
    void regraDeNegocioResponde409() throws Exception {
        problema(json("{\"nome\":\"x\"}"), 409, "ESTADO_INVALIDO");
    }

    @Test
    void rotaInexistenteResponde404() throws Exception {
        problema(get("/nao-existe"), 404, "RECURSO_NAO_ENCONTRADO");
    }

    @Test
    void metodoNaoSuportadoResponde405() throws Exception {
        problema(delete("/teste/pedidos"), 405, "METODO_NAO_SUPORTADO");
    }

    private static MockHttpServletRequestBuilder json(String corpo) {
        return post("/teste/pedidos").contentType(MediaType.APPLICATION_JSON).content(corpo);
    }

    private ResultActions problema(MockHttpServletRequestBuilder requisicao, int status, String codigo)
            throws Exception {
        return mockMvc.perform(requisicao
                        .header("Authorization", "Bearer " + JwtTestTokens.valido("usuario-123"))
                        .header("X-Correlation-Id", "corr-erro"))
                .andExpect(status().is(status))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.codigo").value(codigo))
                .andExpect(jsonPath("$.correlationId").value("corr-erro"));
    }
}
