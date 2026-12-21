package jetbrains.buildServer.artifacts.s3.amazonClient.impl;

import java.util.*;
import jetbrains.buildServer.BaseTestCase;
import jetbrains.buildServer.artifacts.ArtifactStorageSettings;
import jetbrains.buildServer.clouds.amazon.connector.utils.parameters.AwsCloudConnectorConstants;
import jetbrains.buildServer.parameters.NullValueResolver;
import jetbrains.buildServer.serverSide.ProjectManager;
import jetbrains.buildServer.serverSide.SProject;
import jetbrains.buildServer.serverSide.SProjectFeatureDescriptor;
import jetbrains.buildServer.serverSide.SecurityContextEx;
import jetbrains.buildServer.serverSide.SecurityContextEx.RunAsActionWithResult;
import jetbrains.buildServer.serverSide.connections.credentials.ConnectionCredentialsException;
import jetbrains.buildServer.serverSide.connections.credentials.ProjectConnectionCredentialsManager;
import jetbrains.buildServer.serverSide.impl.ProjectFeatureDescriptorImpl;
import jetbrains.buildServer.serverSide.oauth.OAuthConstants;
import jetbrains.buildServer.util.TestFor;
import org.jetbrains.annotations.NotNull;
import org.mockito.Mockito;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

@Test
@TestFor(issues = "TW-104643")
public class AmazonS3ProviderImplTest extends BaseTestCase {
  private static final String PARENT_ID = "parent";
  private static final String CHILD_ID = "child";
  private static final String PARENT_CONNECTION_ID = "PROJECT_EXT_1";
  private static final String GRANDPARENT_CONNECTION_ID = "PROJECT_EXT_3";

  private List<SProjectFeatureDescriptor> myParentFeatures;
  private Map<String, String> myRequestedAdditionalParams;
  private AmazonS3ProviderImpl myProvider;

  @Override
  @BeforeMethod(alwaysRun = true)
  public void setUp() throws Exception {
    super.setUp();
    myParentFeatures = new ArrayList<>();
    myRequestedAdditionalParams = null;

    myParentFeatures.add(new ProjectFeatureDescriptorImpl(PARENT_CONNECTION_ID, "OAuthProvider",
                                                          Map.of(OAuthConstants.OAUTH_TYPE_PARAM, AwsCloudConnectorConstants.CLOUD_TYPE), PARENT_ID));

    SProject parent = mockProject(PARENT_ID, myParentFeatures, Collections.emptyList());
    SProject child = mockProject(CHILD_ID, Collections.emptyList(), myParentFeatures);

    ProjectManager projectManager = Mockito.mock(ProjectManager.class);
    Mockito.when(projectManager.findProjectById(PARENT_ID)).thenReturn(parent);
    Mockito.when(projectManager.findProjectById(CHILD_ID)).thenReturn(child);

    ProjectConnectionCredentialsManager credentialsManager = Mockito.mock(ProjectConnectionCredentialsManager.class);
    Mockito.when(credentialsManager.requestConnectionCredentials(Mockito.any(), Mockito.any(), Mockito.any())).then(invocation -> {
      myRequestedAdditionalParams = new HashMap<>(invocation.getArgument(2));
      throw new ConnectionCredentialsException("credentials are not issued in tests");
    });

    SecurityContextEx securityContext = Mockito.mock(SecurityContextEx.class);
    Mockito.when(securityContext.runAsSystemUnchecked(Mockito.<RunAsActionWithResult<?>>any()))
           .then(invocation -> invocation.<RunAsActionWithResult<?>>getArgument(0).run());
    myProvider = new AmazonS3ProviderImpl(projectManager, credentialsManager, securityContext);
  }

  @TestFor(issues = "TW-94823")
  public void parent_storage_shares_connection_defined_in_the_same_parent() {
    myParentFeatures.add(storageFeature("PROJECT_EXT_10", PARENT_ID, PARENT_CONNECTION_ID));

    requestCredentials(CHILD_ID, "PROJECT_EXT_10", PARENT_CONNECTION_ID);

    assertEquals("true", myRequestedAdditionalParams.get(AwsCloudConnectorConstants.ALLOWED_IN_SUBPROJECTS_PARAM));
  }

  public void fabricated_storage_id_does_not_share_parent_connection() {
    requestCredentials(CHILD_ID, "nonexistent_storage", PARENT_CONNECTION_ID);

    assertNull(myRequestedAdditionalParams.get(AwsCloudConnectorConstants.ALLOWED_IN_SUBPROJECTS_PARAM));
  }

