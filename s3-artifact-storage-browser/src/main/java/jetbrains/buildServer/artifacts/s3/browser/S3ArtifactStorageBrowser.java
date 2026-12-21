package jetbrains.buildServer.artifacts.s3.browser;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import jetbrains.buildServer.artifacts.s3.S3Util;
import jetbrains.buildServer.artifacts.s3.amazonClient.AmazonS3Provider;
import jetbrains.buildServer.artifacts.s3.amazonClient.impl.AmazonS3ProviderImpl;
import jetbrains.buildServer.serverSide.IOGuard;
import jetbrains.buildServer.serverSide.artifacts.browser.ArtifactStorageBrowser;
import jetbrains.buildServer.serverSide.artifacts.browser.PathStats;
import jetbrains.buildServer.serverSide.connections.credentials.ConnectionCredentialsException;
import jetbrains.buildServer.util.FuncThrow;
import jetbrains.buildServer.util.Util;
import org.jetbrains.annotations.NotNull;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

/**
 * @since 2027.1
 */
final class S3ArtifactStorageBrowser implements ArtifactStorageBrowser {
  private static final String DELIMITER = "/";
  private static final int DELETE_BATCH_SIZE = 1000;

  @NotNull private final String myId;
  @NotNull private final String myDescription;
  @NotNull private final String myBucket;
  @NotNull private final String myPrefix;
  @NotNull private final Map<String, String> mySettings;
  @NotNull private final String myProjectId;
  @NotNull private final AmazonS3Provider myAmazonS3Provider;

  S3ArtifactStorageBrowser(@NotNull String id,
                           @NotNull String description,
                           @NotNull String bucket,
                           @NotNull String prefix,
                           @NotNull Map<String, String> settings,
                           @NotNull String projectId,
                           @NotNull AmazonS3Provider amazonS3Provider) {
    myId = id;
    myDescription = description;
    myBucket = bucket;
    myPrefix = prefix;
    mySettings = settings;
    myProjectId = projectId;
    myAmazonS3Provider = amazonS3Provider;
  }

  @NotNull
  @Override
  public String getId() {
    return myId;
  }

  @NotNull
  @Override
  public String getDescription() {
    return myDescription;
  }

  /** withS3Client without immediate shutdown hands the client out open; the session shares it between threads and closes it. */
  @NotNull
  @Override
  public Session start() throws IOException {
    Map<String, String> settings = new HashMap<>(correctRegionAndAcceleration());
    settings.put(AmazonS3ProviderImpl.REFRESH_CREDENTIALS_PARAM, Boolean.TRUE.toString());
    S3Client client = call(() -> myAmazonS3Provider.withS3Client(settings, myProjectId, s3Client -> s3Client));
    return new S3Session(client);
  }

  /** The provider wraps every failure of its region probe in a bare RuntimeException. */
  @NotNull
  private Map<String, String> correctRegionAndAcceleration() throws IOException {
    try {
      return call(() -> myAmazonS3Provider.correctRegionAndAcceleration(myBucket, mySettings, myProjectId));
    } catch (RuntimeException e) {
      Throwable cause = e.getCause() != null ? e.getCause() : e;
      throw new IOException("s3://" + myBucket + ": " + cause.getMessage(), cause);
    }
  }

  private final class S3Session implements Session {
    @NotNull private final S3Client myClient;

    S3Session(@NotNull S3Client client) {
      myClient = client;
    }

    @Override
    public void listSubpaths(@NotNull String path, @NotNull Consumer<List<String>> pageConsumer) throws IOException {
      String prefix = keyPrefix(path);
      call(() -> {
        ListObjectsV2Request request = ListObjectsV2Request.builder().bucket(myBucket).prefix(prefix).delimiter(DELIMITER).build();
        for (ListObjectsV2Response page : myClient.listObjectsV2Paginator(request)) {
          List<String> names = new ArrayList<>();
          for (CommonPrefix commonPrefix : page.commonPrefixes()) {
            String name = commonPrefix.prefix().substring(prefix.length());
            if (name.endsWith(DELIMITER)) {
              name = name.substring(0, name.length() - 1);
            }
            if (!name.isEmpty() && !name.contains(DELIMITER)) {
              names.add(name);
            }
          }
          pageConsumer.accept(names);
        }
        return null;
      });
    }

    @NotNull
    @Override
    public PathStats measure(@NotNull String path) throws IOException {
      String prefix = keyPrefix(path);
      return call(() -> {
        long files = 0;
        long sizeBytes = 0;
        for (ListObjectsV2Response page : myClient.listObjectsV2Paginator(ListObjectsV2Request.builder().bucket(myBucket).prefix(prefix).build())) {
          for (S3Object object : page.contents()) {
            files++;
            sizeBytes += object.size();
          }
        }
        return new PathStats(files, sizeBytes);
      });
    }

    @NotNull
    @Override
    public PathStats delete(@NotNull String path) throws IOException {
      String prefix = keyPrefix(path);
      return call(() -> {
        long files = 0;
        long sizeBytes = 0;
        DeleteErrors errors = new DeleteErrors();
        List<ObjectIdentifier> batch = new ArrayList<>();
        for (ListObjectsV2Response page : myClient.listObjectsV2Paginator(ListObjectsV2Request.builder().bucket(myBucket).prefix(prefix).build())) {
          for (S3Object object : page.contents()) {
            files++;
            sizeBytes += object.size();
            batch.add(ObjectIdentifier.builder().key(object.key()).build());
            if (batch.size() == DELETE_BATCH_SIZE) {
              deleteBatch(batch, errors);
              batch = new ArrayList<>();
            }
          }
        }
        if (!batch.isEmpty()) {
          deleteBatch(batch, errors);
        }
        if (errors.count > 0) {
          throw new IllegalStateException(errors.count + " objects were not deleted, first: " + errors.first);
        }
        return new PathStats(files, sizeBytes);
      });
    }

    @Override
    public void close() {
      myAmazonS3Provider.shutdownClient(myClient);
    }

    private void deleteBatch(@NotNull List<ObjectIdentifier> keys, @NotNull DeleteErrors errors) {
      DeleteObjectsRequest request = DeleteObjectsRequest
        .builder()
        .bucket(myBucket)
        .delete(Delete.builder().objects(keys).quiet(true).build())
        .build();
      DeleteObjectsResponse response = myClient.deleteObjects(request);
      for (S3Error error : response.errors()) {
        if (errors.first == null) {
          errors.first = error.key() + ": " + error.code() + " " + error.message();
        }
        errors.count++;
      }
    }
  }

  private static final class DeleteErrors {
    long count;
    String first;
  }

  @NotNull
  private String keyPrefix(@NotNull String folder) {
    return folder.isEmpty() ? myPrefix : myPrefix + folder + DELIMITER;
  }

  private <T> T call(@NotNull FuncThrow<T, ConnectionCredentialsException> call) throws IOException {
    try {
      return IOGuard.allowNetworkCall(() -> Util.doUnderContextClassLoader(S3Util.class.getClassLoader(), call));
    } catch (ConnectionCredentialsException | SdkException | IllegalStateException e) {
      throw new IOException("s3://" + myBucket + ": " + e.getMessage(), e);
    }
  }
}
