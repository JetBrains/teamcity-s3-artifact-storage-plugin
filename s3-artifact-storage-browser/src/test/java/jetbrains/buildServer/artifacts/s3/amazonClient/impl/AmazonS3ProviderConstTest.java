package jetbrains.buildServer.artifacts.s3.amazonClient.impl;

import jetbrains.buildServer.BaseTestCase;
import jetbrains.buildServer.clouds.amazon.connector.utils.parameters.AwsConnBuildFeatureParams;
import org.assertj.core.api.Assertions;
import org.testng.annotations.Test;

public class AmazonS3ProviderConstTest extends BaseTestCase {

  @Test
  public void testConstants() {
    Assertions.assertThat(AmazonS3ProviderImpl.DISABLE_CACHE_PROPERTY)
      .isEqualTo(AwsConnBuildFeatureParams.DISABLE_CACHE_PROPERTY);
  }
}
