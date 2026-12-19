# Jobs: um VideoProntoParaProcessar por vídeo. Visibilidade de 300 s (F5-d: o heartbeat renova de
# 60 em 60 s) e 3 recebimentos até a DLQ (o maxReceiveCount é lido da RedrivePolicy na partida).
resource "aws_sqs_queue" "dlq" {
  name                      = "fiapx-processamento-dlq"
  message_retention_seconds = 1209600
  sqs_managed_sse_enabled   = true
}

resource "aws_sqs_queue" "jobs" {
  name                       = "fiapx-processamento"
  visibility_timeout_seconds = 300
  message_retention_seconds  = 1209600
  receive_wait_time_seconds  = 20
  sqs_managed_sse_enabled    = true

  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.dlq.arn
    maxReceiveCount     = 3
  })
}

data "aws_iam_policy_document" "sns_envia" {
  statement {
    sid       = "PermiteOTopicoDoVideos"
    actions   = ["sqs:SendMessage"]
    resources = [aws_sqs_queue.jobs.arn]
    principals {
      type        = "Service"
      identifiers = ["sns.amazonaws.com"]
    }
    condition {
      test     = "ArnEquals"
      variable = "aws:SourceArn"
      values   = [data.aws_ssm_parameter.video_eventos_arn.insecure_value]
    }
  }
}

resource "aws_sqs_queue_policy" "jobs" {
  queue_url = aws_sqs_queue.jobs.id
  policy    = data.aws_iam_policy_document.sns_envia.json
}

# Entrega raw (o JobsConsumidor lê o envelope direto) e só o evento que vira job: os outros tipos do
# fiapx-video-eventos nunca chegam à fila.
resource "aws_sns_topic_subscription" "jobs" {
  topic_arn            = data.aws_ssm_parameter.video_eventos_arn.insecure_value
  protocol             = "sqs"
  endpoint             = aws_sqs_queue.jobs.arn
  raw_message_delivery = true
  filter_policy = jsonencode({
    type = ["VideoProntoParaProcessar"]
  })
  depends_on = [aws_sqs_queue_policy.jobs]
}
