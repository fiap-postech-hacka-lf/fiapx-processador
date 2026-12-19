package br.com.fiap.soat.fiapx.processador.k8s;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * Confere os manifestos de {@code k8s/} sem cluster: o securityContext do TM-07, os recursos da
 * RFC-H-01, a ausência de {@code replicas} (F5-o) e o KEDA (F5-n). O CRD do KEDA não existe fora do
 * cluster, então o {@code ScaledObject} só é conferido aqui.
 */
class ManifestosK8sTest {

  private static Map<String, Object> deployment;
  private static Map<String, Object> scaledObject;
  private static Map<String, Object> triggerAuthentication;

  @BeforeAll
  static void carregar() throws IOException {
    deployment = unico(carregarDocumentos("k8s/deployment.yaml"), "Deployment");
    List<Map<String, Object>> keda = carregarDocumentos("k8s/scaledobject.yaml");
    scaledObject = unico(keda, "ScaledObject");
    triggerAuthentication = unico(keda, "TriggerAuthentication");
  }

  @Test
  @DisplayName("TM-07: não root, sem escalada de privilégio, raiz somente leitura e sem capabilities")
  void securityContextDoTm07() {
    Map<String, Object> pod = mapa(deployment, "spec", "template", "spec", "securityContext");
    assertThat(pod).containsEntry("runAsNonRoot", true).containsEntry("runAsUser", 10001);
    assertThat(mapa(pod, "seccompProfile")).containsEntry("type", "RuntimeDefault");

    Map<String, Object> contexto = mapa(contêiner(), "securityContext");
    assertThat(contexto)
        .containsEntry("runAsNonRoot", true)
        .containsEntry("runAsUser", 10001)
        .containsEntry("allowPrivilegeEscalation", false)
        .containsEntry("readOnlyRootFilesystem", true);
    assertThat(lista(mapa(contexto, "capabilities"), "drop")).containsExactly("ALL");
  }

  @Test
  @DisplayName("O pod não monta o token de ServiceAccount")
  void semTokenDeServiceAccount() {
    assertThat(mapa(deployment, "spec", "template", "spec"))
        .containsEntry("automountServiceAccountToken", false);
  }

  @Test
  @DisplayName("RFC-H-01: CPU 500m/2, memória 768Mi/1536Mi e ephemeral-storage 2Gi/4Gi")
  void recursosDaRfc() {
    Map<String, Object> recursos = mapa(contêiner(), "resources");
    assertThat(mapa(recursos, "requests"))
        .containsEntry("cpu", "500m")
        .containsEntry("memory", "768Mi")
        .containsEntry("ephemeral-storage", "2Gi");
    assertThat(mapa(recursos, "limits"))
        .containsEntry("cpu", "2")
        .containsEntry("memory", "1536Mi")
        .containsEntry("ephemeral-storage", "4Gi");
  }

  @Test
  @DisplayName("F5-o: o deployment não tem spec.replicas (a escala é do KEDA)")
  void semReplicas() {
    assertThat(mapa(deployment, "spec")).doesNotContainKey("replicas");
  }

  @Test
  @DisplayName("Rollout sem indisponibilidade e encerramento de 600 s para o job de até 9 min")
  void estrategiaEEncerramento() {
    Map<String, Object> estrategia = mapa(deployment, "spec", "strategy");
    assertThat(estrategia).containsEntry("type", "RollingUpdate");
    assertThat(mapa(estrategia, "rollingUpdate"))
        .containsEntry("maxSurge", 1)
        .containsEntry("maxUnavailable", 0);
    assertThat(mapa(deployment, "spec", "template", "spec"))
        .containsEntry("terminationGracePeriodSeconds", 600);
  }

  @Test
  @DisplayName("F5-k: emptyDir com limite em /trabalho (3584Mi) e /tmp (128Mi)")
  void volumesDeTrabalho() {
    Map<String, Object> pod = mapa(deployment, "spec", "template", "spec");
    Map<String, String> limitePorVolume = new java.util.HashMap<>();
    for (Object v : lista(pod, "volumes")) {
      Map<String, Object> volume = castMapa(v);
      limitePorVolume.put(
          (String) volume.get("name"), (String) mapa(volume, "emptyDir").get("sizeLimit"));
    }
    Map<String, String> montagens = new java.util.HashMap<>();
    for (Object m : lista(contêiner(), "volumeMounts")) {
      Map<String, Object> montagem = castMapa(m);
      montagens.put((String) montagem.get("mountPath"), (String) montagem.get("name"));
    }
    assertThat(montagens).containsKeys("/trabalho", "/tmp");
    assertThat(limitePorVolume.get(montagens.get("/trabalho"))).isEqualTo("3584Mi");
    assertThat(limitePorVolume.get(montagens.get("/tmp"))).isEqualTo("128Mi");
  }

  @Test
  @DisplayName("F5-l: a heap da JVM fica em 40% da memória do contêiner")
  void memoriaDaJvm() {
    Map<String, Object> opcoes =
        lista(contêiner(), "env").stream()
            .map(ManifestosK8sTest::castMapa)
            .filter(e -> "JAVA_TOOL_OPTIONS".equals(e.get("name")))
            .findFirst()
            .orElseThrow();
    assertThat((String) opcoes.get("value")).contains("-XX:MaxRAMPercentage=40");
  }

