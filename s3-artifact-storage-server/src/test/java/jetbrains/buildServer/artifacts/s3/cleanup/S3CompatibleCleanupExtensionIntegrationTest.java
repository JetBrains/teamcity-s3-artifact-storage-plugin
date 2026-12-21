package jetbrains.buildServer.artifacts.s3.cleanup;

import java.net.URI;
import java.nio.file.Paths;
import jetbrains.buildServer.BaseTestCase;
import jetbrains.buildServer.artifacts.ArtifactData;
import jetbrains.buildServer.artifacts.ArtifactDataInstance;
import jetbrains.buildServer.artifacts.ArtifactListData;
import jetbrains.buildServer.artifacts.ServerArtifactStorageSettingsProvider;
import jetbrains.buildServer.artifacts.s3.S3Constants;
import jetbrains.buildServer.artifacts.s3.amazonClient.AmazonS3Provider;
import jetbrains.buildServer.artifacts.s3.amazonClient.impl.AmazonS3ProviderImpl;
import jetbrains.buildServer.log.Loggers;
import jetbrains.buildServer.serverSide.*;
import jetbrains.buildServer.serverSide.artifacts.ServerArtifactHelper;
import jetbrains.buildServer.serverSide.cleanup.BuildCleanupContext;
import jetbrains.buildServer.serverSide.cleanup.BuildCleanupContextEx;
import jetbrains.buildServer.serverSide.connections.credentials.ProjectConnectionCredentialsManager;
import jetbrains.buildServer.serverSide.impl.FinishedBuildEx;
import jetbrains.buildServer.serverSide.impl.cleanup.CleanupProcessStateEx;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jmock.Mock;
import org.jmock.core.Constraint;
import org.jmock.core.Invocation;
import org.jmock.core.stub.CustomStub;
import org.jmock.core.stub.DefaultResultStub;
import org.mockito.Mockito;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.localstack.LocalStackContainer;
import org.testcontainers.shaded.org.apache.commons.lang3.BooleanUtils;
import org.testcontainers.utility.DockerImageName;
import org.testng.SkipException;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Ignore;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.defaultsmode.DefaultsMode;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;

import static jetbrains.buildServer.artifacts.ArtifactStorageSettings.TEAMCITY_STORAGE_TYPE_KEY;
import static jetbrains.buildServer.artifacts.s3.S3Constants.S3_COMPATIBLE_STORAGE_TYPE;
import static org.testcontainers.containers.localstack.LocalStackContainer.Service.S3;

@Test(groups = "testcontainers")
public class S3CompatibleCleanupExtensionIntegrationTest extends BaseTestCase {
  private static final int DOCKER_CONNECTION_TIMEOUT_SECONDS = 15;
  @NotNull
  public static final String BUCKET_NAME = "foo";
  @NotNull
  public static final DockerImageName LOCALSTACK_IMAGE = DockerImageName.parse("localstack/localstack:0.11.3");
  @NotNull
  public static final ScheduledThreadPoolExecutor SCHEDULED_EXECUTOR = new ScheduledThreadPoolExecutor(4);
  @NotNull
  public static final ExecutorService SINGLE_THREAD_EXECUTOR = Executors.newSingleThreadExecutor();
  private LocalStackContainer myLocalStack;

  @Override
  @BeforeClass
  protected void setUpClass() throws Exception {
    super.setUpClass();
    // Testcontainers don't have setting for socket ping timeout.
    // Thus, the only way to not wait for the default timeout on local socket connection is to forcibly cancel the whole client creation via the future
    final Future<Boolean> future = SINGLE_THREAD_EXECUTOR.submit(S3CompatibleCleanupExtensionIntegrationTest::isDockerAvailable);
    try {
      if (BooleanUtils.isTrue(future.get(DOCKER_CONNECTION_TIMEOUT_SECONDS, TimeUnit.SECONDS))) {
        myLocalStack = new LocalStackContainer(LOCALSTACK_IMAGE).withServices(S3);
        myLocalStack.start();
      }
    } catch (TimeoutException e) {
      future.cancel(true);
      Loggers.TEST.info("Testcontainers initialization timeout waiting on docker client");
    } catch (ExecutionException e) {
      Loggers.TEST.infoAndDebugDetails("Testcontainers initialization failed with exception", e.getCause());
    }
  }

  @Override
  @BeforeMethod
  public void setUp() throws Exception {
    super.setUp();
    if (myLocalStack == null || !myLocalStack.isRunning()) {
      Loggers.TEST.info("LocalStack container failed to initialize, skipping testcontainers tests");
      throw new SkipException("LocalStack container failed to initialize, skipping testcontainers tests");
    }
  }

  private static boolean isDockerAvailable() {
    try {
      return DockerClientFactory.instance().isDockerAvailable();
    } catch (IllegalStateException e) {
      return false;
    } catch (Throwable err) {
      Loggers.TEST.error(err);
      return false;
    }
  }


