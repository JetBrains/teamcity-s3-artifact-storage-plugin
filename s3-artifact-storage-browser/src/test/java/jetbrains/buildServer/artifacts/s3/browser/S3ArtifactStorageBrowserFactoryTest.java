package jetbrains.buildServer.artifacts.s3.browser;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import jetbrains.buildServer.BaseTestCase;
import jetbrains.buildServer.ExtensionHolder;
import jetbrains.buildServer.artifacts.ArtifactStorageSettings;
import jetbrains.buildServer.artifacts.s3.S3Constants;
import jetbrains.buildServer.artifacts.s3.amazonClient.AmazonS3Provider;
import jetbrains.buildServer.clouds.amazon.connector.utils.parameters.AwsCloudConnectorConstants;
import jetbrains.buildServer.serverSide.SProject;
import jetbrains.buildServer.serverSide.ServerPaths;
import jetbrains.buildServer.serverSide.artifacts.browser.ArtifactStorageBrowser;
import jetbrains.buildServer.serverSide.artifacts.browser.ArtifactStorageBrowserFactory;
import jetbrains.buildServer.util.amazon.AWSCommonParams;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.mockito.Mockito;
import org.testng.annotations.Test;
import software.amazon.awssdk.services.s3.model.S3Exception;

import static org.assertj.core.api.BDDAssertions.then;
import static org.assertj.core.api.BDDAssertions.thenThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Test
public class S3ArtifactStorageBrowserFactoryTest extends BaseTestCase {

  public void identifies_storages_by_endpoint_bucket_and_prefix() throws Exception {
    Map<String, String> main = settings("PROJECT_EXT_1", "bucket", "/teamcity/");
    main.put(ArtifactStorageSettings.TEAMCITY_STORAGE_NAME_KEY, "Main");
    Map<String, String> otherEndpoint = settings("PROJECT_EXT_3", "bucket", "teamcity/");
    otherEndpoint.put(AWSCommonParams.SERVICE_ENDPOINT_PARAM, " https://MinIO:9000/ ");
    Map<String, String> noBucket = settings("PROJECT_EXT_4", "bucket", "teamcity");
    noBucket.remove(S3Constants.S3_BUCKET_NAME);

    ArtifactStorageBrowser mainBrowser = browser(main);
    then(mainBrowser).isNotNull();
    then(mainBrowser.getId()).isEqualTo("s3:bucket/teamcity/");
    then(mainBrowser.getDescription()).isEqualTo("Main (s3://bucket/teamcity/, project _Root)");
    then(browser(settings("PROJECT_EXT_2", "bucket", "teamcity")).getId()).as("the same prefix written differently").isEqualTo(mainBrowser.getId());

    ArtifactStorageBrowser otherEndpointBrowser = browser(otherEndpoint);
    then(otherEndpointBrowser.getId()).isEqualTo("s3:https://minio:9000/bucket/teamcity/");
    then(otherEndpointBrowser.getDescription()).isEqualTo("PROJECT_EXT_3 (s3://bucket/teamcity/ at https://minio:9000, project _Root)");

    then(browser(noBucket)).isNull();
  }

  public void excludes_legacy_temp_credentials_without_aws_connection() throws Exception {
    Map<String, String> legacyTemp = settings("PROJECT_EXT_5", "bucket", "teamcity");
    legacyTemp.put(AWSCommonParams.CREDENTIALS_TYPE_PARAM, AWSCommonParams.TEMP_CREDENTIALS_OPTION);
    then(browser(legacyTemp)).isNull();

    Map<String, String> legacyTempOld = settings("PROJECT_EXT_6", "bucket", "teamcity");
    legacyTempOld.put(AWSCommonParams.CREDENTIALS_TYPE_PARAM_OLD, AWSCommonParams.TEMP_CREDENTIALS_OPTION_OLD);
    then(browser(legacyTempOld)).isNull();

    Map<String, String> withConnection = new HashMap<>(legacyTemp);
    withConnection.put(AwsCloudConnectorConstants.CHOSEN_AWS_CONN_ID_PARAM, "PROJECT_EXT_CONN");
    then(browser(withConnection)).isNotNull();
  }

  public void registrar_registers_factory_for_s3_and_s3_compatible_storages() throws Exception {
    ExtensionHolder extensionHolder = Mockito.mock(ExtensionHolder.class);

    new S3ArtifactStorageBrowserRegistrar(extensionHolder, Mockito.mock(AmazonS3Provider.class), new ServerPaths(createTempDir().getAbsolutePath()));

    Mockito.verify(extensionHolder).registerExtension(
      Mockito.eq(ArtifactStorageBrowserFactory.class),
      Mockito.eq(S3Constants.S3_STORAGE_TYPE),
      Mockito.any(S3ArtifactStorageBrowserFactory.class)
    );
    Mockito.verify(extensionHolder).registerExtension(
      Mockito.eq(ArtifactStorageBrowserFactory.class),
      Mockito.eq(S3Constants.S3_COMPATIBLE_STORAGE_TYPE),
      Mockito.any(S3ArtifactStorageBrowserFactory.class)
    );
  }

  public void start_reports_failed_region_probe_as_io_exception() throws Exception {
    S3Exception probeFailure = (S3Exception) S3Exception.builder().message("Access Denied").build();
    AmazonS3Provider provider = Mockito.mock(AmazonS3Provider.class);
    when(provider.correctRegionAndAcceleration(anyString(), anyMap(), anyString())).thenThrow(new RuntimeException(probeFailure));
    ArtifactStorageBrowser browser = browser(provider, settings("PROJECT_EXT_1", "bucket", "teamcity"));

    thenThrownBy(browser::start)
      .isInstanceOf(IOException.class)
      .hasMessage("s3://bucket: Access Denied")
      .hasCause(probeFailure);
  }

  @NotNull
  private static Map<String, String> settings(@NotNull String featureId, @NotNull String bucket, @NotNull String prefix) {
    Map<String, String> settings = new HashMap<>();
    settings.put(S3Constants.TEAMCITY_STORAGE_TYPE_KEY, S3Constants.S3_STORAGE_TYPE);
    settings.put(ArtifactStorageSettings.STORAGE_FEATURE_ID, featureId);
    settings.put(S3Constants.S3_BUCKET_NAME, bucket);
    settings.put(S3Constants.S3_PATH_PREFIX_SETTING, prefix);
    return settings;
  }

  @Nullable
  private ArtifactStorageBrowser browser(@NotNull Map<String, String> settings) throws Exception {
    return browser(Mockito.mock(AmazonS3Provider.class), settings);
  }

  @Nullable
  private ArtifactStorageBrowser browser(@NotNull AmazonS3Provider provider, @NotNull Map<String, String> settings) throws Exception {
    SProject root = Mockito.mock(SProject.class);
    when(root.getProjectId()).thenReturn("_Root");
    when(root.getExternalId()).thenReturn("_Root");
    return new S3ArtifactStorageBrowserFactory(provider, new ServerPaths(createTempDir().getAbsolutePath()))
      .createBrowser(root, settings);
  }
}
