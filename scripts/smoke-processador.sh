#!/usr/bin/env bash
# Smoke do Processador REAL no EKS, pelo fluxo completo (itens 7 a 16 do DoD da F5): POST /api/videos
# -> PUT com os cabeçalhos assinados -> o Vídeos publica VideoProntoParaProcessar -> o Processador
# extrai os frames -> o Vídeos recebe o resultado. Nada é simulado: o script só usa a API pública.
#
# Uso: scripts/smoke-processador.sh [--escala | --pior-caso] | tee <evidência>.txt
#   (sem argumentos)  itens 6 a 12, 15 e 16: as 6 fixtures, 1 min em 720p (RNF05), 3 x 1 min em 1080p
#                     juntos (RNF01), vídeo corrompido, regras, reprocessar, DLQ e logs
#   --escala          itens 13 e 14, 15 e 16: ESCALA_VIDEOS (padrão 8) vídeos de 1 min em 1080p de uma
#                     vez; acompanha réplicas, fila, Pending, memória e CPU do pod e espera o KEDA
#                     voltar a 1 réplica. Redirecione para evidencias/F5/keda.txt
#   --pior-caso       passo 8 (opcional): 5 min em 1080p (≈ 430 MB) -> CONCLUIDO em < 5 min (RNF05)
# Pré-requisitos: AWS CLI com credenciais do Academy, jq, curl, unzip, python3, o ambiente de pé
#   (subir-ambiente.sh), o ~/.config/fiapx/ambiente.env do token-teste.sh e os vídeos da janela em
#   videos-janela/ (scripts/gerar-videos-janela.sh). kubectl é opcional: sem ele, os itens que olham o
#   cluster saem como SKIP (e o 13 e o 14 não têm o que medir).
# Usa o usuário de teste 03 (o limite de 10 vídeos em andamento é por usuário; o smoke-videos.sh usa
#   o 01 e o 02). Lê do SSM: /fiapx/borda/api-url.
# NÃO rode com o KEDA pausado em 0 (o script confere) nem junto com o smoke-videos.sh: aquele
#   simula o Processador, e os dois disputariam os mesmos vídeos (F5-p).
# Imprime PASS/FAIL/SKIP por item. NUNCA imprime token, e-mail nem URL assinada: só host e caminho.
# Saída: 0 se tudo passar (SKIP não conta), 1 se alguma verificação falhar, 2 se faltar pré-requisito.
# Variáveis: AWS_REGION (padrão us-east-1), FIAPX_INFRA_DIR (padrão ../fiapx-infra), NAMESPACE (padrão
#   fiapx), VIDEOS_JANELA_DIR (padrão videos-janela/), USUARIO (padrão 03), ESCALA_VIDEOS (padrão 8),
#   PRAZO_JOB (segundos para um vídeo de 1 min terminar; padrão 300)
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RAIZ="$(dirname "$DIR")"
INFRA="${FIAPX_INFRA_DIR:-$(dirname "$RAIZ")/fiapx-infra}"
FIXTURES="$RAIZ/src/test/resources/fixtures"
VIDEOS="${VIDEOS_JANELA_DIR:-$RAIZ/videos-janela}"
export AWS_DEFAULT_REGION="${AWS_REGION:-us-east-1}"
export AWS_PAGER=""
NAMESPACE="${NAMESPACE:-fiapx}"
USUARIO="${USUARIO:-03}"
ESCALA_VIDEOS="${ESCALA_VIDEOS:-8}"
PRAZO_JOB="${PRAZO_JOB:-300}"
DEPLOY="fiapx-processador"
FILA_JOBS="fiapx-processamento"
FILA_DLQ="fiapx-processamento-dlq"
MODO="completo"

case "${1:-}" in
  -h|--help) sed -n '2,/^set -euo/p' "$0" | grep '^#' | sed 's/^# \{0,1\}//'; exit 0 ;;
  --escala) MODO="escala" ;;
  --pior-caso) MODO="pior-caso" ;;
  "") ;;
  *) echo "Argumento desconhecido: $1" >&2; exit 2 ;;
esac

for cmd in aws jq curl unzip python3; do
  command -v "$cmd" > /dev/null || { echo "Falta o comando: $cmd" >&2; exit 2; }
done
[[ -x "$INFRA/scripts/token-teste.sh" ]] || { echo "token-teste.sh não encontrado em $INFRA/scripts (FIAPX_INFRA_DIR)" >&2; exit 2; }
[[ "$ESCALA_VIDEOS" =~ ^[0-9]+$ && "$ESCALA_VIDEOS" -ge 1 && "$ESCALA_VIDEOS" -le 8 ]] \
  || { echo "ESCALA_VIDEOS deve ir de 1 a 8 (os vídeos que gerar-videos-janela.sh cria)" >&2; exit 2; }

# Os arquivos que o modo usa precisam existir antes de qualquer chamada à AWS.
precisa_arquivo() {
  [[ -f "$1" ]] || { echo "Arquivo não encontrado: $1${2:+ ($2)}" >&2; exit 2; }
}
case "$MODO" in
  completo)
    for f in valido-3s corrompido sem-frames longo-6min 4k-2s playlist-disfarcada; do precisa_arquivo "$FIXTURES/$f.mp4" "scripts/gerar-fixtures.sh"; done
    precisa_arquivo "$VIDEOS/1min-720p.mp4" "scripts/gerar-videos-janela.sh"
    for i in 1 2 3; do precisa_arquivo "$VIDEOS/1min-1080p-$i.mp4" "scripts/gerar-videos-janela.sh"; done
    ;;
  escala)
    for ((i = 1; i <= ESCALA_VIDEOS; i++)); do precisa_arquivo "$VIDEOS/1min-1080p-$i.mp4" "scripts/gerar-videos-janela.sh"; done
    ;;
  pior-caso)
    precisa_arquivo "$VIDEOS/5min-1080p.mp4" "scripts/gerar-videos-janela.sh --pior-caso"
    ;;
esac

