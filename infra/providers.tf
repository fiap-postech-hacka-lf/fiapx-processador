provider "aws" {
  region = var.aws_region

  default_tags {
    tags = {
      Project    = "fiapx"
      ManagedBy  = "terraform"
      Repository = "fiapx-processador"
    }
  }
}
