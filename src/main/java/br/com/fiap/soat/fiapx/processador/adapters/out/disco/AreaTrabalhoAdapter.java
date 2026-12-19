package br.com.fiap.soat.fiapx.processador.adapters.out.disco;

import br.com.fiap.soat.fiapx.processador.application.processamento.port.AreaTrabalhoPort;
import br.com.fiap.soat.fiapx.processador.domain.processamento.FalhaTransitoriaException;
import br.com.fiap.soat.fiapx.processador.domain.processamento.JobProcessamento;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;
import java.util.stream.Stream;

/** {@code /trabalho} (um {@code emptyDir} no EKS): um diretório por job, apagado no fim (F5-k). */
@Slf4j
@Component
public class AreaTrabalhoAdapter implements AreaTrabalhoPort {

    private final Path raiz;

    public AreaTrabalhoAdapter(@Value("${fiapx.processador.trabalho:/trabalho}") Path raiz) {
        this.raiz = raiz.toAbsolutePath().normalize();
    }

    @Override
    public Path criar(JobProcessamento job) {
        try {
            Files.createDirectories(raiz);
            return Files.createDirectory(raiz.resolve(job.videoId() + "-" + job.tentativa() + "-" + UUID.randomUUID()));
        } catch (IOException e) {
            throw new FalhaTransitoriaException("Não foi possível criar o diretório do job", e);
        }
    }

    @Override
    public void limpar(Path diretorio) {
        if (diretorio == null) {
            return;
        }
        apagarArvore(diretorio.toAbsolutePath().normalize());
    }

    @Override
    public void esvaziar() {
        try {
            Files.createDirectories(raiz);
            try (Stream<Path> filhos = Files.list(raiz)) {
                filhos.forEach(this::apagarArvore);
            }
        } catch (IOException | RuntimeException e) {
            log.atWarn().addKeyValue("event", "area_trabalho_nao_esvaziada").addKeyValue("erro", e.getMessage())
                    .log("Não foi possível esvaziar a área de trabalho");
        }
    }

    @Override
    public long espacoLivreBytes() {
        try {
            Files.createDirectories(raiz);
            return Files.getFileStore(raiz).getUsableSpace();
        } catch (IOException e) {
            throw new FalhaTransitoriaException("Não foi possível medir o espaço livre", e);
        }
    }

    private void apagarArvore(Path diretorio) {
        if (!diretorio.startsWith(raiz) || diretorio.equals(raiz) || !Files.exists(diretorio)) {
            return;
        }
        try (Stream<Path> arvore = Files.walk(diretorio)) {
            arvore.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    log.atWarn().addKeyValue("event", "area_trabalho_arquivo_preso")
                            .addKeyValue("erro", e.getClass().getSimpleName()).log("Não foi possível apagar um arquivo");
                }
            });
        } catch (IOException | RuntimeException e) {
            log.atWarn().addKeyValue("event", "area_trabalho_nao_limpa").addKeyValue("erro", e.getMessage())
                    .log("Não foi possível apagar o diretório do job");
        }
    }
}
