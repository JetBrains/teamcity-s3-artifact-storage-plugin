package jetbrains.buildServer.artifacts.s3.browser;

import java.io.IOException;
import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import jetbrains.buildServer.BaseTestCase;
import jetbrains.buildServer.artifacts.ArtifactStorageSettings;
import jetbrains.buildServer.artifacts.s3.S3Constants;
import jetbrains.buildServer.artifacts.s3.amazonClient.impl.AmazonS3ProviderImpl;
import jetbrains.buildServer.log.Loggers;
import jetbrains.buildServer.serverSide.ProjectManager;
import jetbrains.buildServer.serverSide.SProject;
import jetbrains.buildServer.serverSide.SecurityContextEx;
import jetbrains.buildServer.serverSide.ServerPaths;
import jetbrains.buildServer.serverSide.artifacts.browser.ArtifactStorageBrowser;
import jetbrains.buildServer.serverSide.artifacts.browser.PathStats;
import jetbrains.buildServer.serverSide.connections.credentials.ProjectConnectionCredentialsManager;
import jetbrains.buildServer.util.amazon.AWSCommonParams;
import org.jetbrains.annotations.NotNull;
import org.mockito.Mockito;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.localstack.LocalStackContainer;
import org.testcontainers.utility.DockerImageName;
import org.testng.SkipException;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;

import static org.assertj.core.api.BDDAssertions.then;
import static org.assertj.core.api.BDDAssertions.thenThrownBy;
import static org.mockito.Mockito.when;

@Test(groups = "testcontainers")
public class S3ArtifactStorageBrowserTest extends BaseTestCase {
  private static final int DOCKER_CONNECTION_TIMEOUT_SECONDS = 15;
  private static final String BUCKET = "orphans";
  private static final DockerImageName LOCALSTACK_IMAGE = DockerImageName.parse("localstack/localstack:0.11.3");

  private final ExecutorService myExecutor = Executors.newSingleThreadExecutor();
  private LocalStackContainer myLocalStack;

  @Override
  @BeforeClass(alwaysRun = true)
  protected void setUpClass() throws Exception {
    super.setUpClass();
    // Testcontainers have no socket ping timeout, so the client creation is cancelled through the future
    Future<Boolean> dockerAvailable = myExecutor.submit(() -> DockerClientFactory.instance().isDockerAvailable());
    try {
      if (dockerAvailable.get(DOCKER_CONNECTION_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
        myLocalStack = new LocalStackContainer(LOCALSTACK_IMAGE).withServices(LocalStackContainer.Service.S3);
        myLocalStack.start();
      }
    } catch (TimeoutException e) {
      dockerAvailable.cancel(true);
      Loggers.TEST.info("Testcontainers initialization timeout waiting on docker client");
    } catch (ExecutionException e) {
      Loggers.TEST.infoAndDebugDetails("Testcontainers initialization failed with exception", e.getCause());
    }
  }

  @Override
  @BeforeMethod(alwaysRun = true)
  public void setUp() throws Exception {
    super.setUp();
    if (myLocalStack == null || !myLocalStack.isRunning()) {
      throw new SkipException("LocalStack container failed to initialize, skipping testcontainers tests");
    }
  }

  @AfterClass(alwaysRun = true)
  public void afterClass() {
    myExecutor.shutdown();
    if (myLocalStack != null) {
      myLocalStack.close();
    }
  }

  public void lists_measures_and_deletes_build_folders_under_the_prefix() throws Exception {
    S3Client s3 = S3Client.builder()
                          .endpointOverride(endpoint())
                          .region(Region.of(myLocalStack.getRegion()))
                          .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(myLocalStack.getAccessKey(), myLocalStack.getSecretKey())))
                          .serviceConfiguration(S3Configuration.builder().chunkedEncodingEnabled(false).build())
                          .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                          .build();
    s3.createBucket(b -> b.bucket(BUCKET));
    put(s3, "teamcity/Project/BuildType/1/a.txt", 10);
    put(s3, "teamcity/Project/BuildType/1/dir/b.txt", 20);
    put(s3, "teamcity/Project/BuildType/2/c.txt", 5);
    for (int i = 0; i < 1001; i++) {
      put(s3, "teamcity/Project/BuildType/2/many/" + i, 1);
    }
    put(s3, "teamcity/Project/Other/3/d.txt", 1);
    put(s3, "outside/Project/BuildType/1/e.txt", 1);

