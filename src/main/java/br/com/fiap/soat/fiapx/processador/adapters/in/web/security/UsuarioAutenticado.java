package br.com.fiap.soat.fiapx.processador.adapters.in.web.security;

import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.Optional;

/**
 * Usuário da requisição. O access token do Cognito não traz e-mail: só o {@code sub}.
 *
 * @param sub identificador opaco do usuário no Cognito
 */
public record UsuarioAutenticado(String sub) {

    public static Optional<UsuarioAutenticado> atual() {
        if (SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken token) {
            return Optional.of(new UsuarioAutenticado(token.getToken().getSubject()));
        }
        return Optional.empty();
    }
}
