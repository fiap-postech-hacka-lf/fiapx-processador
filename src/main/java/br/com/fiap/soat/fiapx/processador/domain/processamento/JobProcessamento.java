package br.com.fiap.soat.fiapx.processador.domain.processamento;

import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Payload do {@code VideoProntoParaProcessar} já validado. As regras são as do schema que importam para a
 * segurança: a chave do original só pode ser a do próprio usuário e vídeo (nada de {@code ..} nem de outro dono).
 */
public record JobProcessamento(UUID videoId, String usuarioId, int tentativa, String chaveVideo, String formato,
                               long tamanhoBytes, int fps) {

    public static final long TAMANHO_MAXIMO_BYTES = 524_288_000L;
    public static final int FPS = 1;

    private static final Pattern USUARIO = Pattern.compile("^[A-Za-z0-9-]{1,64}$");
    private static final Set<String> FORMATOS = Set.of("mp4", "mov", "avi", "mkv", "webm");

    public static JobProcessamento de(String videoId, String usuarioId, Integer tentativa, String chaveVideo,
                                      String formato, Long tamanhoBytes, Integer fps) {
        exigir(videoId != null && usuarioId != null && tentativa != null && chaveVideo != null
                && formato != null && tamanhoBytes != null && fps != null, "campo obrigatório ausente");
        UUID video = uuid(videoId);
        exigir(USUARIO.matcher(usuarioId).matches(), "usuarioId fora do padrão");
        exigir(tentativa >= 1, "tentativa deve ser >= 1");
        exigir(FORMATOS.contains(formato), "formato não suportado");
        exigir(tamanhoBytes >= 1 && tamanhoBytes <= TAMANHO_MAXIMO_BYTES, "tamanhoBytes fora do limite");
        exigir(fps == FPS, "fps deve ser 1");
        String esperada = "videos/" + usuarioId + "/" + video + "/original." + formato;
        exigir(!chaveVideo.contains("..") && chaveVideo.equals(esperada), "chaveVideo não pertence ao usuário e vídeo");
        return new JobProcessamento(video, usuarioId, tentativa, chaveVideo, formato, tamanhoBytes, fps);
    }

    public String chaveZip() {
        return ChavesArmazenamento.zip(usuarioId, videoId);
    }

    private static UUID uuid(String valor) {
        try {
            return UUID.fromString(valor);
        } catch (IllegalArgumentException e) {
            throw new PayloadInvalidoException("videoId não é um UUID");
        }
    }

    private static void exigir(boolean condicao, String mensagem) {
        if (!condicao) {
            throw new PayloadInvalidoException(mensagem);
        }
    }
}
