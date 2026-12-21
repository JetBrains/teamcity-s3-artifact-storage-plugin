package jetbrains.buildServer.artifacts.s3.amazonClient.impl;

import com.google.common.base.Stopwatch;
import java.util.concurrent.TimeUnit;
import jetbrains.buildServer.serverSide.connections.credentials.ConnectionCredentialsException;
import org.jetbrains.annotations.NotNull;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkClientException;

final class RefreshingCredentialsProvider implements AwsCredentialsProvider {
  interface CredentialsFetcher {
    @NotNull
    AwsCredentials fetch() throws ConnectionCredentialsException;
  }

  private final long myRefreshIntervalMillis;
  @NotNull private final CredentialsFetcher myFetcher;
  private volatile AwsCredentials myCredentials;
  private volatile Stopwatch myAge = Stopwatch.createStarted();

  RefreshingCredentialsProvider(@NotNull AwsCredentials initialCredentials, long refreshIntervalMillis, @NotNull CredentialsFetcher fetcher) {
    myCredentials = initialCredentials;
    myRefreshIntervalMillis = refreshIntervalMillis;
    myFetcher = fetcher;
  }

  @Override
  public AwsCredentials resolveCredentials() {
    if (myAge.elapsed(TimeUnit.MILLISECONDS) < myRefreshIntervalMillis) {
      return myCredentials;
    }
    synchronized (this) {
      if (myAge.elapsed(TimeUnit.MILLISECONDS) >= myRefreshIntervalMillis) {
        try {
          myCredentials = myFetcher.fetch();
          myAge = Stopwatch.createStarted();
        } catch (ConnectionCredentialsException e) {
          throw SdkClientException.create("Failed to refresh AWS credentials", e);
        }
      }
      return myCredentials;
    }
  }
}
