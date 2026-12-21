

package jetbrains.buildServer.artifacts.s3.web;

import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import jetbrains.buildServer.artifacts.ArtifactStorageSettings;
import jetbrains.buildServer.clouds.amazon.connector.utils.parameters.ParamUtil;
import jetbrains.buildServer.controllers.BasePropertiesBean;
import jetbrains.buildServer.controllers.admin.projects.PluginPropertiesUtil;
import jetbrains.buildServer.util.StringUtil;
import jetbrains.buildServer.util.amazon.AWSCommonParams;
import jetbrains.buildServer.util.amazon.AWSRegions;
import org.jetbrains.annotations.NotNull;

/**
 * @author Dmitry Tretyakov
 * Date: 23.06.2017
 */
public class S3StoragePropertiesUtil {
  private S3StoragePropertiesUtil() {
  }

  public static void bindPropertiesFromRequest(@NotNull final HttpServletRequest request, @NotNull final BasePropertiesBean bean) {
    bindProperties(request, bean, true);
    processProperties(bean.getProperties());
  }

  /**
   * Binds the properties as they come in the request: empty values are skipped and the default environment is not applied,
   * so the region chosen in the form is kept.
   */
  public static void bindPropertiesWithoutDefaults(@NotNull final HttpServletRequest request, @NotNull final BasePropertiesBean bean) {
    bindProperties(request, bean, false);
  }

  private static void bindProperties(@NotNull final HttpServletRequest request, @NotNull final BasePropertiesBean bean, final boolean includeEmptyValues) {
    PluginPropertiesUtil.bindPropertiesFromRequest(request, bean, includeEmptyValues);
    // The storage feature id must not come from a web request: it lets the provider share a parent connection with subprojects (TW-104643)
    // If it is passed - it is an attempt to hack the connection
    // See AmazonS3ProviderImpl#isConnectionDefinedInParentStorageProject
    bean.getProperties().remove(ArtifactStorageSettings.STORAGE_FEATURE_ID);
  }

  public static void processProperties(@NotNull final Map<String, String> properties) {
    if (useDefaultEnvironment(properties)) {
      setDefaults(properties);
    }
  }

  private static boolean useDefaultEnvironment(@NotNull final Map<String, String> properties) {
    return StringUtil.isEmpty(properties.get(AWSCommonParams.ENVIRONMENT_NAME_PARAM)) && !ParamUtil.withAwsConnectionId(properties);
  }

  private static void setDefaults(@NotNull final Map<String, String> properties) {
    properties.put(AWSCommonParams.SERVICE_ENDPOINT_PARAM, "");
    properties.put(AWSCommonParams.ENVIRONMENT_NAME_PARAM, "");
    properties.put(AWSCommonParams.REGION_NAME_PARAM, AWSRegions.DEFAULT_REGION);
  }
}
