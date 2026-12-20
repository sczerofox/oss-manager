package org.lazy.oss.spring;

import org.lazy.oss.sdk.OssClient;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

/** Auto-configuration that exposes an OssClient bean. */
@AutoConfiguration
@ConditionalOnProperty(prefix = "oss", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(OssProperties.class)
public class OssAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public OssClient ossClient(OssProperties properties) {
        return new OssClient(properties.toClientConfig());
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(name = "org.springframework.web.bind.annotation.RestControllerAdvice")
    @ConditionalOnProperty(prefix = "oss", name = "exception-advice", havingValue = "true",
            matchIfMissing = true)
    static class OssWebConfiguration {
        @Bean
        @ConditionalOnMissingBean
        public OssExceptionAdvice ossExceptionAdvice() {
            return new OssExceptionAdvice();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
    @ConditionalOnProperty(prefix = "oss", name = "health-indicator", havingValue = "true",
            matchIfMissing = true)
    static class OssActuatorConfiguration {
        @Bean
        @ConditionalOnMissingBean(name = "ossHealthIndicator")
        public HealthIndicator ossHealthIndicator(OssClient client) {
            return new OssHealthIndicator(client);
        }
    }

    /** Maps OssException to the same envelope that the oss-manager service returns. */
    @RestControllerAdvice
    public static class OssExceptionAdvice {
        @ExceptionHandler(org.lazy.oss.sdk.OssException.class)
        public ResponseEntity<Map<String, Object>> handle(org.lazy.oss.sdk.OssException exception) {
            var error = exception.error();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("ok", false);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("code", error.code());
            detail.put("message", error.message());
            body.put("error", detail);
            HttpStatus status = error.httpStatus() > 0
                    ? HttpStatus.resolve(error.httpStatus())
                    : null;
            return ResponseEntity.status(status == null ? HttpStatus.INTERNAL_SERVER_ERROR : status)
                    .body(body);
        }
    }

    /** Actuator indicator that checks the public ping endpoint. */
    public static class OssHealthIndicator implements HealthIndicator {
        private final OssClient client;

        public OssHealthIndicator(OssClient client) {
            this.client = client;
        }

        @Override
        public Health health() {
            var result = client.ping();
            if (result.isOk()) {
                return Health.up()
                        .withDetail("mode", client.mode())
                        .withDetail("message", result.data())
                        .build();
            }
            return Health.down()
                    .withDetail("mode", client.mode())
                    .withDetail("code", result.error() == null ? null : result.error().code())
                    .withDetail("message", result.error() == null ? null : result.error().message())
                    .build();
        }
    }
}
