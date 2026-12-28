package org.lazy.oss.spring;

import org.junit.jupiter.api.Test;
import org.lazy.oss.sdk.OssClient;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class OssAutoConfigurationTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(OssAutoConfiguration.class));

    @Test
    void registersAnHttpClientFromProperties() {
        contextRunner
                .withPropertyValues(
                        "oss.transport=http",
                        "oss.base-url=http://localhost:4122",
                        "oss.token=token",
                        "oss.bucket=pet",
                        "oss.project=images",
                        "oss.auto-login=false",
                        "oss.health-indicator=false")
                .run(context -> {
                    assertThat(context).hasSingleBean(OssClient.class);
                    OssClient client = context.getBean(OssClient.class);
                    assertThat(client.mode()).isEqualTo("http");
                    assertThat(client.config().resolvedBaseUrl()).isEqualTo("http://localhost:4122");
                    assertThat(client.config().bucket()).isEqualTo("pet");
                    assertThat(client.config().project()).isEqualTo("images");
                    assertThat(client.config().autoLogin()).isFalse();
                    assertThat(context).doesNotHaveBean("ossHealthIndicator");
                });
    }

    @Test
    void supportsHostAndPortProperties() {
        contextRunner
                .withPropertyValues(
                        "oss.transport=http",
                        "oss.host=192.168.31.50",
                        "oss.port=4123",
                        "oss.token=token",
                        "oss.bucket=pet",
                        "oss.project=images",
                        "oss.auto-login=false",
                        "oss.health-indicator=false")
                .run(context -> {
                    OssClient client = context.getBean(OssClient.class);
                    assertThat(client.config().resolvedBaseUrl()).isEqualTo("http://192.168.31.50:4123");
                });
    }

    @Test
    void supportsPipeTransport() {
        contextRunner
                .withPropertyValues(
                        "oss.transport=pipe",
                        "oss.pipe-name=my-pipe",
                        "oss.username=lazy",
                        "oss.password=123456",
                        "oss.health-indicator=false")
                .run(context -> {
                    assertThat(context).hasSingleBean(OssClient.class);
                    OssClient client = context.getBean(OssClient.class);
                    assertThat(client.mode()).isEqualTo("pipe");
                    assertThat(client.config().resolvedPipeName()).isEqualTo("\\\\.\\pipe\\my-pipe");
                });
    }

    @Test
    void canBeDisabled() {
        contextRunner
                .withPropertyValues("oss.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(OssClient.class));
    }

    @Test
    void registersHealthIndicatorWhenActuatorIsAvailable() {
        contextRunner
                .withPropertyValues(
                        "oss.base-url=http://localhost:4122",
                        "oss.token=token",
                        "oss.auto-login=false")
                .run(context -> assertThat(context).hasBean("ossHealthIndicator"));
    }
}