  @AfterClass
  public void afterClass() {
    SCHEDULED_EXECUTOR.shutdown();
    SINGLE_THREAD_EXECUTOR.shutdown();
    if (myLocalStack != null) {
      myLocalStack.close();
    }
  }

  @Test
  public void deletesArtifactsFromS3WithPartitionedContext() {
    AwsCredentialsProvider credentialsProvider = StaticCredentialsProvider.create(
      AwsBasicCredentials.create(myLocalStack.getAccessKey(), myLocalStack.getSecretKey())
    );
    URI endpoint = myLocalStack.getEndpointOverride(LocalStackContainer.Service.S3);
    String region = myLocalStack.getRegion();

    Map<String, String> storageSettings = getStorageSettings(credentialsProvider, endpoint.toString(), region);

    String expectedContents = "content";

    Map<Long, ArtifactData> buildArtifacts = new HashMap<>();
    buildArtifacts.put(1L, ArtifactDataInstance.create("b1-art", expectedContents.length()));
    buildArtifacts.put(2L, ArtifactDataInstance.create("b2-art", expectedContents.length()));
    buildArtifacts.put(3L, ArtifactDataInstance.create("b3-art", expectedContents.length()));

    S3CleanupExtension cleanupExtension = getCleanupExtension(storageSettings, buildArtifacts);

    S3Client s3 = getS3Client(credentialsProvider, endpoint, region);

    s3.createBucket(b -> b.bucket(BUCKET_NAME));
    for (Map.Entry<Long, ArtifactData> artifactsEntry : buildArtifacts.entrySet()) {
      final String path = artifactsEntry.getValue().getPath();
      s3.putObject(b -> b.bucket(BUCKET_NAME).key(path), RequestBody.fromString(expectedContents));
    }

    final Map<String, Object> contextDataStorage = new ConcurrentHashMap<>();

    cleanupExtension.prepareBuildsData((BuildCleanupContext)getContextMock(Arrays.asList(1L, 2L, 3L), contextDataStorage).proxy());

    cleanupExtension.cleanupBuildsData((BuildCleanupContext)getContextMock(Arrays.asList(1L), contextDataStorage).proxy());
    cleanupExtension.cleanupBuildsData((BuildCleanupContext)getContextMock(Arrays.asList(2L, 3L), contextDataStorage).proxy());

    for (Map.Entry<Long, ArtifactData> artifactsEntry : buildArtifacts.entrySet()) {
      assertFalse(objectExists(s3, BUCKET_NAME, artifactsEntry.getValue().getPath()));
    }

    deleteBucketIfExists(s3, BUCKET_NAME);
  }

  @Test
  @Ignore
  public void deletesArtifactsFromS3WithRetry() {
    AwsCredentialsProvider credentialsProvider = StaticCredentialsProvider.create(
      AwsBasicCredentials.create(myLocalStack.getAccessKey(), myLocalStack.getSecretKey())
    );
    URI endpoint = myLocalStack.getEndpointOverride(LocalStackContainer.Service.S3);
    String region = myLocalStack.getRegion();

    Map<String, String> storageSettings = getStorageSettings(credentialsProvider, endpoint.toString(), region);
    storageSettings.put("teamcity.internal.storage.s3.upload.retryDelayMs", "500");
    storageSettings.put("teamcity.internal.storage.s3.upload.numberOfRetries", "50");

    String artifactPath = "bar";
    String expectedContents = "baz";

    ArtifactDataInstance artifact = ArtifactDataInstance.create(artifactPath, expectedContents.length());
    S3CleanupExtension cleanupExtension = getCleanupExtension(storageSettings, Collections.singletonMap(1L, artifact));

    S3Client s3 = getS3Client(credentialsProvider, endpoint, region);

    final AtomicBoolean listenerCalled = new AtomicBoolean(false);
    cleanupExtension.registerListener(new AbstractCleanupListener() {
      @Override
      public void onError(Exception exception, boolean isRecoverable) {
        if (exception instanceof S3Exception && isRecoverable) {
          listenerCalled.set(true);
          s3.createBucket(b -> b.bucket(BUCKET_NAME));
          s3.putObject(b -> b.bucket(BUCKET_NAME).key(artifactPath), RequestBody.fromString(expectedContents));
        }
      }
    });

    Mock contextMock = getContextMock(Collections.singletonList(1L), null);
    contextMock.stubs().method("onBuildCleanupError").will(throwException(new RuntimeException("Build cleanup error")));
    BuildCleanupContext context = (BuildCleanupContext)contextMock.proxy();

    cleanupExtension.prepareBuildsData(context);
    cleanupExtension.cleanupBuildsData(context);

    assertFalse(objectExists(s3, BUCKET_NAME, artifactPath));
    assertTrue(listenerCalled.get());

    deleteBucketIfExists(s3, BUCKET_NAME);
  }


