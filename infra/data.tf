# Tópicos da stack mensageria (só os tópicos: as filas e as assinaturas são dos consumidores).
data "aws_ssm_parameter" "video_eventos_arn" {
  name = "/fiapx/mensageria/video-eventos-arn"
}

data "aws_ssm_parameter" "processamento_eventos_arn" {
  name = "/fiapx/mensageria/processamento-eventos-arn"
}

# Publicado pelo infra/ do Vídeos (F4-j): o Processador lê e escreve no bucket dele, sem criar outro.
# Sem ele o servico-cd nem chega aqui: o Vídeos sobe antes (etapa 3 do subir-ambiente.sh).
data "aws_ssm_parameter" "bucket_nome" {
  name = "/fiapx/videos/bucket-nome"
}

data "aws_caller_identity" "atual" {}
