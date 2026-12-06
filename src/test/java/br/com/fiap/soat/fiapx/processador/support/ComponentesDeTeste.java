package br.com.fiap.soat.fiapx.processador.support;

import br.com.fiap.soat.fiapx.processador.adapters.in.web.security.UsuarioAutenticado;
import br.com.fiap.soat.fiapx.processador.domain.exception.RegraNegocioException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Beans de teste do contexto compartilhado pelos ITs (ver {@link IntegracaoTest}). */
@TestConfiguration(proxyBeanMethods = false)
public class ComponentesDeTeste {

    @Bean
    HandlerDeTeste handlerDeTeste() {
        return new HandlerDeTeste();
    }

    /** Rotas usadas pelos ITs de segurança e de erros (registradas por ser classe membro desta configuração). */
    @RestController
    static class RotaDeTeste {

        record Pedido(@NotBlank String nome) {
        }

        @GetMapping("/teste/usuario")
        String usuario() {
            return UsuarioAutenticado.atual().orElseThrow().sub();
        }

        @PostMapping("/teste/pedidos")
        void pedido(@Valid @RequestBody Pedido pedido) {
            throw new RegraNegocioException("ESTADO_INVALIDO", "Pedido " + pedido.nome() + " não permitido");
        }

        @GetMapping("/teste/paginas")
        int pagina(@RequestParam @Min(1) int numero) {
            return numero;
        }
    }
}
