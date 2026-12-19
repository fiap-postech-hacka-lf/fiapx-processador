# Um repositório por serviço, criado no infra/ do próprio serviço.
resource "aws_ecr_repository" "this" {
  name                 = "fiapx-processador"
  image_tag_mutability = "MUTABLE" # o workflow_dispatch do CD reconstrói o mesmo SHA
  force_delete         = true      # destroy a cada janela, com imagens no repositório

  image_scanning_configuration {
    scan_on_push = true
  }
}

resource "aws_ecr_lifecycle_policy" "this" {
  repository = aws_ecr_repository.this.name

  policy = jsonencode({
    rules = [{
      rulePriority = 1
      description  = "Mantém as 10 imagens mais recentes"
      selection = {
        tagStatus   = "any"
        countType   = "imageCountMoreThan"
        countNumber = 10
      }
      action = {
        type = "expire"
      }
    }]
  })
}
