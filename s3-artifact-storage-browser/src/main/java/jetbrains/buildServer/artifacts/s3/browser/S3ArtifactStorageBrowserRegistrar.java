package jetbrains.buildServer.artifacts.s3.browser;

import com.intellij.openapi.diagnostic.Logger;
import jetbrains.buildServer.ExtensionHolder;
import jetbrains.buildServer.artifacts.s3.amazonClient.AmazonS3Provider;
import jetbrains.buildServer.serverSide.ServerPaths;
import org.jetbrains.annotations.NotNull;

/**
 * Registers the S3 storage browser when the server has the storage browser API (TeamCity 2027.1+).
 * Refers to the factory only by name: a plugin built for 2027.1+ may still be installed on an older server.
 *
 * @since 2027.1
 */
public class S3ArtifactStorageBrowserRegistrar {
  private static final Logger LOG = Logger.getInstance(S3ArtifactStorageBrowserRegistrar.class.getName());
  private static final String BROWSER_API = "jetbrains.buildServer.serverSide.artifacts.browser.ArtifactStorageBrowserFactory";
  private static final String FACTORY = "jetbrains.buildServer.artifacts.s3.browser.S3ArtifactStorageBrowserFactory";

  public S3ArtifactStorageBrowserRegistrar(@NotNull ExtensionHolder extensionHolder,
                                           @NotNull AmazonS3Provider amazonS3Provider,
                                           @NotNull ServerPaths serverPaths) {
    ClassLoader classLoader = getClass().getClassLoader();
    try {
      Class.forName(BROWSER_API, false, classLoader);
      Class.forName(FACTORY, true, classLoader)
           .getMethod("register", ExtensionHolder.class, AmazonS3Provider.class, ServerPaths.class)
           .invoke(null, extensionHolder, amazonS3Provider, serverPaths);
    } catch (ClassNotFoundException e) {
      LOG.debug("The server has no artifact storage browser API, S3 storages cannot be browsed", e);
    } catch (ReflectiveOperationException | LinkageError e) {
      LOG.warn("Could not register the S3 artifact storage browser", e);
    }
  }
}
