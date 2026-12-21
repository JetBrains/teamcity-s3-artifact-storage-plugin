package jetbrains.buildServer.artifacts.s3.web;

import java.util.HashMap;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import jetbrains.buildServer.BaseTestCase;
import jetbrains.buildServer.artifacts.ArtifactStorageSettings;
import jetbrains.buildServer.controllers.BasePropertiesBean;
import jetbrains.buildServer.util.TestFor;
import org.mockito.Mockito;
import org.testng.annotations.Test;

@Test
@TestFor(issues = "TW-104643")
public class S3StoragePropertiesUtilTest extends BaseTestCase {

  public void bindPropertiesFromRequest_strips_storage_feature_id() {
    Map<String, String[]> params = new HashMap<>();
    params.put("prop:" + ArtifactStorageSettings.STORAGE_FEATURE_ID, new String[]{"malicious_storage_id"});
    params.put("prop:teamcity.storage.bucketName", new String[]{"my-bucket"});

    HttpServletRequest request = mockRequest(params);
    BasePropertiesBean bean = new BasePropertiesBean(null);

    S3StoragePropertiesUtil.bindPropertiesFromRequest(request, bean);

    assertNull(bean.getProperties().get(ArtifactStorageSettings.STORAGE_FEATURE_ID));
    assertEquals("my-bucket", bean.getProperties().get("teamcity.storage.bucketName"));
  }


  public void bindPropertiesWithoutDefaults_strips_storage_feature_id() {
    Map<String, String[]> params = new HashMap<>();
    params.put("prop:" + ArtifactStorageSettings.STORAGE_FEATURE_ID, new String[]{"malicious_storage_id"});
    params.put("prop:teamcity.storage.region", new String[]{"eu-west-1"});

    HttpServletRequest request = mockRequest(params);
    BasePropertiesBean bean = new BasePropertiesBean(null);

    S3StoragePropertiesUtil.bindPropertiesWithoutDefaults(request, bean);

    assertNull(bean.getProperties().get(ArtifactStorageSettings.STORAGE_FEATURE_ID));
    assertEquals("eu-west-1", bean.getProperties().get("teamcity.storage.region"));
  }

  public void bindPropertiesFromRequest_keeps_default_environment_behavior() {
    Map<String, String[]> params = new HashMap<>();
    params.put("prop:teamcity.storage.bucketName", new String[]{"my-bucket"});

    HttpServletRequest request = mockRequest(params);
    BasePropertiesBean bean = new BasePropertiesBean(null);

    S3StoragePropertiesUtil.bindPropertiesFromRequest(request, bean);

    assertEquals("my-bucket", bean.getProperties().get("teamcity.storage.bucketName"));
  }

  private HttpServletRequest mockRequest(Map<String, String[]> params) {
    HttpServletRequest request = Mockito.mock(HttpServletRequest.class);
    Mockito.when(request.getParameterMap()).thenReturn(params);
    Mockito.when(request.getParameter(Mockito.anyString())).then(invocation -> {
      String name = invocation.getArgument(0);
      String[] values = params.get(name);
      return values != null && values.length > 0 ? values[0] : null;
    });
    return request;
  }
}
