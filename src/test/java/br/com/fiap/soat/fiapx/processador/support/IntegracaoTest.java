package br.com.fiap.soat.fiapx.processador.support;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.localstack.LocalStackContainer;
import org.testcontainers.containers.localstack.LocalStackContainer.Service;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.client.builder.AwsClientBuilder;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Base dos testes de integracao. Os containers sao estaticos e iniciados uma vez por JVM
 * (reaproveitados por todas as classes de teste), para o build ficar abaixo de ~3 min.
 * <p>
 * Todas as subclasses compartilham <b>um</b> contexto Spring: nao declare {@code @SpringBootTest},
 * {@code @Import}, {@code @TestPropertySource} ou {@code @MockitoBean} nelas.
 */
@SpringBootTest
@ActiveProfiles("test")
public abstract class IntegracaoTest {


    /** Ultima tag 4.x (edicao community, sem LOCALSTACK_AUTH_TOKEN). */
    static final LocalStackContainer LOCALSTACK =
            new LocalStackContainer(DockerImageName.parse("localstack/localstack:4.14.0"))
                    .withServices(Service.SNS, Service.SQS, Service.S3);

    protected static final SqsClient SQS;
    protected static final SnsClient SNS;
    protected static final S3Client S3;
    protected static final String BUCKET = "fiapx-processador-teste";
    protected static final Mensageria MENSAGERIA;

    static {
        LOCALSTACK.start();
        SQS = configurar(SqsClient.builder()).build();
        SNS = configurar(SnsClient.builder()).build();
        S3 = configurar(S3Client.builder()).forcePathStyle(true).build();
        S3.createBucket(r -> r.bucket(BUCKET));
        MENSAGERIA = Mensageria.criar();
    }

    @DynamicPropertySource
    static void registrarPropriedades(DynamicPropertyRegistry registry) {
        registry.add("app.aws.endpoint", () -> LOCALSTACK.getEndpoint().toString());
        registry.add("app.aws.region", LOCALSTACK::getRegion);
        registry.add("fiapx.processador.bucket", () -> BUCKET);
        registry.add("app.aws.access-key-id", LOCALSTACK::getAccessKey);
        registry.add("app.aws.secret-access-key", LOCALSTACK::getSecretKey);
        registry.add("app.messaging.dlqs", MENSAGERIA::dlq);
        registry.add("app.messaging.destinos.teste-eventos", MENSAGERIA::topicoEventos);
        registry.add("app.messaging.destinos.processamento-eventos", MENSAGERIA::topicoEventos);
        registry.add("app.messaging.destinos.teste-fila", MENSAGERIA::filaDireta);
        registry.add("app.messaging.destinos.teste-quebrado", MENSAGERIA::topicoInexistente);
    }

    /** Fila criada na hora, para testes que precisam de uma fila so deles. */
    protected static String criarFila(String prefixo) {
        return SQS.createQueue(r -> r.queueName("processador-teste-" + prefixo + "-" + UUID.randomUUID()))
                .queueUrl();
    }

    /** Mensagens visiveis + em voo (recebidas e ainda nao apagadas). */
    protected static int mensagensNaFila(String url) {
        Map<QueueAttributeName, String> atributos = SQS.getQueueAttributes(r -> r.queueUrl(url).attributeNames(
                QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES,
                QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE)).attributes();
        return Integer.parseInt(atributos.get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES))
                + Integer.parseInt(atributos.get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE));
    }

    /** Mensagens recebidas e ainda nao apagadas (esperando o visibility timeout). */
    protected static int mensagensEmVoo(String url) {
        return Integer.parseInt(SQS.getQueueAttributes(r -> r.queueUrl(url)
                        .attributeNames(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE))
                .attributes().get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE));
    }

    /** Recebe (e apaga) as mensagens disponiveis na fila, com os atributos de mensagem. */
    protected static List<Message> receber(String url) {
        List<Message> mensagens = SQS.receiveMessage(r -> r.queueUrl(url)
                .maxNumberOfMessages(10).waitTimeSeconds(1).messageAttributeNames("All")).messages();
        mensagens.forEach(m -> SQS.deleteMessage(r -> r.queueUrl(url).receiptHandle(m.receiptHandle())));
        return mensagens;
    }

    private static <B extends AwsClientBuilder<B, ?>> B configurar(B builder) {
        return builder.endpointOverride(LOCALSTACK.getEndpoint())
                .region(Region.of(LOCALSTACK.getRegion()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(LOCALSTACK.getAccessKey(), LOCALSTACK.getSecretKey())));
    }

    /**
     * Recursos de mensageria do contexto compartilhado. {@code filaAssinante} recebe (raw) o que e publicado em {@code topicoEventos}.
     */
    public record Mensageria(String topicoEventos, String filaAssinante,
                             String filaDireta, String dlq, String topicoInexistente) {

        static Mensageria criar() {
            String filaAssinante = SQS.createQueue(r -> r.queueName("processador-teste-assinante")).queueUrl();
            String filaDireta = SQS.createQueue(r -> r.queueName("processador-teste-fila")).queueUrl();
            String dlq = SQS.createQueue(r -> r.queueName("processador-teste-dlq")).queueUrl();
            String topico = SNS.createTopic(r -> r.name("processador-teste-eventos")).topicArn();
            String arnAssinante = SQS.getQueueAttributes(r -> r.queueUrl(filaAssinante)
                    .attributeNames(QueueAttributeName.QUEUE_ARN)).attributes().get(QueueAttributeName.QUEUE_ARN);
            SNS.subscribe(r -> r.topicArn(topico).protocol("sqs").endpoint(arnAssinante)
                    .attributes(Map.of("RawMessageDelivery", "true")));
            String inexistente = topico.substring(0, topico.lastIndexOf(':') + 1) + "processador-teste-inexistente";
            return new Mensageria(topico, filaAssinante, filaDireta, dlq, inexistente);
        }
    }
}