  @Test
  @DisplayName("As probes não dependem do S3 nem do SQS: só o actuator")
  void probes() {
    for (String probe : List.of("livenessProbe", "readinessProbe", "startupProbe")) {
      Map<String, Object> http = mapa(contêiner(), probe, "httpGet");
      assertThat((String) http.get("path")).startsWith("/actuator/health/");
    }
    assertThat((String) mapa(contêiner(), "readinessProbe", "httpGet").get("path"))
        .isEqualTo("/actuator/health/readiness");
  }

  @Test
  @DisplayName("F5-n: ScaledObject com min 1, max 4, queueLength 1, scaleOnInFlight e queueURLFromEnv")
  void scaledObject() {
    Map<String, Object> spec = mapa(scaledObject, "spec");
    assertThat(spec)
        .containsEntry("minReplicaCount", 1)
        .containsEntry("maxReplicaCount", 4)
        .containsEntry("pollingInterval", 10);
    assertThat(mapa(spec, "scaleTargetRef")).containsEntry("name", "fiapx-${SERVICO}");
    assertThat(
            mapa(spec, "advanced", "horizontalPodAutoscalerConfig", "behavior", "scaleDown"))
        .containsEntry("stabilizationWindowSeconds", 120);

    List<Object> gatilhos = lista(spec, "triggers");
    assertThat(gatilhos).hasSize(1);
    Map<String, Object> gatilho = castMapa(gatilhos.get(0));
    assertThat(gatilho).containsEntry("type", "aws-sqs-queue");
    assertThat(mapa(gatilho, "authenticationRef")).containsEntry("name", "fiapx-${SERVICO}-aws");
    Map<String, Object> metadados = mapa(gatilho, "metadata");
    assertThat(metadados)
        .containsEntry("queueURLFromEnv", "FIAPX_PROCESSADOR_FILA")
        .containsEntry("queueLength", "1")
        .containsEntry("scaleOnInFlight", "true")
        .doesNotContainKey("queueURL"); // a URL tem o id da conta: nunca literal no manifesto
  }

  @Test
  @DisplayName("A variável que o KEDA lê é a mesma que o app lê para a fila")
  void variavelDaFilaIgualAoApp() throws IOException {
    String propriedades = Files.readString(Path.of("src/main/resources/application.properties"));
    assertThat(propriedades)
        .contains("fiapx.processador.consumidor.fila=${FIAPX_PROCESSADOR_FILA:}");
  }

  @Test
  @DisplayName("F5-n: TriggerAuthentication com podIdentity aws e sem roleArn")
  void triggerAuthentication() {
    Map<String, Object> identidade = mapa(triggerAuthentication, "spec", "podIdentity");
    assertThat(identidade).containsEntry("provider", "aws").doesNotContainKey("roleArn");
    assertThat(mapa(triggerAuthentication, "metadata"))
        .containsEntry("name", "fiapx-${SERVICO}-aws");
  }

  @Test
  @DisplayName("O CD só aplica service, deployment, hpa, scaledobject e ingressroute: não há hpa nem rota")
  void arquivosDoCd() {
    assertThat(Path.of("k8s/hpa.yaml")).doesNotExist();
    assertThat(Path.of("k8s/ingressroute.yaml")).doesNotExist();
    assertThat(Path.of("k8s/service.yaml")).exists();
  }

  // --- utilitários -----------------------------------------------------------------------------

  private static Map<String, Object> contêiner() {
    List<Object> contêineres = lista(mapa(deployment, "spec", "template", "spec"), "containers");
    assertThat(contêineres).hasSize(1);
    return castMapa(contêineres.get(0));
  }

  private static List<Map<String, Object>> carregarDocumentos(String arquivo) throws IOException {
    List<Map<String, Object>> documentos = new ArrayList<>();
    try (Reader leitor = Files.newBufferedReader(Path.of(arquivo))) {
      for (Object documento : new Yaml().loadAll(leitor)) {
        if (documento != null) {
          documentos.add(castMapa(documento));
        }
      }
    }
    return documentos;
  }

  private static Map<String, Object> unico(List<Map<String, Object>> documentos, String kind) {
    List<Map<String, Object>> achados =
        documentos.stream().filter(d -> kind.equals(d.get("kind"))).toList();
    assertThat(achados).as("documentos do tipo %s", kind).hasSize(1);
    return achados.get(0);
  }

  private static Map<String, Object> mapa(Map<String, Object> raiz, String... caminho) {
    Object atual = raiz;
    for (String chave : caminho) {
      atual = castMapa(atual).get(chave);
      assertThat(atual).as("campo %s", chave).isNotNull();
    }
    return castMapa(atual);
  }

  private static List<Object> lista(Map<String, Object> raiz, String chave) {
    Object valor = raiz.get(chave);
    assertThat(valor).as("lista %s", chave).isInstanceOf(List.class);
    @SuppressWarnings("unchecked")
    List<Object> lista = (List<Object>) valor;
    return lista;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> castMapa(Object valor) {
    assertThat(valor).isInstanceOf(Map.class);
    return (Map<String, Object>) valor;
  }
}
