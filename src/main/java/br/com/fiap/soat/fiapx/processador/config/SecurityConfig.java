package br.com.fiap.soat.fiapx.processador.config;

import br.com.fiap.soat.fiapx.processador.config.seguranca.ProblemaAuthenticationEntryPoint;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Públicas: só health e OpenAPI/Swagger. Todo o resto exige o access token do Cognito, validado pelo
 * Resource Server (o decoder vem de {@code config/seguranca}). Sem token válido, responde 401 em
 * {@code application/problem+json}.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    static final String[] ROTAS_PUBLICAS = {
            "/actuator/health/**",
            "/v3/api-docs/**",
            "/swagger-ui/**",
            "/swagger-ui.html",
            "/error"
    };

    /**
     * API stateless: a autenticação é só pelo bearer token no header Authorization, sem cookie de sessão,
     * então o navegador não envia credencial automaticamente e não há o que um ataque CSRF explorar.
     * Por isso o CSRF fica desligado (java:S4502 revisada).
     */
    @Bean
    @SuppressWarnings("java:S4502")
    public SecurityFilterChain securityFilterChain(HttpSecurity http, ProblemaAuthenticationEntryPoint naoAutenticado)
            throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(ROTAS_PUBLICAS).permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .authenticationEntryPoint(naoAutenticado)
                        .jwt(Customizer.withDefaults()))
                .exceptionHandling(ex -> ex.authenticationEntryPoint(naoAutenticado))
                .build();
    }
}
