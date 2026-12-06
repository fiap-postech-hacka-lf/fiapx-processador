package br.com.fiap.soat.fiapx.processador.config.seguranca;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.io.Resource;

import java.util.List;

/**
 * @param issuer            emissor aceito no claim {@code iss} (o user pool do Cognito). Vazio: recusa todo token
 * @param clientIds         app clients aceitos no claim {@code client_id}. Vazio: recusa todo token
 * @param publicKeyLocation chave pública RSA (PEM) que substitui o JWKS do emissor; só no ambiente local e nos testes
 */
@ConfigurationProperties("app.seguranca")
public record SegurancaProperties(String issuer, List<String> clientIds, Resource publicKeyLocation) {

    public SegurancaProperties {
        issuer = issuer == null ? "" : issuer.strip();
        clientIds = clientIds == null ? List.of()
                : clientIds.stream().map(String::strip).filter(id -> !id.isEmpty()).toList();
    }
}