TMP=$(mktemp -d)
umask 077
trap 'rm -rf "$TMP"' EXIT

ssm() { aws ssm get-parameter --name "$1" --query Parameter.Value --output text; }
# Mostra só host e caminho: a query de uma URL assinada carrega a assinatura.
url_curta() { sed -E 's#^(https?://[^/?]+)([^?]*).*#\1\2#' <<< "$1"; }

FALHAS=0
pass() { printf 'PASS  %-4s %s (%s)\n' "$1" "$2" "$3"; }
fail() { printf 'FAIL  %-4s %s (%s)\n' "$1" "$2" "$3"; FALHAS=$((FALHAS + 1)); }
skip() { printf 'SKIP  %-4s %s (%s)\n' "$1" "$2" "$3"; }

# --- Cluster (opcional) --------------------------------------------------------------------
TEM_KUBECTL=false
if command -v kubectl > /dev/null && kubectl get deploy "$DEPLOY" -n "$NAMESPACE" > /dev/null 2>&1; then
  TEM_KUBECTL=true
fi

if $TEM_KUBECTL; then
  pausa=$(kubectl get scaledobject "$DEPLOY" -n "$NAMESPACE" \
    -o jsonpath='{.metadata.annotations.autoscaling\.keda\.sh/paused-replicas}' 2> /dev/null || true)
  if [[ -n "$pausa" ]]; then
    echo "O ScaledObject $DEPLOY está pausado em $pausa réplica(s) (anotação paused-replicas)." >&2
    echo "Remova: kubectl annotate scaledobject $DEPLOY -n $NAMESPACE autoscaling.keda.sh/paused-replicas-" >&2
    exit 2
  fi
fi

# --- Token (num arquivo de configuração do curl, 0600: nunca na linha de comando) ---------------
renovar_token() {
  local token
  token=$("$INFRA/scripts/token-teste.sh" "$USUARIO")
  printf 'header = "Authorization: Bearer %s"\n' "$token" > "$TMP/auth.cfg"
}
renovar_token

API=$(ssm /fiapx/borda/api-url)
API="${API%/}"
FILA_JOBS_URL=$(aws sqs get-queue-url --queue-name "$FILA_JOBS" --query QueueUrl --output text)
FILA_DLQ_URL=$(aws sqs get-queue-url --queue-name "$FILA_DLQ" --query QueueUrl --output text)

echo "Smoke do Processador ($MODO) em $(date -u +%FT%TZ)"
echo "API: $API"
echo "Usuário de teste: $USUARIO; namespace: $NAMESPACE; kubectl: $($TEM_KUBECTL && echo sim || echo não)"
echo

# api <nome> <método> <caminho> [args do curl...]: imprime o status; corpo em $TMP/<nome>.corpo.
api() {
  local nome="$1" metodo="$2" caminho="$3"
  shift 3
  # O token do Cognito dura pouco: renova se o arquivo tiver mais de 40 minutos.
  if [[ -n "$(find "$TMP/auth.cfg" -mmin +40 2> /dev/null)" ]]; then renovar_token; fi
  curl --silent --show-error --max-time 30 --request "$metodo" \
    --output "$TMP/$nome.corpo" --write-out '%{http_code}' -K "$TMP/auth.cfg" "$@" "$API$caminho" || true
}

# --- Fluxo real: solicitar, enviar, esperar -------------------------------------------------
# solicitar <rótulo> <arquivo>: POST /api/videos; imprime o videoId (vazio se falhar). O corpo fica em
# $TMP/p-<rótulo>.corpo; o videoId em $TMP/id-<rótulo>.
solicitar() {
  local rotulo="$1" arquivo="$2" corpo status id
  corpo=$(jq -n --arg n "smoke-f5-$rotulo.mp4" --argjson t "$(stat -c %s "$arquivo")" \
    '{nomeArquivo: $n, tamanhoBytes: $t, contentType: "video/mp4"}')
  status=$(api "p-$rotulo" POST /api/videos -H 'Content-Type: application/json' --data "$corpo")
  if [[ "$status" != 201 ]]; then
    echo "   POST /api/videos ($rotulo) -> HTTP $status $(jq -r '.codigo // empty' "$TMP/p-$rotulo.corpo" 2> /dev/null || true)" >&2
    return 0
  fi
  id=$(jq -r '.videoId // empty' "$TMP/p-$rotulo.corpo")
  echo "$id" > "$TMP/id-$rotulo"
  echo "$id"
}

# enviar <rótulo> <arquivo>: PUT para a URL emitida, com os cabeçalhos devolvidos; grava o status do S3
# em $TMP/put-<rótulo>.status. A URL fica num arquivo de configuração do curl (0600).
enviar() {
  local rotulo="$1" arquivo="$2" status
  {
    printf 'url = "%s"\n' "$(jq -r '.upload.url' "$TMP/p-$rotulo.corpo")"
    jq -r '.upload.cabecalhos // {} | to_entries[] | "header = \"\(.key): \(.value)\""' "$TMP/p-$rotulo.corpo"
  } > "$TMP/put-$rotulo.cfg"
  status=$(curl --silent --show-error --max-time 900 --request PUT --output /dev/null \
    --write-out '%{http_code}' -K "$TMP/put-$rotulo.cfg" --upload-file "$arquivo" || true)
  echo "$status" > "$TMP/put-$rotulo.status"
}

