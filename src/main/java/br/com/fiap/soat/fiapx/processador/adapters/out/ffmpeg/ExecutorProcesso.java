package br.com.fiap.soat.fiapx.processador.adapters.out.ffmpeg;

import br.com.fiap.soat.fiapx.processador.domain.processamento.FalhaTransitoriaException;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Roda um processo externo (F5-j, TM-07): ambiente limpo (só o {@code PATH}), stdin fechado, stdout e stderr
 * em arquivos (nunca bloqueiam), timeout com morte do processo e dos descendentes.
 */
@Slf4j
class ExecutorProcesso {

    /** O que o log recebe do stderr: só o final. */
    static final int LIMITE_STDERR_BYTES = 4096;

    record Resultado(int codigoSaida, Path stdout, Path stderr) {

        String stdoutTexto() {
            return ler(stdout);
        }

        /** Últimos 4 KB do stderr: serve ao log e à classificação, nunca ao evento. */
        String stderrFinal() {
            return finalDe(stderr);
        }
    }

    Resultado executar(List<String> comando, Path diretorioSaida, Duration timeout) {
        Path stdout = null;
        Path stderr = null;
        Process processo = null;
        try {
            stdout = Files.createTempFile(diretorioSaida, "proc-", ".out");
            stderr = Files.createTempFile(diretorioSaida, "proc-", ".err");
            ProcessBuilder pb = new ProcessBuilder(comando)
                    .redirectOutput(stdout.toFile())
                    .redirectError(stderr.toFile());
            String path = System.getenv("PATH");
            pb.environment().clear();
            if (path != null) {
                pb.environment().put("PATH", path);
            }
            processo = pb.start();
            processo.getOutputStream().close();
            if (!processo.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                matar(processo);
                throw new FalhaTransitoriaException("Processo excedeu o timeout de " + timeout);
            }
            return new Resultado(processo.exitValue(), stdout, stderr);
        } catch (IOException e) {
            throw new FalhaTransitoriaException("Não foi possível executar o processo externo", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            matar(processo);
            throw new FalhaTransitoriaException("Execução interrompida", e);
        }
    }

    private static void matar(Process processo) {
        if (processo == null) {
            return;
        }
        processo.descendants().forEach(ProcessHandle::destroyForcibly);
        processo.destroyForcibly();
        try {
            processo.waitFor(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String ler(Path arquivo) {
        try {
            return Files.readString(arquivo, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new FalhaTransitoriaException("Não foi possível ler a saída do processo", e);
        }
    }

    static String finalDe(Path arquivo) {
        try (RandomAccessFile f = new RandomAccessFile(arquivo.toFile(), "r")) {
            long tamanho = f.length();
            int n = (int) Math.min(tamanho, LIMITE_STDERR_BYTES);
            byte[] bytes = new byte[n];
            f.seek(tamanho - n);
            f.readFully(bytes);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.warn("Não foi possível ler o stderr do processo: {}", e.getClass().getSimpleName());
            return "";
        }
    }
}
