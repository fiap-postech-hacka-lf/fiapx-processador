# Contrato infra -> CD: o servico-cd.yml lê ecr_repository_url, app_config e app_secrets.
# Sem buckets_para_esvaziar: o bucket é do Vídeos e é esvaziado no destroy dele (F4-c). O Processador
# é destruído antes do Vídeos.

output "ecr_repository_url" {
  description = "Repositório da imagem do serviço."
  value       = aws_ecr_repository.this.repository_url
}

output "app_config" {
  description = "Vira o ConfigMap fiapx-processador-config."
  value = {
    AWS_REGION = var.aws_region

    FIAPX_PROCESSADOR_BUCKET                = data.aws_ssm_parameter.bucket_nome.insecure_value
    FIAPX_PROCESSADOR_CONSUMIDOR_ENABLED    = "true"
    FIAPX_PROCESSADOR_FILA                  = aws_sqs_queue.jobs.url # também lida pelo KEDA (queueURLFromEnv)
    APP_MESSAGING_DLQS                      = aws_sqs_queue.dlq.url
    MESSAGING_DESTINO_PROCESSAMENTO_EVENTOS = data.aws_ssm_parameter.processamento_eventos_arn.insecure_value
  }
}

# O Processador não tem segredo; o CD cria um Secret vazio, que o envFrom do deployment exige.
output "app_secrets" {
  description = "Vira o Secret fiapx-processador-secret (vazio)."
  sensitive   = true
  value       = {}
}
