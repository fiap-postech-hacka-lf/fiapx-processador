# fiapx-processador

[![Quality Gate](https://sonarcloud.io/api/project_badges/measure?project=fiap-postech-hacka-lf_fiapx-processador&metric=alert_status)](https://sonarcloud.io/project/overview?id=fiap-postech-hacka-lf_fiapx-processador)
[![Cobertura](https://sonarcloud.io/api/project_badges/measure?project=fiap-postech-hacka-lf_fiapx-processador&metric=coverage)](https://sonarcloud.io/project/overview?id=fiap-postech-hacka-lf_fiapx-processador)

Serviço **Processador** do **FIAP X** (Hackathon SOAT Fase 5): transforma cada vídeo enviado em um zip com um frame PNG por segundo.

## Responsabilidade

O Processador é um **worker sem API e sem banco**. Ele consome a fila `fiapx-processamento`, baixa o vídeo original do bucket do Vídeos, valida o arquivo com o `ffprobe`, extrai 1 frame por segundo com o `ffmpeg` (PNG, até 1080 no lado menor), grava o zip em `zips/{usuarioId}/{videoId}/frames.zip` e publica o resultado. **O status do vídeo é do serviço Vídeos**, que consome os eventos do Processador (ver [`estados-do-video.md`](https://github.com/fiap-postech-hacka-lf/fiapx-arquitetura/blob/main/docs/discovery/estados-do-video.md)).

O Spring Boot sobe só para o actuator (probes de liveness e readiness, alcançáveis apenas dentro do cluster) e para o encerramento gracioso.

## Mensagens

Contratos no [`fiapx-arquitetura`](https://github.com/fiap-postech-hacka-lf/fiapx-arquitetura/tree/main/docs/contratos), copiados para `src/test/resources/contratos/` por `scripts/sincronizar-contratos.sh`.

| Sentido | Evento | Quando |
|---|---|---|
| Consome (fila `fiapx-processamento`, assinatura filtrada no tópico `fiapx-video-eventos`) | `VideoProntoParaProcessar` | O Vídeos confirmou o upload |
| Publica (tópico `fiapx-processamento-eventos`) | `ProcessamentoIniciado` | Em **todo** recebimento (falha ao publicar só gera log) |
| Publica | `ProcessamentoConcluido` | O zip foi gravado e conferido |
| Publica | `ProcessamentoFalhou` | Falha permanente, ou transitória no último recebimento (`ERRO_INTERNO`, `permanente: false`) |

A mensagem só é apagada **depois** de publicar o resultado. Refazer o job dá o mesmo resultado na mesma chave (idempotência, ADR-H-08).

## O job

```mermaid
flowchart TD
  A[Recebe 1 mensagem] --> B[Publica ProcessamentoIniciado]
  B --> C[Baixa o original para /trabalho]
  C --> D[ffprobe + regras do arquivo]
  D -->|recusado| F[Publica Falhou permanente]
  D -->|aceito| E[ffmpeg: 1 fps, PNG]
  E -->|saída ≠ 0 ou sem PNG| F
  E -->|ok| G[Zip STORED em multipart para o S3]
  G --> H[HeadObject confere o tamanho]
  H --> I[Publica ProcessamentoConcluido]
  F --> J[Apaga a mensagem]
  I --> J
  J --> K[Apaga o diretório do job]
```

Uma mensagem por vez por pod, com long polling de 20 s, visibilidade de 5 min e **heartbeat** (`ChangeMessageVisibility`) a cada 60 s. O `maxReceiveCount` é lido da `RedrivePolicy` da fila na partida; sem ele a aplicação não sobe.

| Situação | Publica | Mensagem |
|---|---|---|
| Sucesso | `ProcessamentoConcluido` | Apaga |
| Falha permanente | `ProcessamentoFalhou` (`permanente: true`) | Apaga |
| Transitório, recebimento < `maxReceiveCount` | Nada | Devolve com visibilidade de 30 s |
| Transitório no último recebimento | `ProcessamentoFalhou` (`ERRO_INTERNO`, `permanente: false`) | Devolve com visibilidade 0 (vai para a DLQ) |
| Falha ao publicar `Concluido` ou `Falhou` | — | Trata como transitório |
| Envelope inválido ou payload fora do contrato | Nada | Não apaga (DLQ no 3º recebimento) |
| `type` ou `version` desconhecido | Nada | Apaga, com log WARN |
| SIGTERM com o job rodando | Conforme o resultado, se terminar em até 9 min | Senão, devolve com visibilidade 0 |

### Códigos de erro

| Código | Permanente | Causa |
|---|---|---|
| `VIDEO_INVALIDO` | sim | O `ffprobe` falhou, não há faixa de vídeo ou o `ffmpeg` saiu com código ≠ 0 (inclui a playlist disfarçada e o arquivo corrompido) |
| `FORMATO_NAO_SUPORTADO` | sim | O contêiner não está entre mp4/mov, avi e mkv/webm |
| `DURACAO_EXCEDIDA` | sim | Mais de 5 min (+ 1 s de tolerância), ou mais de 300 frames |
| `SEM_FRAMES` | sim | O `ffmpeg` terminou com 0 e não gerou nenhum PNG |
| `ARQUIVO_EXPIRADO` | sim | O original não existe mais no bucket |
| `ERRO_INTERNO` | **não** | Qualquer outra falha, depois do último recebimento |

Um contêiner diferente do `formato` declarado (um `.mkv` renomeado para `.mp4`) **não** é erro: só log WARN e a métrica `fiapx.processamento.formato_divergente`.

## Segurança do processamento

- `ffprobe` e `ffmpeg` por `ProcessBuilder` com **ambiente limpo** (só `PATH`), `-nostdin` (no `ffmpeg`), `-protocol_whitelist file` (nenhuma conexão de rede) e saída redirecionada para arquivos.
- Timeouts de 30 s (`ffprobe`) e 10 min (`ffmpeg`); `destroyForcibly` nos descendentes. O stderr vai para o log, truncado em 4 KB, nunca para o evento.
- Um diretório por job em `/trabalho`, apagado no `finally`; a pasta é esvaziada na partida.
- Pod não root (10001), `readOnlyRootFilesystem`, `drop ALL` e seccomp `RuntimeDefault`. A imagem tem o shell do busybox: risco aceito no threat model (TM-07).

## Configuração

| Propriedade | Padrão | Variável no EKS |
|---|---|---|
| `fiapx.processador.bucket` | obrigatória | `FIAPX_PROCESSADOR_BUCKET` |
| `fiapx.processador.consumidor.enabled` | `false` (`true` no perfil `local` e no EKS) | `FIAPX_PROCESSADOR_CONSUMIDOR_ENABLED` |
| `fiapx.processador.consumidor.fila` | obrigatória com o consumidor ligado | `FIAPX_PROCESSADOR_FILA` (o KEDA lê a mesma variável) |
| `app.messaging.destinos.processamento-eventos` | — | `MESSAGING_DESTINO_PROCESSAMENTO_EVENTOS` |
| `app.messaging.dlqs` | — | `APP_MESSAGING_DLQS` |
| `fiapx.processador.consumidor.visibilidade` · `heartbeat` · `visibilidade-apos-erro` | `PT5M` · `PT1M` · `PT30S` | — |
| `fiapx.processador.encerramento.espera` | `PT9M` | — |
| `fiapx.processador.trabalho` | `/trabalho` | — |
| `fiapx.processador.ffmpeg` · `ffprobe` | procurados no `PATH` | — |
| `fiapx.processador.timeout-ffprobe` · `timeout-ffmpeg` | `PT30S` · `PT10M` | — |
| `fiapx.processador.duracao-maxima` · `tolerancia-duracao` | `PT5M` · `PT1S` | — |
| `fiapx.processador.lado-menor-maximo` | `1080` | — |
| `fiapx.processador.margem-disco` | `1GB` | — |
| `fiapx.processador.multipart.tamanho-parte` | `8MB` | — |

A JVM roda com `-XX:MaxRAMPercentage=40` (`JAVA_TOOL_OPTIONS` no deployment), deixando o resto da memória para o `ffmpeg`.

## Imagem

`eclipse-temurin:21-jre-alpine` + `apk add ffmpeg` (**ffmpeg 8.1.4**), usuário `fiapx` (10001), **565 MB** medidos na T5.01, `HEALTHCHECK` com `wget` no actuator. O ffmpeg 4.4 (local) e o 6.1 (CI) produzem as mesmas contagens de frames nas fixtures.

## Como rodar localmente

Precisa do `ffmpeg` e do `ffprobe` no `PATH`, do Docker e do [`fiapx-videos`](https://github.com/fiap-postech-hacka-lf/fiapx-videos) rodando.

```bash
docker compose -f ../fiapx-infra/local/docker-compose.yml up -d --wait   # LocalStack e Postgres
(cd ../fiapx-videos && ./mvnw spring-boot:run -Dspring-boot.run.profiles=local) &   # porta 8081
./mvnw spring-boot:run -Dspring-boot.run.profiles=local                  # porta 8082 (actuator)
curl localhost:8082/actuator/health
```

Fluxo completo com `curl`, pela API do Vídeos:

```bash
TOKEN=$(../fiapx-infra/local/jwt/gerar-token-dev.sh)
ARQ=src/test/resources/fixtures/valido-3s.mp4   # gerado por scripts/gerar-fixtures.sh
# 1. solicita o upload (a resposta traz a URL PUT, os cabeçalhos e o videoId)
curl -s -X POST localhost:8081/api/videos -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d "{\"nomeArquivo\":\"valido.mp4\",\"tamanhoBytes\":$(stat -c %s "$ARQ"),\"contentType\":\"video/mp4\"}"
# 2. PUT do arquivo na URL devolvida, com exatamente os cabeçalhos devolvidos
# 3. o status passa por PROCESSANDO e chega a CONCLUIDO em segundos
curl -s localhost:8081/api/videos/<videoId> -H "Authorization: Bearer $TOKEN"
# 4. a URL de download do zip: unzip -l mostra frame_0001.png em diante
curl -s localhost:8081/api/videos/<videoId>/download -H "Authorization: Bearer $TOKEN"
```

## Testes e qualidade

```bash
scripts/gerar-fixtures.sh   # as 6 fixtures (ffmpeg no PATH)
./mvnw verify               # unitários + integração (Testcontainers + ffmpeg real), JaCoCo ≥ 80% de linhas
```

As 6 fixtures: `valido-3s`, `corrompido`, `sem-frames`, `longo-6min`, `4k-2s` e `playlist-disfarcada`. O CI (`ci / build`, `servico-ci.yml@v1` com `pacotes-apt: ffmpeg`) roda os testes e a análise no SonarCloud (`fiap-postech-hacka-lf_fiapx-processador`) com espera do Quality Gate. Os testes de contrato validam os 3 eventos gerados e o exemplo consumido; o `ManifestosK8sTest` confere o `securityContext`, os recursos e o `ScaledObject`.

## Infra e deploy

- **`infra/`** (Terraform, aplicado pelo CD): ECR `fiapx-processador`, fila `fiapx-processamento` (visibilidade 300 s, 3 recebimentos, 14 dias) + DLQ, queue policy e assinatura filtrada em `VideoProntoParaProcessar`. Não cria bucket nem banco: usa o bucket do Vídeos. Detalhes e contrato com o CD em [`infra/README.md`](infra/README.md).
- **`k8s/`**: `deployment.yaml` **sem `replicas`** (quem decide é o KEDA), `terminationGracePeriodSeconds: 600`, `emptyDir` em `/trabalho` e `/tmp`, e `scaledobject.yaml` com o KEDA (mín. 1, máx. 4, `queueLength` 1, `scaleOnInFlight`, `queueURLFromEnv`, `podIdentity` da AWS).
- O CD (`servico-cd.yml@v1`) roda depois do CI verde na `main`. Sem os secrets da AWS ou com o EKS desligado, termina verde sem deploy.
- **Smoke no EKS:** `scripts/smoke-processador.sh` (modos completo, `--escala` e `--pior-caso`) usa só a API pública; os vídeos vêm de `scripts/gerar-videos-janela.sh`.

### Resultados medidos na janela da F5

| Medida | Resultado |
|---|---|
| 1 min em 720p (RNF05, meta < 60 s) | 7,6 s de `PROCESSANDO` a `CONCLUIDO` |
| 3 × 1 min em 1080p juntos (RNF01) | os 3 `CONCLUIDO` em ~15 s, em 2 pods |
| 5 min em 1080p (pior caso, meta < 300 s) | 80,4 s, 300 frames, zip de 299 MB |
| 8 × 1 min em 1080p de uma vez | KEDA de 1 para 4 réplicas em ~88 s, tudo `CONCLUIDO` em 93 s, volta a 1 em 274 s |
| Pico do pod | 334 Mi de memória (limite 1536 Mi) e 1774m de CPU; sem `OOMKilled` |
| SIGTERM com job de 5 min rodando | o pod saiu 78 s depois, quando o job terminou; sem devolver a mensagem |

## Decisões

ADRs no [`fiapx-arquitetura`](https://github.com/fiap-postech-hacka-lf/fiapx-arquitetura/tree/main/docs/adr): H-05 (KEDA), H-08 (idempotência e publicação), H-09 (estados e erros) e H-15 (Java e ffmpeg).
