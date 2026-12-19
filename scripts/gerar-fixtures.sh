#!/usr/bin/env bash
# Gera as 6 fixtures de vídeo em src/test/resources/fixtures/ (estratégia de testes, seção 5).
# Tudo vem de fontes sintéticas (testsrc) do ffmpeg: nenhum conteúdo de terceiros, as fixtures seguem a licença MIT.
# Precisa de ffmpeg (com libx264) e python3. As fixtures ficam versionadas; rode este script só para refazê-las.
set -euo pipefail

raiz="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
destino="${1:-$raiz/src/test/resources/fixtures}"
mkdir -p "$destino"

gerar() { ffmpeg -hide_banner -nostdin -loglevel error -y -f lavfi "$@"; }

# 1) Válido: 3 s, 10 fps, 320x240 → 3 frames a 1 fps (± 1).
# Sem faststart de propósito: o moov fica no fim do arquivo, como na maioria dos uploads.
gerar -i "testsrc=duration=3:size=320x240:rate=10" -pix_fmt yuv420p -c:v libx264 "$destino/valido-3s.mp4"

# 2) Corrompido: só os 2 KB iniciais do válido (o moov, no fim do arquivo, não existe) → ffprobe falha → VIDEO_INVALIDO.
head -c 2048 "$destino/valido-3s.mp4" > "$destino/corrompido.mp4"

# 3) "Sem frames" (QF5-02): o válido com o conteúdo do mdat zerado (o moov fica íntegro): o ffprobe lê o
#    cabeçalho, mas nenhum quadro decodifica. Medido nos ffmpeg 4.4, 6.1 e 8.1: o ffmpeg SAI COM CÓDIGO ≠ 0
#    (1, 69 e 69) e não gera PNG, ou seja, o resultado real é VIDEO_INVALIDO. Nenhuma receita testada (mdat zerado,
#    mdat truncado, stsz zerado, trilha sem amostras, NAL sem fatia) termina com código 0 sem PNG nas 3 versões;
#    por isso o SEM_FRAMES (saída 0 e nenhum PNG) é coberto no teste do adapter com um ffmpeg falso.
python3 - "$destino/valido-3s.mp4" "$destino/sem-frames.mp4" <<'PY'
import struct, sys
dados = bytearray(open(sys.argv[1], 'rb').read())
i = 0
while i < len(dados):
    tamanho, tipo = struct.unpack('>I4s', dados[i:i + 8])
    if tipo == b'mdat':
        dados[i + 8:i + tamanho] = bytes(tamanho - 8)
        break
    i += tamanho
else:
    sys.exit('mdat não encontrado')
open(sys.argv[2], 'wb').write(dados)
PY

# 4) Longo: 6 min a 1 fps em 160x120 → DURACAO_EXCEDIDA sem extrair (o ffmpeg nem é chamado).
gerar -i "testsrc=duration=360:size=160x120:rate=1" -pix_fmt yuv420p -c:v libx264 -preset veryfast -crf 35 \
  -movflags +faststart "$destino/longo-6min.mp4"

# 5) 4K: 2 s em 3840x2160 → frames em 1920x1080 (CA03.2).
gerar -i "testsrc=duration=2:size=3840x2160:rate=5" -pix_fmt yuv420p -c:v libx264 -preset veryfast -crf 35 \
  -movflags +faststart "$destino/4k-2s.mp4"

# 6) Playlist disfarçada (TM-08, QF5-01): texto de uma playlist HLS com extensão .mp4 que aponta para um endereço
#    local. Com -protocol_whitelist file o ffprobe não chega a abrir conexão alguma. Medido: no 4.4 ele reconhece
#    o HLS, tenta o segmento e falha ("Protocol 'http' not on whitelist"); no 6.1 e no 8.1 nem reconhece o HLS
#    ("moov atom not found"). Nos 3 o ffprobe sai com 1 sem informar o formato → VIDEO_INVALIDO.
printf '#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:3\n#EXT-X-MEDIA-SEQUENCE:0\n#EXTINF:3.0,\nhttp://127.0.0.1:18089/x.ts\n#EXT-X-ENDLIST\n' \
  > "$destino/playlist-disfarcada.mp4"

ls -l "$destino"
