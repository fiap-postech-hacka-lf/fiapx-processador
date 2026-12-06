# fiapx-processador

Serviço **processador** do **FIAP X** (Hackathon SOAT Fase 5).

> 🚧 Gerado a partir de `fiapx-infra/templates/servico-base`. As seções com *TODO* são preenchidas na fase do serviço.

## Responsabilidade

*TODO*: o que este serviço faz e quais dados são dele.

## Arquitetura

- Spring Boot 3.5, Java 21 (virtual threads), arquitetura hexagonal: `domain/`, `application/`, `adapters/in|out/`, `config/`.
- Autenticação: access token do Cognito, validado pelo Spring Security Resource Server (assinatura RS256, `iss`, `exp`, `token_use = access` e `client_id`). Públicos só `/actuator/health/**` e o Swagger.
- Erros: `application/problem+json` com `codigo` e `correlationId`.
- Mensageria: AWS SDK v2 direto (SNS e SQS).
- Observabilidade: logs JSON com `correlationId`, `messageId` e `videoId`, métricas OTLP e agente OpenTelemetry injetado no EKS.

*TODO*: diagrama do serviço.

## API

*TODO*: rotas expostas. Swagger local: `/swagger-ui.html`.

## Mensagens

*TODO*: eventos publicados e consumidos (contratos no [`fiapx-arquitetura`](https://github.com/fiap-postech-hacka-lf/fiapx-arquitetura/tree/main/docs/contratos), copiados para `src/test/resources/contratos/` por `scripts/sincronizar-contratos.sh`).

Como o esqueleto funciona:

- **Publicação direta (sem outbox):** `publicador.publicar("<destino>", envelope)` (`SnsSqsPublicador`).
- **Consumidor:** só inicia com um bean `ProcessadorMensagem` e `app.messaging.consumidor.enabled=true`.
- **Configurar:** `app.messaging.destinos.<nome>`, `app.messaging.consumidor.filas|max-mensagens|visibilidade-segundos` e `app.messaging.dlqs` (ver `infra/README.md`).

## Como rodar localmente

```bash
docker compose -f ../fiapx-infra/local/docker-compose.yml up -d --wait
./mvnw spring-boot:run -Dspring-boot.run.profiles=local
curl localhost:8082/actuator/health
```

Token de desenvolvimento: `../fiapx-infra/local/jwt/gerar-token-dev.sh`.

## Testes e qualidade

```bash
./mvnw verify   # unitários + integração (Testcontainers), JaCoCo ≥ 80% de linhas
```

O CI (`ci / build`) roda os testes e a análise no SonarCloud (`fiap-postech-hacka-lf_fiapx-processador`) com espera do Quality Gate.

## Deploy

O CD (`servico-cd.yml@v1`) roda depois do CI verde na `main`. Sem os secrets da AWS ou com o EKS desligado, termina verde sem deploy.

## Decisões

ADRs no [`fiapx-arquitetura`](https://github.com/fiap-postech-hacka-lf/fiapx-arquitetura/tree/main/docs/adr).
