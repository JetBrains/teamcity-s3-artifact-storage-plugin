package jetbrains.buildServer.artifacts.s3.amazonClient.impl;

import java.util.concurrent.atomic.AtomicInteger;
import jetbrains.buildServer.BaseTestCase;
import jetbrains.buildServer.serverSide.connections.credentials.ConnectionCredentialsException;
import org.testng.annotations.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.core.exception.SdkClientException;

import static org.assertj.core.api.BDDAssertions.then;
import static org.assertj.core.api.BDDAssertions.thenThrownBy;

@Test
public class RefreshingCredentialsProviderTest extends BaseTestCase {
  private static final AwsCredentials INITIAL = AwsBasicCredentials.create("initial", "initial-secret");

  public void returns_initial_credentials_within_refresh_interval() {
    AtomicInteger fetches = new AtomicInteger();
    RefreshingCredentialsProvider provider = new RefreshingCredentialsProvider(INITIAL, Long.MAX_VALUE, () -> {
      fetches.incrementAndGet();
      return AwsBasicCredentials.create("fetched", "fetched-secret");
    });

    then(provider.resolveCredentials()).isSameAs(INITIAL);
    then(provider.resolveCredentials()).isSameAs(INITIAL);
    then(fetches).hasValue(0);
  }

  public void fetches_new_credentials_after_refresh_interval() {
    AtomicInteger fetches = new AtomicInteger();
    RefreshingCredentialsProvider provider = new RefreshingCredentialsProvider(INITIAL, 0, () -> AwsBasicCredentials.create("fetched-" + fetches.incrementAndGet(), "secret"));

    then(provider.resolveCredentials().accessKeyId()).isEqualTo("fetched-1");
    then(provider.resolveCredentials().accessKeyId()).isEqualTo("fetched-2");
  }

  public void wraps_connection_credentials_failure_in_sdk_exception() {
    ConnectionCredentialsException failure = new ConnectionCredentialsException("connection is gone");
    RefreshingCredentialsProvider provider = new RefreshingCredentialsProvider(INITIAL, 0, () -> {
      throw failure;
    });

    thenThrownBy(provider::resolveCredentials)
      .isInstanceOf(SdkClientException.class)
      .hasCause(failure);
  }
}
