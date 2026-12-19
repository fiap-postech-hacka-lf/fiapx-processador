package br.com.fiap.soat.fiapx.processador.domain.processamento;

import java.time.Duration;
import java.util.Optional;

/** As regras do arquivo sobre o que o ffprobe informou (F5-i). */
public class RegrasVideo {

    public static final Duration DURACAO_MAXIMA = Duration.ofMinutes(5);
    public static final Duration TOLERANCIA = Duration.ofSeconds(1);

    /**
     * @param rejeicao            código da falha permanente; vazio se o arquivo foi aceito
     * @param formatoDivergente   o contêiner real é aceito, mas não é o declarado: só aviso e métrica (RP02)
     * @param duracaoDesconhecida o ffprobe não informou a duração: extrair com limite ({@link #limiteExtracao()})
     */
    public record Avaliacao(Optional<CodigoErro> rejeicao, boolean formatoDivergente, boolean duracaoDesconhecida) {

        public boolean aceito() {
            return rejeicao.isEmpty();
        }
    }

    private final Duration duracaoMaxima;
    private final Duration tolerancia;

    public RegrasVideo() {
        this(DURACAO_MAXIMA, TOLERANCIA);
    }

    public RegrasVideo(Duration duracaoMaxima, Duration tolerancia) {
        this.duracaoMaxima = duracaoMaxima;
        this.tolerancia = tolerancia;
    }

    public Avaliacao avaliar(MetadadosVideo metadados, String formatoDeclarado) {
        Optional<FormatoContainer> container = FormatoContainer.de(metadados.formatName());
        if (container.isEmpty()) {
            return rejeitar(CodigoErro.FORMATO_NAO_SUPORTADO);
        }
        if (!metadados.temFaixaDeVideo()) {
            return rejeitar(CodigoErro.VIDEO_INVALIDO);
        }
        Optional<Duration> duracao = metadados.duracaoOpcional();
        if (duracao.isPresent() && duracao.get().compareTo(limiteExtracao()) > 0) {
            return rejeitar(CodigoErro.DURACAO_EXCEDIDA);
        }
        boolean divergente = !container.get().compativelCom(formatoDeclarado);
        return new Avaliacao(Optional.empty(), divergente, duracao.isEmpty());
    }

    /** Máximo mais a tolerância: acima disso é {@code DURACAO_EXCEDIDA}; é também o {@code -t} sem duração. */
    public Duration limiteExtracao() {
        return duracaoMaxima.plus(tolerancia);
    }

    private static Avaliacao rejeitar(CodigoErro codigo) {
        return new Avaliacao(Optional.of(codigo), false, false);
    }
}
