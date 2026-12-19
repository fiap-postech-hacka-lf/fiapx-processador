# Testes do infra/ com o provider aws mockado: nao precisa de credencial AWS nem do EKS.

mock_provider "aws" {
  override_data {
    target = data.aws_ssm_parameter.video_eventos_arn
    values = { insecure_value = "arn:aws:sns:us-east-1:123456789012:fiapx-video-eventos" }
  }
  override_data {
    target = data.aws_ssm_parameter.processamento_eventos_arn
    values = { insecure_value = "arn:aws:sns:us-east-1:123456789012:fiapx-processamento-eventos" }
  }
  override_data {
    target = data.aws_ssm_parameter.bucket_nome
    values = { insecure_value = "fiapx-videos-123456789012" }
  }
  override_data {
    target = data.aws_caller_identity.atual
    values = { account_id = "123456789012" }
  }
  # O mock gera o json da politica aleatorio; os testes conferem o bloco statement.
  override_data {
    target = data.aws_iam_policy_document.sns_envia
    values = { json = "{\"Version\":\"2012-10-17\",\"Statement\":[]}" }
  }
  # O mock gera ARNs e URLs aleatorios; com um formato valido o jsonencode da politica passa.
  override_resource {
    target = aws_sqs_queue.jobs
    values = {
      arn = "arn:aws:sqs:us-east-1:123456789012:fiapx-processamento"
      url = "https://sqs.us-east-1.amazonaws.com/123456789012/fiapx-processamento"
    }
  }
  override_resource {
    target = aws_sqs_queue.dlq
    values = {
      arn = "arn:aws:sqs:us-east-1:123456789012:fiapx-processamento-dlq"
      url = "https://sqs.us-east-1.amazonaws.com/123456789012/fiapx-processamento-dlq"
    }
  }
}

run "fila_e_dlq" {
  command = apply

  assert {
    condition     = aws_sqs_queue.jobs.name == "fiapx-processamento" && aws_sqs_queue.dlq.name == "fiapx-processamento-dlq"
    error_message = "A fila se chama fiapx-processamento e a DLQ fiapx-processamento-dlq."
  }

  assert {
    condition     = aws_sqs_queue.jobs.visibility_timeout_seconds == 300 && aws_sqs_queue.jobs.receive_wait_time_seconds == 20
    error_message = "A fila de jobs tem visibilidade de 300 s e long polling de 20 s (F5-d)."
  }

  assert {
    condition     = jsondecode(aws_sqs_queue.jobs.redrive_policy).maxReceiveCount == 3
    error_message = "A fila vai para a DLQ no 3o recebimento."
  }

  assert {
    condition     = jsondecode(aws_sqs_queue.jobs.redrive_policy).deadLetterTargetArn == "arn:aws:sqs:us-east-1:123456789012:fiapx-processamento-dlq"
    error_message = "A RedrivePolicy aponta para a fiapx-processamento-dlq."
  }

  assert {
    condition     = alltrue([for q in [aws_sqs_queue.jobs, aws_sqs_queue.dlq] : q.message_retention_seconds == 1209600 && q.sqs_managed_sse_enabled == true])
    error_message = "Retencao de 14 dias e SSE-SQS nas duas filas."
  }
}

run "assinatura_filtrada_e_raw" {
  command = apply

  assert {
    condition     = aws_sns_topic_subscription.jobs.raw_message_delivery == true && aws_sns_topic_subscription.jobs.protocol == "sqs"
    error_message = "A assinatura entrega raw, em fila SQS."
  }

  assert {
    condition     = jsondecode(aws_sns_topic_subscription.jobs.filter_policy).type == ["VideoProntoParaProcessar"]
    error_message = "O filtro deixa passar so o VideoProntoParaProcessar."
  }

  assert {
    condition     = aws_sns_topic_subscription.jobs.topic_arn == "arn:aws:sns:us-east-1:123456789012:fiapx-video-eventos"
    error_message = "A assinatura e no topico fiapx-video-eventos."
  }
}