  @Test
  @Ignore
  public void failsBecauseRetryDoesntHaveEnoughTime() {
    if (myTestLogger != null) {
      myTestLogger.doNotFailOnErrorMessages();
    }
    AwsCredentialsProvider credentialsProvider = StaticCredentialsProvider.create(
      AwsBasicCredentials.create(myLocalStack.getAccessKey(), myLocalStack.getSecretKey())
    );
    URI endpoint = myLocalStack.getEndpointOverride(LocalStackContainer.Service.S3);
    String region = myLocalStack.getRegion();

    Map<String, String> storageSettings = getStorageSettings(credentialsProvider, endpoint.toString(), region);
    storageSettings.put("teamcity.internal.storage.s3.upload.retryDelayMs", "200");
    storageSettings.put("teamcity.internal.storage.s3.upload.numberOfRetries", "5");

    String artifactPath = "bar";
    String expectedContents = "baz";

    ArtifactDataInstance artifact = ArtifactDataInstance.create(artifactPath, expectedContents.length());
    S3CleanupExtension cleanupExtension = getCleanupExtension(storageSettings, Collections.singletonMap(1L, artifact));

    AtomicInteger tryCount = new AtomicInteger(0);

    cleanupExtension.registerListener(new AbstractCleanupListener() {
      @Override
      public void onError(Exception exception, boolean isRecoverable) {
        if (exception instanceof S3Exception && isRecoverable) {
          tryCount.incrementAndGet();
        }
      }
    });

    Mock contextMock = getContextMock(Collections.singletonList(1L), null);
    contextMock.stubs().method("onBuildCleanupError");

    BuildCleanupContext context = (BuildCleanupContext)contextMock.proxy();

    cleanupExtension.prepareBuildsData(context);
    cleanupExtension.cleanupBuildsData(context);
    assertEquals("Should try deleting object for 6 times", 6, tryCount.get());
  }

  @NotNull
  private HashMap<String, String> getStorageSettings(AwsCredentialsProvider credentialsProvider, String endpoint, String region) {
    HashMap<String, String> storageSettings = new HashMap<>();
    storageSettings.put(TEAMCITY_STORAGE_TYPE_KEY, S3_COMPATIBLE_STORAGE_TYPE);
    storageSettings.put("aws.region.name", region);
    storageSettings.put("secure:aws.secret.access.key", credentialsProvider.resolveCredentials().secretAccessKey());
    storageSettings.put("aws.access.key.id", credentialsProvider.resolveCredentials().accessKeyId());
    storageSettings.put("aws.credentials.type", "aws.access.keys");
    storageSettings.put("storage.s3.bucket.name", BUCKET_NAME);
    storageSettings.put("aws.environment", "custom");
    storageSettings.put("aws.service.endpoint", endpoint);
    return storageSettings;
  }

  private S3Client getS3Client(AwsCredentialsProvider credentialsProvider, URI endpoint, String region) {
    return S3Client.builder()
                   .defaultsMode(DefaultsMode.STANDARD)
                   .endpointOverride(endpoint)
                   .region(Region.of(region))
                   .credentialsProvider(credentialsProvider)
                   .build();
  }

  @NotNull
  private Mock getContextMock(@NotNull List<Long> buildIds, @Nullable Map<String, Object> contextDataStorage) {
    Mock cleanupState = mock(CleanupProcessStateEx.class);

    List<FinishedBuildEx> builds = buildIds.stream()
                                           .map(buildId -> {
                                             Mock build = mock(FinishedBuildEx.class);
                                             Mock buildPromotion = mock(BuildPromotionEx.class);
                                             buildPromotion.stubs().method("getProjectPathIds").will(returnValue(Arrays.asList("_Root", "projectId")));
                                             build.stubs().method("getBuildNumber").will(returnValue(String.valueOf(buildId)));
                                             build.stubs().method("getBuildId").will(returnValue((long)buildId));
                                             build.stubs().method("getBuildTypeExternalId").will(returnValue("id"));
                                             build.stubs().method("getProjectId").will(returnValue("projectId"));
                                             build.stubs().method("getBuildPromotion").will(returnValue(buildPromotion.proxy()));
                                             return (FinishedBuildEx)build.proxy();
                                           })
                                           .collect(Collectors.toList());
    List<Long> buildIdsCopy = new ArrayList<>(buildIds);

    final Map<String, Object> extensionDataMap = contextDataStorage != null ? contextDataStorage : new ConcurrentHashMap<>();
    Mock context = mock(BuildCleanupContextEx.class);

    context.stubs().method("getBuilds").will(returnValue(Collections.unmodifiableList(builds)));
    context.stubs().method("getBuildIds").will(returnValue(Collections.unmodifiableList(buildIdsCopy)));
    context.stubs().method("getCleanupLevel").will(returnValue(CleanupLevel.EVERYTHING));
    context.stubs().method("getExtensionData").will(new CustomStub("getExtensionData mock implementation") {
      @Override
      public Object invoke(Invocation invocation) {
        String key = (String)invocation.parameterValues.get(0);
        return extensionDataMap.get(key);
      }
    });
    context.stubs().method("setExtensionData").will(new CustomStub("setExtensionData mock implementation") {
      @Override
      public Object invoke(Invocation invocation) {
        String key = (String)invocation.parameterValues.get(0);
        Object data = invocation.parameterValues.get(1);
        extensionDataMap.put(key, data);
        return null;
      }
    });

    cleanupState.setDefaultStub(new DefaultResultStub());
    context.stubs().method("getCleanupState").will(returnValue(cleanupState.proxy()));
    return context;
  }

