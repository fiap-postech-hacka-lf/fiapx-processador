# infra/ do serviço processador

Cria, no CD, o que é do Processador: o ECR `fiapx-processador`, a fila `fiapx-processamento` (visibilidade de 300 s, long polling de 20 s, 14 dias, SSE-SQS) com a DLQ `fiapx-processamento-dlq` (3 recebimentos), a queue policy (só o tópico `fiapx-video-eventos`) e a assinatura nesse tópico, com entrega raw e filtro `type = VideoProntoParaProcessar`.

**Não cria bucket nem banco.** O bucket é do Vídeos: o nome vem do SSM `/fiapx/videos/bucket-nome` (F4-j), então o Vídeos precisa estar no ar antes (etapa 3 do `subir-ambiente.sh`). Por isso também não há `buckets_para_esvaziar`: o destroy do Vídeos esvazia o bucket, e o Processador é destruído antes dele.

Validação sem AWS: `terraform -chdir=infra init -backend=false && terraform -chdir=infra test`.

## Contrato com o CD (`servico-cd.yml@v1`)

O `infra/outputs.tf` precisa expor:

| Output | Tipo | Uso no CD |
|---|---|---|
| `ecr_repository_url` | `string` | Repositório da imagem (`fiapx-processador`) |
| `app_config` | `map(string)` | Vira o ConfigMap `fiapx-processador-config` |
| `app_secrets` | `map(string)`, `sensitive = true` | Vira o Secret `fiapx-processador-secret` (aqui `{}`: o CD cria um Secret vazio, que o `envFrom` do deployment exige) |

- Backend S3 configurado pelo CD: bucket `fiapx-tfstate-<accountId>`, key `fiapx-processador/terraform.tfstate`. O `backend.tf` fica só com `backend "s3" {}`.
- Provider AWS `~> 6.0`, `required_version = ">= 1.10.0, < 2.0.0"`.
- Parâmetros SSM em `/fiapx/<origem>/<nome>`.

## Chaves no `app_config`

As chaves do `app_config` viram variáveis de ambiente do pod (`envFrom`). Não há `COGNITO_*`: o Processador não tem API nem fala com o Cognito.

| Chave | Valor | Propriedade |
|---|---|---|
| `AWS_REGION` | Região (`us-east-1`) | `app.aws.region` |
| `FIAPX_PROCESSADOR_BUCKET` | Bucket do Vídeos (SSM `/fiapx/videos/bucket-nome`) | `fiapx.processador.bucket` (obrigatória) |
| `FIAPX_PROCESSADOR_CONSUMIDOR_ENABLED` | `true` | `fiapx.processador.consumidor.enabled` |
| `FIAPX_PROCESSADOR_FILA` | URL da `fiapx-processamento` | `fiapx.processador.consumidor.fila`; **o KEDA lê a mesma variável** (`queueURLFromEnv`, F5-n) |
| `APP_MESSAGING_DLQS` | URL da `fiapx-processamento-dlq` | `app.messaging.dlqs` (gauge `fiapx.dlq.profundidade`) |
| `MESSAGING_DESTINO_PROCESSAMENTO_EVENTOS` | ARN do tópico `fiapx-processamento-eventos` | `app.messaging.destinos.processamento-eventos` |

Os destinos usam variável explícita porque a ligação relaxada do Spring não preserva o `-` das chaves de mapa vindas de variáveis de ambiente (`processamento-eventos` viraria `processamento.eventos`).
