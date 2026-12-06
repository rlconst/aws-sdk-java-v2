package poc;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sagemaker.SageMakerClient;

/**
 * The client with only sagemaker-core and the model, training and transform families on the classpath. Each in-family
 * call must get as far as the HTTP connection (refused on localhost:1): the client linked, the verifier accepted it with
 * the other families' classes absent, and the request was marshalled. The out-of-family call shows what a missing
 * family does.
 */
class SplitClasspathTest {
    private static final Path RESULTS = Path.of("target", "verify-results.txt");

    private static SageMakerClient client() {
        return SageMakerClient.builder()
            .region(Region.US_EAST_1)
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("AKIDPOCEXAMPLE", "poc-secret")))
            .endpointOverride(URI.create("http://localhost:1"))
            .overrideConfiguration(o -> o.retryStrategy(AwsRetryStrategy.doNotRetry()))
            .build();
    }

    private static void record(String line) throws IOException {
        Files.createDirectories(RESULTS.getParent());
        Files.writeString(RESULTS, line + System.lineSeparator(), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        System.out.println("VERIFY " + line);
    }

    private static void reachesTheConnection(String operation, Executable call) throws IOException {
        SdkClientException e = assertThrows(SdkClientException.class, call, operation);
        record(operation + ": " + e.getClass().getSimpleName() + " (connection) - linked and marshalled");
    }

    @Test
    void operationsOfTheFamiliesOnTheClasspath() throws IOException {
        try (SageMakerClient client = client()) {
            reachesTheConnection("CreateModel", () -> client.createModel(b -> b.modelName("m").executionRoleArn("arn:aws:iam::123456789012:role/r")));
            reachesTheConnection("DescribeModel", () -> client.describeModel(b -> b.modelName("m")));
            reachesTheConnection("ListModels", () -> client.listModels(b -> b.maxResults(1)));
            reachesTheConnection("CreateTrainingJob", () -> client.createTrainingJob(b -> b.trainingJobName("t").roleArn("arn:aws:iam::123456789012:role/r")));
            reachesTheConnection("DescribeTrainingJob", () -> client.describeTrainingJob(b -> b.trainingJobName("t")));
            reachesTheConnection("ListTrainingJobs", () -> client.listTrainingJobs(b -> b.maxResults(1)));
            reachesTheConnection("CreateTransformJob", () -> client.createTransformJob(b -> b.transformJobName("x").modelName("m")));
            reachesTheConnection("DescribeTransformJob", () -> client.describeTransformJob(b -> b.transformJobName("x")));
        }
    }

    /** An operation whose family isn't on the classpath, called by reflection (its request type can't be compiled against). */
    @Test
    void anOperationOfAMissingFamily() throws IOException {
        Throwable thrown = null;
        try (SageMakerClient client = client()) {
            Consumer<Object> nothing = b -> { };
            SageMakerClient.class.getMethod("createCluster", Consumer.class).invoke(client, nothing);
        } catch (java.lang.reflect.InvocationTargetException e) {
            thrown = e.getCause();
        } catch (Throwable t) {
            thrown = t;
        }
        record("CreateCluster (family not on the classpath): " + (thrown == null ? "no error" : thrown.getClass().getName() + ": " + thrown.getMessage()));
        assertInstanceOf(LinkageError.class, thrown, "a missing family's operation fails with a linkage error");
    }
}
