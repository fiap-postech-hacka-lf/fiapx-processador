# infra/ do serviço processador

O Terraform deste serviço começa na fase em que ele é implementado. Enquanto não houver `*.tf` aqui, o CI e o CD pulam o Terraform.

## Contrato com o CD (`servico-cd.yml@v1`)

O `infra/outputs.tf` precisa expor:

| Output | Tipo | Uso no CD |
|---|---|---|
| `ecr_repository_url` | `string` | Repositório da imagem (`fiapx-processador`) |
| `app_config` | `map(string)` | Vira o ConfigMap `fiapx-processador-config` |
| `app_secrets` | `map(string)`, `sensitive = true` | Vira o Secret `fiapx-processador-secret` |

- Backend S3 configurado pelo CD: bucket `fiapx-tfstate-<accountId>`, key `fiapx-processador/terraform.tfstate`. O `backend.tf` fica só com `backend "s3" {}`.
- Provider AWS `~> 6.0`, `required_version = ">= 1.10.0, < 2.0.0"`.
- Parâmetros SSM em `/fiapx/<origem>/<nome>`.

## Chaves no `app_config`

As chaves do `app_config` viram variáveis de ambiente do pod (`envFrom`).

| Chave | Valor | Propriedade |
|---|---|---|
| `COGNITO_ISSUER` | URL do user pool | `app.seguranca.issuer` (sem ela, todo token é recusado) |
| `COGNITO_CLIENT_IDS` | App clients aceitos, separados por vírgula | `app.seguranca.client-ids` |
| `APP_MESSAGING_CONSUMIDOR_FILAS` | URLs das filas consumidas, separadas por vírgula | `app.messaging.consumidor.filas` |
| `APP_MESSAGING_DLQS` | URLs das DLQs dessas filas | `app.messaging.dlqs` (gauge `fiapx.dlq.profundidade`) |
| `MESSAGING_DESTINO_<NOME>` | ARN do tópico ou URL da fila | declarada no `application.properties` do serviço como `app.messaging.destinos.<nome>=${MESSAGING_DESTINO_<NOME>:}` |

Os destinos usam variável explícita porque a ligação relaxada do Spring não preserva o `-` das chaves de mapa vindas de variáveis de ambiente (`video-eventos` viraria `video.eventos`).
