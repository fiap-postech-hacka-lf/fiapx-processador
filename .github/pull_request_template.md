## Alteração

Descreva a mudança e o efeito dela nas rotas, nas mensagens, nos dados ou na infraestrutura do serviço.

## Validação

- [ ] `./mvnw verify` (testes e cobertura ≥ 80%)
- [ ] `terraform -chdir=infra fmt -check -recursive && terraform -chdir=infra validate` (se mexeu no `infra/`)
- [ ] Testes novos ou atualizados quando a regra mudou

## Segurança e contratos

- [ ] Não inclui segredo, chave, token real ou dado pessoal (e-mail não vai para log nem evento)
- [ ] Rota nova exige o access token (ou é pública, com justificativa)
- [ ] Mensagens compatíveis com os contratos; mudança de contrato entra antes por PR no `fiapx-arquitetura`
- [ ] `scripts/sincronizar-contratos.sh` rodado, se o contrato mudou
