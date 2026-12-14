package io.jmix.ai.mcpdocs.monitoring;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

/**
 * Connects the {@code OpenTelemetry} appender of {@code logback-spring.xml} to the OpenTelemetry SDK that
 * Spring Boot configures; the appender cannot find it on its own. Log records are exported over OTLP when
 * {@code management.opentelemetry.logging.export.otlp.endpoint} is set, and dropped otherwise.
 * Same setup as in jmix-ai-backend.
 */
@Component
public class OpenTelemetryAppenderInitializer implements InitializingBean {

    private final OpenTelemetry openTelemetry;

    public OpenTelemetryAppenderInitializer(OpenTelemetry openTelemetry) {
        this.openTelemetry = openTelemetry;
    }

    @Override
    public void afterPropertiesSet() {
        OpenTelemetryAppender.install(openTelemetry);
    }
}