run "queue_policy_so_do_topico_do_videos" {
  command = apply

  assert {
    condition = (
      length(data.aws_iam_policy_document.sns_envia.statement) == 1 &&
      toset(one(data.aws_iam_policy_document.sns_envia.statement).actions) == toset(["sqs:SendMessage"]) &&
      toset(one(one(data.aws_iam_policy_document.sns_envia.statement).principals).identifiers) == toset(["sns.amazonaws.com"])
    )
    error_message = "A queue policy libera so sqs:SendMessage para o SNS."
  }

  assert {
    condition = (
      one(one(data.aws_iam_policy_document.sns_envia.statement).condition).test == "ArnEquals" &&
      one(one(data.aws_iam_policy_document.sns_envia.statement).condition).variable == "aws:SourceArn" &&
      toset(one(one(data.aws_iam_policy_document.sns_envia.statement).condition).values) == toset(["arn:aws:sns:us-east-1:123456789012:fiapx-video-eventos"])
    )
    error_message = "A queue policy libera so o ARN do topico fiapx-video-eventos."
  }

  assert {
    condition     = aws_sqs_queue_policy.jobs.queue_url == aws_sqs_queue.jobs.id
    error_message = "A queue policy e da fila de jobs."
  }
}

run "contrato_infra_cd" {
  command = apply

  assert {
    condition = toset(keys(output.app_config)) == toset([
      "AWS_REGION", "FIAPX_PROCESSADOR_BUCKET", "FIAPX_PROCESSADOR_CONSUMIDOR_ENABLED",
      "FIAPX_PROCESSADOR_FILA", "APP_MESSAGING_DLQS", "MESSAGING_DESTINO_PROCESSAMENTO_EVENTOS",
    ])
    error_message = "app_config deve ter as 6 chaves do README do infra/ (sem COGNITO_*)."
  }

  assert {
    condition     = output.app_config.FIAPX_PROCESSADOR_BUCKET == "fiapx-videos-123456789012"
    error_message = "O bucket vem do SSM /fiapx/videos/bucket-nome."
  }

  assert {
    condition     = output.app_config.FIAPX_PROCESSADOR_CONSUMIDOR_ENABLED == "true"
    error_message = "O consumidor fica ligado no EKS."
  }

  assert {
    condition     = output.app_config.FIAPX_PROCESSADOR_FILA == aws_sqs_queue.jobs.url && output.app_config.APP_MESSAGING_DLQS == aws_sqs_queue.dlq.url
    error_message = "A fila (lida tambem pelo KEDA) e a DLQ saem como URL."
  }

  assert {
    condition     = output.app_config.MESSAGING_DESTINO_PROCESSAMENTO_EVENTOS == "arn:aws:sns:us-east-1:123456789012:fiapx-processamento-eventos"
    error_message = "O destino de publicacao e o topico fiapx-processamento-eventos."
  }

  assert {
    condition     = length(output.app_secrets) == 0
    error_message = "O Processador nao tem segredo: app_secrets e vazio."
  }
}

run "ecr_do_servico" {
  command = apply

  assert {
    condition     = aws_ecr_repository.this.name == "fiapx-processador" && aws_ecr_repository.this.force_delete == true && aws_ecr_repository.this.image_tag_mutability == "MUTABLE"
    error_message = "ECR fiapx-processador, mutavel e com force_delete."
  }

  assert {
    condition     = aws_ecr_repository.this.image_scanning_configuration[0].scan_on_push == true
    error_message = "Scan on push ligado."
  }

  assert {
    condition     = jsondecode(aws_ecr_lifecycle_policy.this.policy).rules[0].selection.countNumber == 10
    error_message = "O lifecycle mantem as 10 imagens mais recentes."
  }
}

# O bucket e do Videos e o banco nao existe aqui: nenhum recurso desses tipos pode aparecer nos .tf.
run "sem_bucket_nem_banco" {
  command = plan

  assert {
    condition = alltrue([
      for f in fileset(path.module, "*.tf") :
      !can(regex("resource\\s+\"(aws_s3_bucket|aws_cloudformation_stack|aws_db_instance|aws_rds_cluster)", file("${path.module}/${f}")))
    ])
    error_message = "O Processador nao cria bucket nem banco: o bucket e do Videos."
  }

  assert {
    condition     = length(fileset(path.module, "*.tf")) >= 8
    error_message = "A varredura dos .tf deve achar os arquivos do infra/."
  }
}