  public void parent_storage_does_not_share_connection_defined_outside_its_project() {
    myParentFeatures.add(storageFeature("PROJECT_EXT_10", PARENT_ID, GRANDPARENT_CONNECTION_ID));

    requestCredentials(CHILD_ID, "PROJECT_EXT_10", GRANDPARENT_CONNECTION_ID);

    assertNull(myRequestedAdditionalParams.get(AwsCloudConnectorConstants.ALLOWED_IN_SUBPROJECTS_PARAM));
  }

  public void parent_storage_references_one_connection_but_another_is_requested() {
    myParentFeatures.add(storageFeature("PROJECT_EXT_10", PARENT_ID, PARENT_CONNECTION_ID));

    requestCredentials(CHILD_ID, "PROJECT_EXT_10", GRANDPARENT_CONNECTION_ID);

    assertNull(myRequestedAdditionalParams.get(AwsCloudConnectorConstants.ALLOWED_IN_SUBPROJECTS_PARAM));
  }

  public void parent_storage_shares_connection_defined_outside_its_project_when_toggle_is_enabled() {
    setInternalProperty(AmazonS3ProviderImpl.RELAX_STORAGE_ID_CHECK, "true");
    myParentFeatures.add(storageFeature("PROJECT_EXT_10", PARENT_ID, GRANDPARENT_CONNECTION_ID));

    requestCredentials(CHILD_ID, "PROJECT_EXT_10", GRANDPARENT_CONNECTION_ID);

    assertEquals("true", myRequestedAdditionalParams.get(AwsCloudConnectorConstants.ALLOWED_IN_SUBPROJECTS_PARAM));
  }

  private void requestCredentials(@NotNull String projectId, @NotNull String storageFeatureId, @NotNull String connectionId) {
    Map<String, String> params = new HashMap<>();
    params.put(AwsCloudConnectorConstants.CHOSEN_AWS_CONN_ID_PARAM, connectionId);
    params.put(ArtifactStorageSettings.STORAGE_FEATURE_ID, storageFeatureId);

    try {
      myProvider.withCloudFrontClient(params, projectId, client -> {
        fail("CloudFront client must not be created without credentials");
        return null;
      });
      fail("ConnectionCredentialsException expected");
    } catch (ConnectionCredentialsException expected) {
      // credentials manager always refuses in this test
    }
    assertNotNull("Credentials were not requested", myRequestedAdditionalParams);
  }

  @NotNull
  private SProject mockProject(@NotNull String projectId,
                               @NotNull List<SProjectFeatureDescriptor> ownFeatures,
                               @NotNull List<SProjectFeatureDescriptor> inheritedFeatures) {
    SProject project = Mockito.mock(SProject.class, "project " + projectId);
    Mockito.when(project.getProjectId()).thenReturn(projectId);
    Mockito.when(project.getExternalId()).thenReturn(projectId);
    // Answers read the feature lists on each call, because tests add features after setUp
    Mockito.when(project.findFeatureById(Mockito.anyString())).then(invocation -> {
      String id = invocation.getArgument(0);
      return ownFeatures.stream().filter(fd -> fd.getId().equals(id)).findFirst().orElse(null);
    });
    Mockito.when(project.getAvailableFeaturesOfType(Mockito.anyString())).then(invocation -> {
      String type = invocation.getArgument(0);
      List<SProjectFeatureDescriptor> result = new ArrayList<>();
      for (SProjectFeatureDescriptor fd : ownFeatures) {
        if (fd.getType().equals(type)) result.add(fd);
      }
      for (SProjectFeatureDescriptor fd : inheritedFeatures) {
        if (fd.getType().equals(type)) result.add(fd);
      }
      return result;
    });
    Mockito.when(project.getValueResolver()).thenReturn(new NullValueResolver());
    return project;
  }

  @NotNull
  private SProjectFeatureDescriptor storageFeature(@NotNull String id, @NotNull String projectId, @NotNull String connectionId) {
    return new ProjectFeatureDescriptorImpl(id, ArtifactStorageSettings.STORAGE_FEATURE_TYPE,
                                            Collections.singletonMap(AwsCloudConnectorConstants.CHOSEN_AWS_CONN_ID_PARAM, connectionId), projectId);
  }
}