# subir <rótulo> <arquivo>... : solicita todos em sequência e envia todos ao mesmo tempo. Quem falhar
# no POST ou no PUT fica sem arquivo id-<rótulo> (ou com put-<rótulo>.status != 200).
# Argumentos em pares: rótulo arquivo rótulo arquivo ...
subir() {
  local -a rotulos=() arquivos=()
  while (($# >= 2)); do rotulos+=("$1"); arquivos+=("$2"); shift 2; done
  local i
  for i in "${!rotulos[@]}"; do solicitar "${rotulos[$i]}" "${arquivos[$i]}" > /dev/null; done
  for i in "${!rotulos[@]}"; do
    [[ -f "$TMP/id-${rotulos[$i]}" ]] || continue
    enviar "${rotulos[$i]}" "${arquivos[$i]}" &
  done
  wait
}

id_de() { cat "$TMP/id-$1" 2> /dev/null || true; }
put_ok() { [[ "$(cat "$TMP/put-$1.status" 2> /dev/null || true)" == 200 ]]; }

# detalhe <rótulo>: GET do vídeo; o corpo fica em $TMP/d-<rótulo>.corpo.
detalhe() { api "d-$1" GET "/api/videos/$(id_de "$1")" > /dev/null; }
campo() { jq -r --arg c "$2" '.[$c] // empty' "$TMP/d-$1.corpo" 2> /dev/null || true; }

# esperar <prazo s> <rótulo>...: espera todos chegarem a CONCLUIDO ou FALHOU; 0 se todos chegaram.
esperar() {
  local prazo="$1" fim r
  shift
  local -a pendentes=("$@") restantes
  fim=$((SECONDS + prazo))
  while ((${#pendentes[@]} > 0)) && ((SECONDS < fim)); do
    restantes=()
    for r in "${pendentes[@]}"; do
      detalhe "$r"
      case "$(campo "$r" status)" in
        CONCLUIDO | FALHOU) ;;
        *) restantes+=("$r") ;;
      esac
    done
    pendentes=("${restantes[@]+"${restantes[@]}"}")
    ((${#pendentes[@]} == 0)) || sleep 3
  done
  ((${#pendentes[@]} == 0))
}

# --- Medidas pelo histórico ---------------------------------------------------------------------
# marca <rótulo> <tentativa> <PROCESSANDO|FIM>: instante da última mudança para PROCESSANDO, ou para
# CONCLUIDO/FALHOU, na tentativa.
marca() {
  jq -r --argjson n "$2" --arg q "$3" '
    [.historico[]? | select(.tentativa == $n)
      | select(if $q == "FIM" then (.para == "CONCLUIDO" or .para == "FALHOU") else .para == $q end)]
    | last | .ocorridoEm // empty' "$TMP/d-$1.corpo" 2> /dev/null || true
}

# segundos <início ISO> <fim ISO>: diferença com frações (os instantes vêm com milissegundos).
segundos() {
  python3 -I - "$1" "$2" << 'PY'
import re, sys
from datetime import datetime, timezone

def lido(texto):
    texto = re.sub(r'(\.\d+)?Z$', lambda m: ((m.group(1) or '.0') + '000000')[:7] + '+00:00', texto)
    return datetime.fromisoformat(texto).astimezone(timezone.utc)

print('%.1f' % (lido(sys.argv[2]) - lido(sys.argv[1])).total_seconds())
PY
}

# duracao <rótulo> <tentativa>: segundos de PROCESSANDO até o fim; vazio se faltar uma das marcas.
duracao() {
  local ini fim
  ini=$(marca "$1" "$2" PROCESSANDO)
  fim=$(marca "$1" "$2" FIM)
  [[ -n "$ini" && -n "$fim" ]] || return 0
  segundos "$ini" "$fim"
}

# sobreposicao <rótulo>...: "<pares sobrepostos>/<pares> <todos|nem-todos>" da última tentativa de cada um.
sobreposicao() {
  local r ini fim args=()
  for r in "$@"; do
    ini=$(marca "$r" "$(campo "$r" tentativa)" PROCESSANDO)
    fim=$(marca "$r" "$(campo "$r" tentativa)" FIM)
    [[ -n "$ini" && -n "$fim" ]] || { echo "sem-marcas"; return 0; }
    args+=("$ini" "$fim")
  done
  python3 -I - "${args[@]}" << 'PY'
import re, sys
from datetime import datetime, timezone

def lido(texto):
    texto = re.sub(r'(\.\d+)?Z$', lambda m: ((m.group(1) or '.0') + '000000')[:7] + '+00:00', texto)
    return datetime.fromisoformat(texto).astimezone(timezone.utc)

v = [lido(t) for t in sys.argv[1:]]
intervalos = [(v[i], v[i + 1]) for i in range(0, len(v), 2)]
pares = sobrepostos = 0
for i in range(len(intervalos)):
    for j in range(i + 1, len(intervalos)):
        pares += 1
        if max(intervalos[i][0], intervalos[j][0]) < min(intervalos[i][1], intervalos[j][1]):
            sobrepostos += 1
todos = max(i[0] for i in intervalos) < min(i[1] for i in intervalos)
print('%d/%d %s' % (sobrepostos, pares, 'todos' if todos else 'nem-todos'))
PY
}

# --- Zip --------------------------------------------------------------------------------------
# baixar_zip <rótulo>: GET .../download e baixa o zip para $TMP/<rótulo>.zip; imprime o status do download.
baixar_zip() {
  local rotulo="$1" status url
  status=$(api "dl-$rotulo" GET "/api/videos/$(id_de "$rotulo")/download")
  if [[ "$status" == 200 ]]; then
    url=$(jq -r '.url // empty' "$TMP/dl-$rotulo.corpo")
    printf 'url = "%s"\n' "$url" > "$TMP/get-$rotulo.cfg"
    if curl --silent --show-error --max-time 120 --output "$TMP/$rotulo.zip" -K "$TMP/get-$rotulo.cfg"; then
      echo "$status"
      return 0
    fi
    echo "falha-no-GET"
    return 0
  fi
  echo "$status"
}

# conferir_zip <rótulo> <largura>x<altura> [tolerância de frames]: confere o zip baixado. Imprime
# "<frames> <WxH>" se tudo bater (frame_0001.png em diante, sem buracos, igual ao qtdFrames do detalhe, zip
# íntegro, dimensões do primeiro PNG); senão imprime o problema e retorna 1.
conferir_zip() {
  local rotulo="$1" esperadas="$2" zip="$TMP/$1.zip" qtd nomes esperados dim
  [[ -s "$zip" ]] || { echo "zip-ausente"; return 1; }
  unzip -tq "$zip" > /dev/null 2>&1 || { echo "zip-corrompido"; return 1; }
  qtd=$(campo "$rotulo" qtdFrames)
  nomes=$(unzip -Z1 "$zip" | sort)
  [[ -n "$qtd" && "$qtd" -ge 1 ]] || { echo "qtdFrames-ausente"; return 1; }
  esperados=$(printf 'frame_%04d.png\n' $(seq 1 "$qtd") | sort)
  [[ "$nomes" == "$esperados" ]] || { echo "nomes-diferentes-de-frame_0001..frame_$(printf '%04d' "$qtd")"; return 1; }
  # Só os 24 primeiros bytes do PNG: o IHDR guarda a largura e a altura (big-endian) nos bytes 16 a 23.
  dim=$({ unzip -p "$zip" frame_0001.png | head -c 24 | python3 -I -c \
    "import sys,struct; d=sys.stdin.buffer.read(24); print('%dx%d' % struct.unpack('>II', d[16:24]))"; } 2> /dev/null || true)
  [[ "$dim" == "$esperadas" ]] || { echo "dimensoes-$dim-esperadas-$esperadas"; return 1; }
  echo "$qtd $dim"
}

# --- Logs do cluster ------------------------------------------------------------------------
# capturar_logs: acrescenta os logs de TODOS os pods atuais do Processador em $TMP/logs.txt (o scale-down
# apaga os pods e os logs: capture logo depois de cada fase).
capturar_logs() {
  $TEM_KUBECTL || return 0
  kubectl logs -n "$NAMESPACE" -l "app=$DEPLOY" --tail=-1 --prefix=true --max-log-requests=10 >> "$TMP/logs.txt" 2> /dev/null || true
}

# linhas_do_video <videoId>: "<pod>\t<json>" das linhas de log do vídeo.
linhas_do_video() {
  grep -F "$1" "$TMP/logs.txt" 2> /dev/null | sed -E 's#^\[pod/([^/]+)/[^]]*\] #\1\t#' || true
}

# --- Fila ---------------------------------------------------------------------------------------
# mensagens <url da fila>: visíveis + em voo.
mensagens() {
  aws sqs get-queue-attributes --queue-url "$1" \
    --attribute-names ApproximateNumberOfMessages ApproximateNumberOfMessagesNotVisible \
    --query 'Attributes.[ApproximateNumberOfMessages,ApproximateNumberOfMessagesNotVisible]' --output text \
    | awk '{print $1 + $2}'
}

# ================================ Itens ====================================================

# 6. Deploy: rollout pronto e o ScaledObject Ready (QF5-05).
item_deploy() {
  if ! $TEM_KUBECTL; then
    skip 6 "Deploy: rollout e ScaledObject Ready" "kubectl indisponível ou sem acesso ao deploy $DEPLOY"
    return 0
  fi
  local prontas pronto_so ativo
  prontas=$(kubectl get deploy "$DEPLOY" -n "$NAMESPACE" -o jsonpath='{.status.readyReplicas}' 2> /dev/null || true)
  pronto_so=$(kubectl get scaledobject "$DEPLOY" -n "$NAMESPACE" \
    -o jsonpath='{.status.conditions[?(@.type=="Ready")].status}' 2> /dev/null || true)
  ativo=$(kubectl get scaledobject "$DEPLOY" -n "$NAMESPACE" \
    -o jsonpath='{.status.conditions[?(@.type=="Active")].status}' 2> /dev/null || true)
  if [[ "${prontas:-0}" -ge 1 && "$pronto_so" == True ]]; then
    pass 6 "Deployment com réplica pronta e ScaledObject Ready" "prontas=$prontas Ready=$pronto_so Active=${ativo:-?}"
  else
    fail 6 "Deployment com réplica pronta e ScaledObject Ready" "prontas=${prontas:-0} Ready=${pronto_so:-?}; veja kubectl describe scaledobject $DEPLOY -n $NAMESPACE"
  fi
}

# 15. DLQ vazia no fim.
item_dlq() {
  local n
  n=$(mensagens "$FILA_DLQ_URL")
  if [[ "$n" == 0 ]]; then pass 15 "DLQ $FILA_DLQ vazia" "0 mensagens"; else fail 15 "DLQ $FILA_DLQ vazia" "$n mensagem(ns)"; fi
}

# 16. Logs: JSON com videoId, correlationId, tentativa e recebimento; nenhum segredo.
# <videoId>: um vídeo que tenha linha de log (o corrompido, que sempre loga o stderr do ffprobe).
item_logs() {
  if ! $TEM_KUBECTL; then
    skip 16 "Logs do Processador" "kubectl indisponível ou sem acesso ao deploy $DEPLOY"
    return 0
  fi
  capturar_logs
  local id="$1" completas vazados nao_json
  completas=$(grep -F "$id" "$TMP/logs.txt" | sed -E 's#^\[pod/[^]]*\] ##' \
    | jq -c --arg v "$id" 'select(.videoId == $v and .correlationId != null and .tentativa != null and .recebimento != null)' 2> /dev/null \
    | wc -l | tr -d ' ' || true)
  # Segredo: URL assinada, credencial AWS, JWT e e-mail. O nomeArquivo nunca é logado.
  vazados=$(grep -cE 'X-Amz-Signature|X-Amz-Credential|AKIA[0-9A-Z]{12,}|ASIA[0-9A-Z]{12,}|eyJ[A-Za-z0-9_-]{10,}|[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}' "$TMP/logs.txt" || true)
  nao_json=$(sed -E 's#^\[pod/[^]]*\] ##' "$TMP/logs.txt" | grep -cv '^{' || true)
  if [[ "${completas:-0}" -ge 1 && "$vazados" == 0 ]]; then
    pass 16 "Logs em JSON com videoId, correlationId, tentativa e recebimento; nenhum segredo" \
      "$(wc -l < "$TMP/logs.txt" | tr -d ' ') linhas; $completas do vídeo com os 4 campos; fora do JSON: $nao_json"
  else
    fail 16 "Logs em JSON com videoId, correlationId, tentativa e recebimento; nenhum segredo" \
      "linhas do vídeo com os 4 campos=${completas:-0}; linhas suspeitas=$vazados"
  fi
}

# ================================ Modo completo ====================================================
if [[ "$MODO" == completo ]]; then
  echo "== Preparação"
  fila_inicial=$(mensagens "$FILA_JOBS_URL")
  if [[ "$fila_inicial" != 0 ]]; then
    echo "ATENÇÃO: a fila $FILA_JOBS tem $fila_inicial mensagem(ns) antes do smoke (restos do smoke-videos.sh?). Elas serão processadas pelo Processador real." >&2
  fi
  item_deploy
  echo

  echo "== Fixtures (itens 7, 10 e 11): 6 vídeos ao mesmo tempo"
  subir valido "$FIXTURES/valido-3s.mp4" corrompido "$FIXTURES/corrompido.mp4" \
    semframes "$FIXTURES/sem-frames.mp4" longo "$FIXTURES/longo-6min.mp4" \
    k4 "$FIXTURES/4k-2s.mp4" playlist "$FIXTURES/playlist-disfarcada.mp4"
  prontos=()
  for r in valido corrompido semframes longo k4 playlist; do
    if [[ -n "$(id_de "$r")" ]] && put_ok "$r"; then prontos+=("$r"); else fail "7-11" "Enviar a fixture $r (POST -> 201, PUT -> 200)" "PUT=$(cat "$TMP/put-$r.status" 2> /dev/null || echo sem-POST)"; fi
  done
  esperar "$PRAZO_JOB" "${prontos[@]}" || echo "   (algum vídeo não terminou em $PRAZO_JOB s)"
  for r in "${prontos[@]}"; do detalhe "$r"; done
  capturar_logs
  echo

  # 7. Zip real do valido-3s.mp4 (CA03.1): 3 frames (± 1), frame_0001.png em diante, download 200.
  if [[ -n "$(id_de valido)" ]]; then
    st=$(campo valido status)
    dl=$(baixar_zip valido)
    if [[ "$st" == CONCLUIDO && "$dl" == 200 ]] && res=$(conferir_zip valido 320x240); then
      qtd=${res%% *}
      if [[ "$qtd" -ge 2 && "$qtd" -le 4 ]]; then
        pass 7 "valido-3s.mp4 -> CONCLUIDO, download 200, frame_0001.png em diante, PNG ${res#* }" "$qtd frames"
      else
        fail 7 "valido-3s.mp4 -> 3 frames (± 1)" "$qtd frames"
      fi
    else
      fail 7 "valido-3s.mp4 -> CONCLUIDO, download 200 e zip conferido" "status=${st:-?} download=$dl ${res:-}"
    fi
  fi

  # 10. Falha sem retry: corrompido -> FALHOU, VIDEO_INVALIDO, tentativa 1, um único job no log.
  if [[ -n "$(id_de corrompido)" ]]; then
    id=$(id_de corrompido)
    st=$(campo corrompido status)
    cod=$(campo corrompido codigoErro)
    tent=$(campo corrompido tentativa)
    if $TEM_KUBECTL; then
      recebimentos=$(linhas_do_video "$id" | cut -f2 | jq -r '.recebimento // empty' 2> /dev/null | sort -u | tr '\n' ',' | sed 's/,$//' || true)
      linhas_ok=$([[ "$recebimentos" == 1 ]] && echo sim || echo "não (recebimentos: ${recebimentos:-nenhum})")
    else
      linhas_ok="n/a (sem kubectl)"
    fi
    dlq_agora=$(mensagens "$FILA_DLQ_URL")
    if [[ "$st" == FALHOU && "$cod" == VIDEO_INVALIDO && "$tent" == 1 && "$dlq_agora" == 0 && ( "$linhas_ok" == sim || "$linhas_ok" == n/a* ) ]]; then
      pass 10 "corrompido.mp4 -> FALHOU VIDEO_INVALIDO, tentativa 1, DLQ vazia" "um único recebimento no log: $linhas_ok"
    else
      fail 10 "corrompido.mp4 -> FALHOU VIDEO_INVALIDO, tentativa 1, um único job, DLQ vazia" \
        "status=${st:-?} codigo=${cod:-?} tentativa=${tent:-?} DLQ=$dlq_agora recebimento único=$linhas_ok"
    fi
  fi

  # 11. Regras: longo -> DURACAO_EXCEDIDA (e reprocessar -> 409); 4k -> 1920x1080; playlist -> VIDEO_INVALIDO
  # (QF5-01); sem-frames -> VIDEO_INVALIDO (QF5-02).
  if [[ -n "$(id_de longo)" ]]; then
    st=$(campo longo status)
    cod=$(campo longo codigoErro)
    rep=$(api reproc-longo POST "/api/videos/$(id_de longo)/reprocessar")
    if [[ "$st" == FALHOU && "$cod" == DURACAO_EXCEDIDA && "$rep" == 409 ]]; then
      pass 11a "longo-6min.mp4 -> FALHOU DURACAO_EXCEDIDA e reprocessar -> 409" "$(jq -r '.codigo // empty' "$TMP/reproc-longo.corpo")"
    else
      fail 11a "longo-6min.mp4 -> FALHOU DURACAO_EXCEDIDA e reprocessar -> 409" "status=${st:-?} codigo=${cod:-?} reprocessar=$rep"
    fi
  fi
  if [[ -n "$(id_de k4)" ]]; then
    st=$(campo k4 status)
    dl=$(baixar_zip k4)
    if [[ "$st" == CONCLUIDO && "$dl" == 200 ]] && res=$(conferir_zip k4 1920x1080); then
      pass 11b "4k-2s.mp4 -> CONCLUIDO com frames em 1920x1080 (CA03.2)" "$res"
    else
      fail 11b "4k-2s.mp4 -> CONCLUIDO com frames em 1920x1080" "status=${st:-?} download=$dl ${res:-}"
    fi
  fi
  if [[ -n "$(id_de playlist)" ]]; then
    st=$(campo playlist status)
    cod=$(campo playlist codigoErro)
    if [[ "$st" == FALHOU && "$cod" == VIDEO_INVALIDO ]]; then
      pass 11c "playlist-disfarcada.mp4 -> FALHOU VIDEO_INVALIDO (QF5-01; a rede não é tocada: o teste do adapter prova)" "$cod"
    else
      fail 11c "playlist-disfarcada.mp4 -> FALHOU VIDEO_INVALIDO" "status=${st:-?} codigo=${cod:-?}"
    fi
  fi
  if [[ -n "$(id_de semframes)" ]]; then
    st=$(campo semframes status)
    cod=$(campo semframes codigoErro)
    if [[ "$st" == FALHOU && "$cod" == VIDEO_INVALIDO ]]; then
      pass 11d "sem-frames.mp4 -> FALHOU VIDEO_INVALIDO (QF5-02: ffmpeg sai com código ≠ 0)" "$cod"
    else
      fail 11d "sem-frames.mp4 -> FALHOU VIDEO_INVALIDO" "status=${st:-?} codigo=${cod:-?}"
    fi
  fi
  echo

  # 8. RNF05: 1 min em 720p, sozinho, em menos de 60 s de PROCESSANDO a CONCLUIDO.
  echo "== 1 min em 720p (item 8, RNF05)"
  subir r720 "$VIDEOS/1min-720p.mp4"
  if [[ -n "$(id_de r720)" ]] && put_ok r720 && esperar "$PRAZO_JOB" r720; then
    capturar_logs
    st=$(campo r720 status)
    dur=$(duracao r720 1)
    if [[ "$st" == CONCLUIDO && -n "$dur" ]] && awk -v d="$dur" 'BEGIN { exit !(d < 60) }'; then
      pass 8 "1 min em 720p: PROCESSANDO -> CONCLUIDO em $dur s (< 60 s, RNF05)" "frames=$(campo r720 qtdFrames) zip=$(campo r720 tamanhoZipBytes) bytes"
    else
      fail 8 "1 min em 720p: PROCESSANDO -> CONCLUIDO em < 60 s" "status=${st:-?} duração=${dur:-sem marcas no histórico} s codigo=$(campo r720 codigoErro)"
    fi
  else
    fail 8 "1 min em 720p: enviar e esperar o vídeo terminar" "PUT=$(cat "$TMP/put-r720.status" 2> /dev/null || echo sem-POST); prazo $PRAZO_JOB s"
  fi
  echo

  # 9. RNF01: 3 x 1 min em 1080p enviados juntos -> intervalos sobrepostos, pods diferentes.
  echo "== 3 x 1 min em 1080p juntos (item 9, RNF01)"
  subir c1 "$VIDEOS/1min-1080p-1.mp4" c2 "$VIDEOS/1min-1080p-2.mp4" c3 "$VIDEOS/1min-1080p-3.mp4"
  prontos=()
  for r in c1 c2 c3; do if [[ -n "$(id_de $r)" ]] && put_ok "$r"; then prontos+=("$r"); fi; done
  if [[ "${#prontos[@]}" == 3 ]] && esperar "$PRAZO_JOB" c1 c2 c3; then
    capturar_logs
    concluidos=0
    for r in c1 c2 c3; do [[ "$(campo $r status)" == CONCLUIDO ]] && concluidos=$((concluidos + 1)); done
    sob=$(sobreposicao c1 c2 c3)
    detalhe_tempos=""
    for r in c1 c2 c3; do detalhe_tempos+=" $r=$(duracao $r "$(campo $r tentativa)")s"; done
    if $TEM_KUBECTL; then
      pods=$(for r in c1 c2 c3; do linhas_do_video "$(id_de $r)" | cut -f1; done | sort -u | grep -c . || true)
      pods_txt="pods distintos nos logs: $pods"
    else
      pods=0
      pods_txt="logs de pods: n/a (sem kubectl)"
    fi
    # Concorrência provada: ao menos 2 intervalos se sobrepõem (e, com kubectl, 2 pods diferentes).
    pares_sob=${sob%%/*}
    if [[ "$concluidos" == 3 && "$pares_sob" =~ ^[0-9]+$ && "$pares_sob" -ge 1 ]] && { ! $TEM_KUBECTL || [[ "$pods" -ge 2 ]]; }; then
      pass 9 "3 x 1 min em 1080p: os 3 CONCLUIDO e intervalos sobrepostos (pares ${sob%% *}; ${sob##* })" "$pods_txt;$detalhe_tempos"
    else
      fail 9 "3 x 1 min em 1080p: os 3 CONCLUIDO e intervalos sobrepostos em pods diferentes" \
        "concluídos=$concluidos sobreposição=$sob $pods_txt;$detalhe_tempos"
    fi
  else
    fail 9 "3 x 1 min em 1080p: enviar os 3 e esperar" "enviados=${#prontos[@]}/3; prazo $PRAZO_JOB s"
  fi
  echo

  # 12. Reprocessar o corrompido: 202, NA_FILA, tentativa 2 -> FALHOU de novo, tentativa 1 intacta.
  echo "== Reprocessar o corrompido (item 12)"
  if [[ -n "$(id_de corrompido)" ]]; then
    detalhe corrompido
    antes=$(jq -c '[.historico[] | select(.tentativa == 1)] | map([.para, .motivo, .ocorridoEm])' "$TMP/d-corrompido.corpo")
    rep=$(api reproc-corr POST "/api/videos/$(id_de corrompido)/reprocessar")
    tent2=$(jq -r '.tentativa // empty' "$TMP/reproc-corr.corpo" 2> /dev/null || true)
    st_rep=$(jq -r '.status // empty' "$TMP/reproc-corr.corpo" 2> /dev/null || true)
    if [[ "$rep" == 202 && "$tent2" == 2 && "$st_rep" == NA_FILA ]]; then
      esperar "$PRAZO_JOB" corrompido || true
      capturar_logs
      st=$(campo corrompido status)
      cod=$(campo corrompido codigoErro)
      tent=$(campo corrompido tentativa)
      depois=$(jq -c '[.historico[] | select(.tentativa == 1)] | map([.para, .motivo, .ocorridoEm])' "$TMP/d-corrompido.corpo")
      if [[ "$st" == FALHOU && "$cod" == VIDEO_INVALIDO && "$tent" == 2 && "$antes" == "$depois" ]]; then
        pass 12 "Reprocessar: 202, NA_FILA, tentativa 2 -> FALHOU VIDEO_INVALIDO; histórico da tentativa 1 intacto" "$(duracao corrompido 2) s de PROCESSANDO a FALHOU"
      else
        fail 12 "Reprocessar: tentativa 2 termina em FALHOU VIDEO_INVALIDO e a tentativa 1 fica intacta" \
          "status=${st:-?} codigo=${cod:-?} tentativa=${tent:-?} historico-1-igual=$([[ "$antes" == "$depois" ]] && echo sim || echo não)"
      fi
    else
      fail 12 "Reprocessar: 202, NA_FILA, tentativa 2" "HTTP $rep tentativa=${tent2:-?} status=${st_rep:-?}"
    fi
  fi
  echo

  if [[ -n "$(id_de corrompido)" ]]; then item_logs "$(id_de corrompido)"; else skip 16 "Logs do Processador" "sem o vídeo corrompido"; fi
  item_dlq
fi

# ================================ Escala (itens 13 e 14) ===========================================
if [[ "$MODO" == escala ]]; then
  if ! $TEM_KUBECTL; then
    echo "O modo --escala mede o cluster: precisa do kubectl com acesso ao deploy $DEPLOY." >&2
    exit 2
  fi
  HPA="keda-hpa-$DEPLOY"
  MAX_PRONTAS=0 MAX_ATUAIS=0 MAX_PENDING=0 MAX_MEM=0 MAX_CPU=0
  T0=$SECONDS

  # amostrar: uma linha da série temporal; atualiza os máximos (chamada direta, nunca em $(...)).
  amostrar() {
    local prontas atuais desejadas pendentes fila topo mem cpu
    prontas=$(kubectl get deploy "$DEPLOY" -n "$NAMESPACE" -o jsonpath='{.status.readyReplicas}' 2> /dev/null || true)
    atuais=$(kubectl get hpa "$HPA" -n "$NAMESPACE" -o jsonpath='{.status.currentReplicas}' 2> /dev/null || true)
    desejadas=$(kubectl get hpa "$HPA" -n "$NAMESPACE" -o jsonpath='{.status.desiredReplicas}' 2> /dev/null || true)
    pendentes=$(kubectl get pods -n "$NAMESPACE" -l "app=$DEPLOY" --no-headers 2> /dev/null | awk '$3 == "Pending"' | wc -l | tr -d ' ')
    fila=$(aws sqs get-queue-attributes --queue-url "$FILA_JOBS_URL" \
      --attribute-names ApproximateNumberOfMessages ApproximateNumberOfMessagesNotVisible \
      --query 'Attributes.[ApproximateNumberOfMessages,ApproximateNumberOfMessagesNotVisible]' --output text | awk '{print $1 "+" $2}')
    # kubectl top: NAME CPU(cores) MEMORY(bytes), em m e Mi.
    topo=$(kubectl top pods -n "$NAMESPACE" -l "app=$DEPLOY" --no-headers 2> /dev/null || true)
    mem=$(awk '{gsub(/Mi/, "", $3); if ($3 + 0 > m) m = $3 + 0} END {print m + 0}' <<< "$topo")
    cpu=$(awk '{gsub(/m/, "", $2); if ($2 + 0 > m) m = $2 + 0} END {print m + 0}' <<< "$topo")
    printf 't=%4ds prontas=%s hpa=%s/%s pending=%s fila(visíveis+em voo)=%s memória-máx=%sMi cpu-máx=%sm\n' \
      "$((SECONDS - T0))" "${prontas:-0}" "${atuais:-?}" "${desejadas:-?}" "$pendentes" "$fila" "$mem" "$cpu"
    [[ "${prontas:-0}" -gt "$MAX_PRONTAS" ]] && MAX_PRONTAS=${prontas:-0}
    [[ "${atuais:-0}" =~ ^[0-9]+$ && "${atuais:-0}" -gt "$MAX_ATUAIS" ]] && MAX_ATUAIS=$atuais
    [[ "$pendentes" -gt "$MAX_PENDING" ]] && MAX_PENDING=$pendentes
    [[ "$mem" -gt "$MAX_MEM" ]] && MAX_MEM=$mem
    [[ "$cpu" -gt "$MAX_CPU" ]] && MAX_CPU=$cpu
    return 0
  }

  echo "== Estado antes"
  kubectl get scaledobject,hpa,pods -n "$NAMESPACE"
  fila_inicial=$(mensagens "$FILA_JOBS_URL")
  [[ "$fila_inicial" == 0 ]] || echo "ATENÇÃO: a fila $FILA_JOBS tem $fila_inicial mensagem(ns) antes da escala." >&2
  amostrar
  echo

  echo "== $ESCALA_VIDEOS vídeos de 1 min em 1080p, todos de uma vez"
  args=()
  for ((i = 1; i <= ESCALA_VIDEOS; i++)); do args+=("e$i" "$VIDEOS/1min-1080p-$i.mp4"); done
  # Os uploads rodam em segundo plano; a série temporal começa no primeiro PUT.
  T0=$SECONDS
  subir "${args[@]}" &
  PID_SUBIR=$!
  while kill -0 "$PID_SUBIR" 2> /dev/null; do amostrar; sleep 10; done
  wait "$PID_SUBIR" || true
  labels=()
  for ((i = 1; i <= ESCALA_VIDEOS; i++)); do
    if [[ -n "$(id_de "e$i")" ]] && put_ok "e$i"; then labels+=("e$i"); else echo "   e$i não foi enviado (PUT=$(cat "$TMP/put-e$i.status" 2> /dev/null || echo sem-POST))" >&2; fi
  done
  T_ENVIADOS=$((SECONDS - T0))
  echo "   $ESCALA_VIDEOS enviados em $T_ENVIADOS s"

  fim=$((SECONDS + 900))
  pend=("${labels[@]}")
  while ((${#pend[@]} > 0)) && ((SECONDS < fim)); do
    amostrar
    rest=()
    for r in "${pend[@]}"; do
      detalhe "$r"
      case "$(campo "$r" status)" in CONCLUIDO | FALHOU) ;; *) rest+=("$r") ;; esac
    done
    pend=("${rest[@]+"${rest[@]}"}")
    ((${#pend[@]} == 0)) || sleep 10
  done
  T_DRENADO=$((SECONDS - T0))
  capturar_logs
  concluidos=0
  for r in "${labels[@]}"; do detalhe "$r"; [[ "$(campo "$r" status)" == CONCLUIDO ]] && concluidos=$((concluidos + 1)); done
  echo "   todos terminaram em $T_DRENADO s desde o primeiro PUT; CONCLUIDO: $concluidos/$ESCALA_VIDEOS"
  echo

  echo "== Scale-down: voltar a 1 réplica (estabilização de 120 s)"
  fim=$((SECONDS + 420))
  voltou=false
  while ((SECONDS < fim)); do
    amostrar
    prontas=$(kubectl get deploy "$DEPLOY" -n "$NAMESPACE" -o jsonpath='{.status.replicas}' 2> /dev/null || true)
    if [[ "${prontas:-0}" == 1 ]]; then voltou=true; break; fi
    sleep 15
  done
  T_VOLTOU=$((SECONDS - T0))
  echo
  echo "== Estado depois"
  kubectl get scaledobject,hpa,pods -n "$NAMESPACE"
  echo
  echo "== Requests por nó (kubectl describe nodes)"
  kubectl describe nodes | awk '/^Name:/ {print} /Allocated resources:/ {p = 5} p > 0 {print; p--}'
  echo

  esperado=$((ESCALA_VIDEOS < 4 ? ESCALA_VIDEOS : 4))
  if [[ "$MAX_ATUAIS" -ge "$esperado" && "$voltou" == true && "$concluidos" == "${#labels[@]}" && "${#labels[@]}" -ge 1 ]]; then
    pass 13 "KEDA: 1 -> $MAX_ATUAIS réplicas (HPA) com a fila e de volta a 1; todos CONCLUIDO" \
      "máx. prontas=$MAX_PRONTAS, Pending máx.=$MAX_PENDING, drenou em ${T_DRENADO}s, voltou a 1 em ${T_VOLTOU}s"
  else
    fail 13 "KEDA: sobe a $esperado réplicas com a fila e volta a 1; todos CONCLUIDO" \
      "máx. HPA=$MAX_ATUAIS máx. prontas=$MAX_PRONTAS voltou-a-1=$voltou concluídos=$concluidos/${#labels[@]}"
  fi

  # 14. Capacidade: sem OOMKilled nem Evicted; memória e CPU anotadas para a QF5-04.
  oom=$(kubectl get pods -n "$NAMESPACE" -l "app=$DEPLOY" -o json 2> /dev/null \
    | jq '[.items[] | select(([.status.containerStatuses[]?.lastState.terminated.reason, .status.containerStatuses[]?.state.terminated.reason, .status.reason] | any(. == "OOMKilled" or . == "Evicted")))] | length' || echo "?")
  reinicios=$(kubectl get pods -n "$NAMESPACE" -l "app=$DEPLOY" -o json 2> /dev/null \
    | jq '[.items[].status.containerStatuses[]?.restartCount] | add // 0' || echo "?")
  if [[ "$oom" == 0 ]]; then
    pass 14 "Sem OOMKilled nem Evicted com $ESCALA_VIDEOS vídeos em 1080p (QF5-04: anote a memória)" \
      "memória máx. do pod=${MAX_MEM}Mi (limite 1536Mi), CPU máx.=${MAX_CPU}m, reinícios=$reinicios"
  else
    fail 14 "Sem OOMKilled nem Evicted com $ESCALA_VIDEOS vídeos em 1080p" "pods com OOMKilled/Evicted=$oom reinícios=$reinicios memória máx.=${MAX_MEM}Mi"
  fi
  echo
  [[ "${#labels[@]}" -ge 1 ]] && item_logs "$(id_de "${labels[0]}")"
  item_dlq
fi

# ================================ Pior caso (opcional) ===========================================
if [[ "$MODO" == pior-caso ]]; then
  echo "== 5 min em 1080p (passo 8, RNF05)"
  subir pior "$VIDEOS/5min-1080p.mp4"
  if [[ -n "$(id_de pior)" ]] && put_ok pior && esperar 900 pior; then
    capturar_logs
    st=$(campo pior status)
    dur=$(duracao pior 1)
    if [[ "$st" == CONCLUIDO && -n "$dur" ]] && awk -v d="$dur" 'BEGIN { exit !(d < 300) }'; then
      pass 8b "5 min em 1080p: PROCESSANDO -> CONCLUIDO em $dur s (< 300 s, RNF05)" "frames=$(campo pior qtdFrames) zip=$(campo pior tamanhoZipBytes) bytes"
    else
      fail 8b "5 min em 1080p: PROCESSANDO -> CONCLUIDO em < 300 s" "status=${st:-?} duração=${dur:-sem marcas} s codigo=$(campo pior codigoErro)"
    fi
  else
    fail 8b "5 min em 1080p: enviar e esperar" "PUT=$(cat "$TMP/put-pior.status" 2> /dev/null || echo sem-POST)"
  fi
  item_dlq
fi

echo
if [[ "$FALHAS" -eq 0 ]]; then
  echo "Smoke do Processador ($MODO): tudo OK."
  echo "Os vídeos criados expiram em 7 dias; o destroy esvazia o bucket."
  exit 0
fi
echo "Smoke do Processador ($MODO): $FALHAS falha(s)."
exit 1
