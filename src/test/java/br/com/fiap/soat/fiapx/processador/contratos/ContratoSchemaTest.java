package br.com.fiap.soat.fiapx.processador.contratos;

import br.com.fiap.soat.fiapx.processador.application.mensageria.MensagemEnvelope;
import br.com.fiap.soat.fiapx.processador.application.mensageria.MensagemFactory;
import br.com.fiap.soat.fiapx.processador.config.observability.Mdc;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.slf4j.MDC;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Contratos copiados do fiapx-arquitetura por {@code scripts/sincronizar-contratos.sh}:
 * <ul>
 *   <li>todo {@code *.schema.json} é um JSON Schema 2020-12 válido;</li>
 *   <li>todo exemplo valida contra o schema do seu tipo (que inclui o envelope);</li>
 *   <li>todo exemplo de {@code exemplos/invalidos/} é recusado;</li>
 *   <li>o envelope gerado pela {@link MensagemFactory} respeita o contrato.</li>
 * </ul>
 */
class ContratoSchemaTest {

    private static final String META_SCHEMA = "https://json-schema.org/draft/2020-12/schema";
    private static final PathMatchingResourcePatternResolver RESOLVER = new PathMatchingResourcePatternResolver();
    private static final ObjectMapper MAPPER = Jackson2ObjectMapperBuilder.json().build();

    /** Schemas pelo {@code $id}, para as referências entre eles serem resolvidas sem rede. */
    private static final Map<String, String> POR_ID = recursos("classpath*:contratos/*.schema.json")
            .map(ContratoSchemaTest::ler)
            .collect(Collectors.toMap(ContratoSchemaTest::id, Function.identity()));

    private static final SchemaRegistry REGISTRY = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
            builder -> builder
                    .schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build())
                    .schemas(POR_ID));

    @AfterEach
    void limparMdc() {
        MDC.clear();
    }

    @TestFactory
    Stream<DynamicTest> todoSchemaEValidoNo2020_12() {
        Schema metaSchema = REGISTRY.getSchema(SchemaLocation.of(META_SCHEMA));
        return naoVazio("classpath*:contratos/*.schema.json").map(schema -> DynamicTest.dynamicTest(
                schema.getFilename(), () -> {
                    String conteudo = ler(schema);
                    assertThat(MAPPER.readTree(conteudo).path("$schema").asText()).isEqualTo(META_SCHEMA);
                    assertThat(metaSchema.validate(conteudo, InputFormat.JSON)).isEmpty();
                }));
    }

    @TestFactory
    Stream<DynamicTest> todoExemploEValido() {
        return naoVazio("classpath*:contratos/exemplos/*.json").map(exemplo -> DynamicTest.dynamicTest(
                exemplo.getFilename(), () ->
                        assertThat(validar(schemaDoExemplo(exemplo), ler(exemplo))).isEmpty()));
    }

    @TestFactory
    Stream<DynamicTest> todoExemploInvalidoERecusado() {
        return naoVazio("classpath*:contratos/exemplos/invalidos/*.json").map(exemplo -> DynamicTest.dynamicTest(
                exemplo.getFilename(), () ->
                        assertThat(validar(schemaDoExemplo(exemplo), ler(exemplo))).isNotEmpty()));
    }

    @Test
    void envelopeGeradoPelaFactoryRespeitaOContrato() throws Exception {
        MDC.put(Mdc.CORRELATION_ID, "corr-123");
        MDC.put(Mdc.MESSAGE_ID, UUID.randomUUID().toString());
        MensagemEnvelope completo = factory().criar("TesteContrato", 1, UUID.randomUUID(), Map.of("campo", 1));

        assertThat(validar("envelope", MAPPER.writeValueAsString(completo))).isEmpty();
    }

    @Test
    void envelopeSemOsOpcionaisRespeitaOContrato() throws Exception {
        String json = MAPPER.writeValueAsString(factory().criar("TesteContrato", 1, Map.of()));

        assertThat(MAPPER.readTree(json).has("videoId")).isFalse();
        assertThat(MAPPER.readTree(json).has("causationId")).isFalse();
        assertThat(validar("envelope", json)).isEmpty();
    }

    @Test
    void envelopeComCampoDesconhecidoOuSemObrigatorioEInvalido() {
        ObjectNode valido = MAPPER.valueToTree(factory().criar("TesteContrato", 1, Map.of()));

        assertThat(validar("envelope", valido.deepCopy().put("extra", 1).toString())).isNotEmpty();
        ObjectNode semProducer = valido.deepCopy();
        semProducer.remove("producer");
        assertThat(validar("envelope", semProducer.toString())).isNotEmpty();
        assertThat(validar("envelope", valido.deepCopy().put("messageId", "nao-e-uuid").toString())).isNotEmpty();
    }

    private static MensagemFactory factory() {
        return new MensagemFactory(MAPPER, Clock.systemUTC(), "fiapx-processador");
    }

    /** {@code VideoFalhou.v1[.motivo].json} usa {@code VideoFalhou.v1.schema.json}; sem versão, {@code <Nome>.schema.json}. */
    private static String schemaDoExemplo(Resource exemplo) {
        String[] partes = exemplo.getFilename().split("\\.");
        return partes[1].matches("v\\d+") ? partes[0] + "." + partes[1] : partes[0];
    }

    private static List<Error> validar(String schema, String json) {
        String conteudo = ler(RESOLVER.getResource("classpath:contratos/" + schema + ".schema.json"));
        return REGISTRY.getSchema(SchemaLocation.of(id(conteudo))).validate(json, InputFormat.JSON);
    }

    private static String id(String schema) {
        try {
            return MAPPER.readTree(schema).path("$id").asText();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Falha se a pasta estiver vazia: sem isso, contrato não sincronizado passaria em silêncio. */
    private static Stream<Resource> naoVazio(String padrao) {
        List<Resource> encontrados = recursos(padrao).toList();
        assertThat(encontrados).as(padrao + " (rode scripts/sincronizar-contratos.sh)").isNotEmpty();
        return encontrados.stream();
    }

    private static Stream<Resource> recursos(String padrao) {
        try {
            return Arrays.stream(RESOLVER.getResources(padrao));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String ler(Resource recurso) {
        try {
            return recurso.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