    ArtifactStorageBrowser.Session session = browser().start();
    try {
      then(list(session, "")).containsExactly("Project");
      then(list(session, "Project")).containsExactlyInAnyOrder("BuildType", "Other");
      then(list(session, "Project/BuildType")).containsExactlyInAnyOrder("1", "2");

      then(stats(session.measure("Project/BuildType/1"))).containsExactly(2L, 30L);
      then(stats(session.measure("Project/BuildType/9"))).as("a missing folder").containsExactly(0L, 0L);

      then(stats(session.delete("Project/BuildType/2"))).as("more objects than one delete request takes").containsExactly(1002L, 1006L);
      then(stats(session.measure("Project/BuildType/2"))).containsExactly(0L, 0L);
      then(stats(session.measure("Project/BuildType/1"))).containsExactly(2L, 30L);
    } finally {
      session.close();
    }
    thenThrownBy(() -> session.measure("Project/BuildType/1")).as("close shuts the client down").isInstanceOf(IOException.class);
    then(s3.listObjectsV2(b -> b.bucket(BUCKET).prefix("outside/")).keyCount()).isEqualTo(1);
  }

  @NotNull
  private ArtifactStorageBrowser browser() throws Exception {
    Map<String, String> settings = new HashMap<>();
    settings.put(S3Constants.TEAMCITY_STORAGE_TYPE_KEY, S3Constants.S3_COMPATIBLE_STORAGE_TYPE);
    settings.put(ArtifactStorageSettings.STORAGE_FEATURE_ID, "PROJECT_EXT_1");
    settings.put(S3Constants.S3_BUCKET_NAME, BUCKET);
    settings.put(S3Constants.S3_PATH_PREFIX_SETTING, "teamcity");
    settings.put(AWSCommonParams.SERVICE_ENDPOINT_PARAM, endpoint().toString());
    settings.put("aws.region.name", myLocalStack.getRegion());
    settings.put("aws.environment", "custom");
    settings.put("aws.credentials.type", "aws.access.keys");
    settings.put("aws.access.key.id", myLocalStack.getAccessKey());
    settings.put("secure:aws.secret.access.key", myLocalStack.getSecretKey());

    SProject root = Mockito.mock(SProject.class);
    when(root.getProjectId()).thenReturn("_Root");
    when(root.getExternalId()).thenReturn("_Root");
    ProjectManager projectManager = Mockito.mock(ProjectManager.class);
    when(projectManager.findProjectById("_Root")).thenReturn(root);

    AmazonS3ProviderImpl amazonS3Provider = new AmazonS3ProviderImpl(
      projectManager,
      Mockito.mock(ProjectConnectionCredentialsManager.class),
      Mockito.mock(SecurityContextEx.class)
    );
    ArtifactStorageBrowser browser = new S3ArtifactStorageBrowserFactory(amazonS3Provider, new ServerPaths(createTempDir().getAbsolutePath()))
      .createBrowser(root, settings);
    then(browser).isNotNull();
    return browser;
  }

  @NotNull
  private URI endpoint() {
    return myLocalStack.getEndpointOverride(LocalStackContainer.Service.S3);
  }

  private static void put(@NotNull S3Client s3, @NotNull String key, int sizeBytes) {
    s3.putObject(b -> b.bucket(BUCKET).key(key), RequestBody.fromBytes(new byte[sizeBytes]));
  }

  @NotNull
  private static List<String> list(@NotNull ArtifactStorageBrowser.Session session, @NotNull String path) throws Exception {
    List<String> names = new ArrayList<>();
    session.listSubpaths(path, names::addAll);
    return names;
  }

  @NotNull
  private static List<Long> stats(@NotNull PathStats stats) {
    return Arrays.asList(stats.getFiles(), stats.getSizeBytes());
  }
}
