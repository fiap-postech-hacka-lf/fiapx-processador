package br.com.fiap.soat.fiapx.processador.domain.processamento;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Contêineres aceitos, pelo {@code format_name} do ffprobe, e as extensões declaradas que combinam com cada um. */
public enum FormatoContainer {
    MP4_MOV(Set.of("mp4", "mov"), Set.of("mp4", "mov")),
    AVI(Set.of("avi"), Set.of("avi")),
    MATROSKA_WEBM(Set.of("matroska", "webm"), Set.of("mkv", "webm"));

    private final Set<String> nomesFfprobe;
    private final Set<String> extensoes;

    FormatoContainer(Set<String> nomesFfprobe, Set<String> extensoes) {
        this.nomesFfprobe = nomesFfprobe;
        this.extensoes = extensoes;
    }

    /** {@code formatName} é a lista separada por vírgula, ex.: {@code mov,mp4,m4a,3gp,3g2,mj2}. */
    public static Optional<FormatoContainer> de(String formatName) {
        if (formatName == null) {
            return Optional.empty();
        }
        List<String> nomes = Arrays.asList(formatName.split(","));
        return Arrays.stream(values()).filter(f -> nomes.stream().anyMatch(f.nomesFfprobe::contains)).findFirst();
    }

    public boolean compativelCom(String formatoDeclarado) {
        return extensoes.contains(formatoDeclarado);
    }
}
