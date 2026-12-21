package jetbrains.buildServer.artifacts.s3.browser;

import java.util.HashMap;
import java.util.Map;
import jetbrains.buildServer.ExtensionHolder;
import jetbrains.buildServer.artifacts.ArtifactStorageSettings;
import jetbrains.buildServer.artifacts.s3.S3Constants;
import jetbrains.buildServer.artifacts.s3.S3Util;
import jetbrains.buildServer.artifacts.s3.amazonClient.AmazonS3Provider;
import jetbrains.buildServer.artifacts.s3.util.ParamUtil;
import jetbrains.buildServer.serverSide.SProject;
import jetbrains.buildServer.serverSide.ServerPaths;
import jetbrains.buildServer.serverSide.artifacts.browser.ArtifactStorageBrowser;
import jetbrains.buildServer.serverSide.artifacts.browser.ArtifactStorageBrowserFactory;
import jetbrains.buildServer.util.StringUtil;
import jetbrains.buildServer.util.amazon.AWSCommonParams;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Browses S3 and S3-compatible artifact storages; storages with the same endpoint, bucket and prefix get the same id.
 * @since 2027.1
 */
public class S3ArtifactStorageBrowserFactory implements ArtifactStorageBrowserFactory {
  @NotNull
  private final AmazonS3Provider myAmazonS3Provider;
  @NotNull
  private final ServerPaths myServerPaths;

  public S3ArtifactStorageBrowserFactory(@NotNull AmazonS3Provider amazonS3Provider, @NotNull ServerPaths serverPaths) {
    myAmazonS3Provider = amazonS3Provider;
    myServerPaths = serverPaths;
  }

  /**
   * Called reflectively by S3ArtifactStorageBrowserRegistrar, which must not link this class on TeamCity without the storage browser API.
   */
  public static void register(@NotNull ExtensionHolder extensionHolder, @NotNull AmazonS3Provider amazonS3Provider, @NotNull ServerPaths serverPaths) {
    S3ArtifactStorageBrowserFactory factory = new S3ArtifactStorageBrowserFactory(amazonS3Provider, serverPaths);
    extensionHolder.registerExtension(ArtifactStorageBrowserFactory.class, S3Constants.S3_STORAGE_TYPE, factory);
    extensionHolder.registerExtension(ArtifactStorageBrowserFactory.class, S3Constants.S3_COMPATIBLE_STORAGE_TYPE, factory);
  }

  @Nullable
  @Override
  public ArtifactStorageBrowser createBrowser(@NotNull SProject project, @NotNull Map<String, String> settings) {
    if (!jetbrains.buildServer.clouds.amazon.connector.utils.parameters.ParamUtil.withAwsConnectionId(settings)) {
      String credentialsType = AWSCommonParams.getCredentialsType(settings);
      // Legacy unsupported option
      if (AWSCommonParams.TEMP_CREDENTIALS_OPTION.equals(credentialsType) || AWSCommonParams.TEMP_CREDENTIALS_OPTION_OLD.equals(credentialsType)) {
        return null;
      }
    }
    String bucket = S3Util.getBucketName(settings);
    if (StringUtil.isEmptyOrSpaces(bucket)) {
      return null;
    }
    String prefix = normalizePrefix(settings.get(S3Constants.S3_PATH_PREFIX_SETTING));
    String endpoint = normalizeEndpoint(settings.get(AWSCommonParams.SERVICE_ENDPOINT_PARAM));
    String id = String.format("s3:%s%s/%s", endpoint.isEmpty() ? "" : endpoint + "/", bucket, prefix);

    String name = settings.get(ArtifactStorageSettings.TEAMCITY_STORAGE_NAME_KEY);
    String description = String.format("%s (s3://%s/%s%s, project %s)",
                                       name == null || name.isEmpty() ? settings.get(ArtifactStorageSettings.STORAGE_FEATURE_ID) : name,
                                       bucket,
                                       prefix,
                                       endpoint.isEmpty() ? "" : " at " + endpoint,
                                       project.getExternalId());
    Map<String, String> clientSettings = ParamUtil.putSslValues(myServerPaths, new HashMap<>(settings));
    return new S3ArtifactStorageBrowser(id, description, bucket, prefix, clientSettings, project.getProjectId(), myAmazonS3Provider);
  }

  @NotNull
  private static String normalizeEndpoint(String endpoint) {
    return StringUtil.removeTailingSlash(StringUtil.emptyIfNull(endpoint).trim().toLowerCase());
  }

  /**
   * The same prefix S3ArtifactUtil.getPathPrefix publishes under.
   */
  @NotNull
  private static String normalizePrefix(String prefix) {
    if (StringUtil.isEmptyOrSpaces(prefix)) {
      return "";
    }
    return StringUtil.removeLeadingAndTailingSlash(prefix) + "/";
  }
}