  @NotNull
  private S3CleanupExtension getCleanupExtension(Map<String, String> storageSettings, Map<Long, ArtifactData> buildArtifactsMap) {
    Mock artifactHelper = mock(ServerArtifactHelper.class);

    for (Map.Entry<Long, ArtifactData> buildArtifactsMapEntry : buildArtifactsMap.entrySet()) {
      artifactHelper.stubs()
                    .method("getArtifactList")
                    .with(new Constraint() {
                      @Override
                      public boolean eval(final Object o) {
                        return o instanceof FinishedBuildEx && ((FinishedBuildEx) o).getBuildId() == buildArtifactsMapEntry.getKey();
                      }

                      @Override
                      public StringBuffer describeTo(final StringBuffer buffer) {
                        return buffer.append("Should be build with id ").append(buildArtifactsMapEntry.getKey());
                      }
                    })
                    .will(returnValue(getArtifactListData(buildArtifactsMapEntry.getValue())));
    }
    artifactHelper.stubs().method("removeFromArtifactList");

    Mock settingsProvider = mock(ServerArtifactStorageSettingsProvider.class);

    settingsProvider.stubs().method("getStorageSettings").will(returnValue(storageSettings));

    ServerPaths serverPaths = new ServerPaths("./target");

    Mock projectManager = mock(ProjectManager.class);
    Mock project = mock(SProject.class);
    project.stubs().method("getProjectId").will(returnValue("projectId"));
    project.stubs().method("getParameters").will(returnValue(Collections.emptyMap()));
    projectManager.stubs().method("findProjectById").will(returnValue(project.proxy()));

    Mock projectConnectionCredentialsManager = mock(ProjectConnectionCredentialsManager.class);
    AmazonS3Provider amazonS3Provider = new AmazonS3ProviderImpl((ProjectManager)projectManager.proxy(),
                                                                 (ProjectConnectionCredentialsManager)projectConnectionCredentialsManager.proxy(),
                                                                 createSecurityContextMock());

    return new S3CleanupExtension((ServerArtifactHelper)artifactHelper.proxy(), (ServerArtifactStorageSettingsProvider)settingsProvider.proxy(), serverPaths,
                                  (ProjectManager)projectManager.proxy(), amazonS3Provider);
  }

  private static @NotNull SecurityContextEx createSecurityContextMock() {
    SecurityContextEx securityContext = Mockito.mock(SecurityContextEx.class);
    Mockito.when(securityContext.runAsSystemUnchecked(Mockito.<SecurityContextEx.RunAsActionWithResult<?>>any()))
           .then(invocation -> invocation.<SecurityContextEx.RunAsActionWithResult<?>>getArgument(0).run());
    return securityContext;
  }

  @NotNull
  private ArtifactListData getArtifactListData(ArtifactData... artifacts) {
    HashMap<String, String> props = new HashMap<>();
    props.put(S3Constants.S3_PATH_PREFIX_ATTR, "");

    return new ArtifactListData() {
      @NotNull
      @Override
      public List<ArtifactData> getArtifactList() {
        return Arrays.asList(artifacts);
      }

      @NotNull
      @Override
      public Map<String, String> getCommonProperties() {
        return props;
      }

      @NotNull
      @Override
      public String getStorageSettingsId() {
        return "";
      }
    };
  }

  private static boolean objectExists(S3Client s3, String bucket, String key) {
    try {
      s3.headObject(b -> b.bucket(bucket).key(key));
      return true;
    } catch (S3Exception e) {
      if (e.statusCode() == 404) return false;
      if (e.statusCode() == 403) return true; // exists but access denied
      throw e;
    }
  }

  private static void deleteBucketIfExists(S3Client s3, String bucket) {
    try {
      s3.headBucket(b -> b.bucket(bucket));
      s3.deleteBucket(b -> b.bucket(BUCKET_NAME));
    } catch (S3Exception e) {
      throw e;
    }
  }

}
