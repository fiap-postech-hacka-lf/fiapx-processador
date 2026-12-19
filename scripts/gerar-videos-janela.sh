#!/usr/bin/env bash
# Gera os vídeos sintéticos da janela da F5 (T5.09/T5.10), fora do git, em videos-janela/:
#   1min-720p.mp4          1 vídeo de 1 min em 720p       (RNF05: < 60 s de PROCESSANDO a CONCLUIDO)
#   1min-1080p-1..8.mp4    8 vídeos de 1 min em 1080p     (3 para a concorrência, 8 para o KEDA)
#   5min-1080p.mp4         só com --pior-caso (≈ 430 MB: 5 min em 1080p, o limite do RF02)
# Mesma receita da PoC (poc/ffmpeg/gerar-videos.sh do fiapx-infra): testsrc2 + ruído, o pior caso
# para o PNG, H.264 a 30 fps, bem abaixo dos 500 MB. Quem já existe é mantido (rode de novo à vontade).
#
# Uso: scripts/gerar-videos-janela.sh [--pior-caso]
# Pré-requisito: ffmpeg com libx264. Os 9 vídeos de 1 min somam ≈ 650 MB: gere e confira ANTES da
#   janela (o upload pela internet de casa é a parte lenta; o smoke envia 3 e depois 8 juntos).
# Variáveis: VIDEOS_JANELA_DIR (padrão videos-janela/ na raiz do repositório),
#   BITRATE_720P (padrão 5M), BITRATE_1080P (padrão 10M), DURACAO (segundos dos vídeos de 1 min;
#   padrão 60; só para testar o script)
set -euo pipefail

RAIZ="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DESTINO="${VIDEOS_JANELA_DIR:-$RAIZ/videos-janela}"
BITRATE_720P="${BITRATE_720P:-5M}"
BITRATE_1080P="${BITRATE_1080P:-10M}"
DURACAO="${DURACAO:-60}"
PIOR_CASO=false

for arg in "$@"; do
  case "$arg" in
    --pior-caso) PIOR_CASO=true ;;
    -h|--help) sed -n '2,/^set -euo/p' "$0" | grep '^#' | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "Argumento desconhecido: $arg" >&2; exit 2 ;;
  esac
done

command -v ffmpeg > /dev/null || { echo "Falta o comando: ffmpeg" >&2; exit 2; }
# Em duas etapas: com pipefail, o grep -q fecharia o pipe e o ffmpeg sairia com SIGPIPE.
ENCODERS="$(ffmpeg -hide_banner -encoders 2> /dev/null || true)"
grep -q libx264 <<< "$ENCODERS" || { echo "O ffmpeg precisa do encoder libx264" >&2; exit 2; }
[[ "$DURACAO" =~ ^[0-9]+$ && "$DURACAO" -ge 1 ]] || { echo "DURACAO inválida: $DURACAO" >&2; exit 2; }
mkdir -p "$DESTINO"

# gerar <nome> <resolução> <segundos> <bitrate máximo>: grava em .parcial e só então renomeia,
# para uma interrupção não deixar um mp4 truncado que o smoke enviaria.
gerar() {
  local destino="$DESTINO/$1.mp4"
  if [[ -f "$destino" ]]; then
    echo "$1: já existe ($(stat -c %s "$destino") bytes)"
    return
  fi
  ffmpeg -hide_banner -nostdin -loglevel error -y -f lavfi -i "testsrc2=size=$2:rate=30:duration=$3" \
    -vf 'noise=alls=20:allf=t+u' -c:v libx264 -preset ultrafast -pix_fmt yuv420p \
    -b:v "$4" -maxrate "$4" -bufsize "$4" -f mp4 "$destino.parcial"
  mv "$destino.parcial" "$destino"
  echo "$1: $(stat -c %s "$destino") bytes"
}

# copiar <origem> <nome>: os 8 de 1080p têm o mesmo conteúdo; cada um é um upload e um objeto
# distinto no S3, então copiar basta (e poupa 7 encodes).
copiar() {
  local origem="$DESTINO/$1.mp4" destino="$DESTINO/$2.mp4"
  if [[ -f "$destino" ]]; then
    echo "$2: já existe ($(stat -c %s "$destino") bytes)"
    return
  fi
  cp "$origem" "$destino.parcial"
  mv "$destino.parcial" "$destino"
  echo "$2: $(stat -c %s "$destino") bytes (cópia de $1)"
}

gerar 1min-720p 1280x720 "$DURACAO" "$BITRATE_720P"
gerar 1min-1080p-1 1920x1080 "$DURACAO" "$BITRATE_1080P"
for i in 2 3 4 5 6 7 8; do
  copiar 1min-1080p-1 "1min-1080p-$i"
done
$PIOR_CASO && gerar 5min-1080p 1920x1080 300 12M

echo
echo "Vídeos em $DESTINO:"
ls -l "$DESTINO"
du -ch "$DESTINO"/*.mp4 | tail -n1
