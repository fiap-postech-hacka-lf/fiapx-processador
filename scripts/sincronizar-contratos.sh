#!/usr/bin/env bash
# Copia os contratos do fiapx-arquitetura (schemas, exemplos e OpenAPI) para
# src/test/resources/contratos/ e grava em VERSAO o commit de origem.
#
# Uso: scripts/sincronizar-contratos.sh [caminho-do-fiapx-arquitetura]
#   padrao: $FIAPX_ARQUITETURA ou ../fiapx-arquitetura (ao lado deste repositorio)
# Recusa se docs/contratos tiver mudanca nao commitada na origem.
set -euo pipefail

RAIZ="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ORIGEM="${1:-${FIAPX_ARQUITETURA:-$RAIZ/../fiapx-arquitetura}}"
DESTINO="$RAIZ/src/test/resources/contratos"

falhar() { echo "ERRO: $*" >&2; exit 1; }

[[ -d "$ORIGEM/docs/contratos" ]] || falhar "contratos nao encontrados em $ORIGEM/docs/contratos"
ORIGEM="$(cd "$ORIGEM" && pwd)"
pendentes="$(git -C "$ORIGEM" status --porcelain -- docs/contratos)"
[[ -z "$pendentes" ]] || falhar "$ORIGEM tem mudanca nao commitada em docs/contratos:"$'\n'"$pendentes"
commit="$(git -C "$ORIGEM" log -1 --format=%H -- docs/contratos)"
[[ -n "$commit" ]] || falhar "docs/contratos sem commit em $ORIGEM"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
# So o que esta versionado na origem; o catalogo em Markdown fica la
git -C "$ORIGEM" archive "$commit" docs/contratos | tar -xf - -C "$TMP"
rm -rf "$DESTINO"
mkdir -p "$DESTINO"
cp -R "$TMP/docs/contratos/." "$DESTINO/"
find "$DESTINO" -type f -name '*.md' -delete
echo "$commit" > "$DESTINO/VERSAO"
echo "== contratos de $commit copiados para ${DESTINO#"$RAIZ"/}"
