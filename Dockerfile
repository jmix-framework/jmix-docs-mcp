FROM gradle:9.5.1-jdk21-alpine AS builder

WORKDIR /app

COPY build.gradle settings.gradle ./
COPY src src
COPY resources resources

RUN gradle bootJar --no-daemon

FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

RUN addgroup -g 1001 -S appgroup && \
    adduser -u 1001 -S appuser -G appgroup

COPY --from=builder /app/build/libs/*.jar app.jar

RUN chown -R appuser:appgroup /app

USER appuser

EXPOSE 8080

# Shell form via sh -c so that JAVA_OPTS from the environment is actually applied
# (an exec-form ENTRYPOINT does not expand variables); exec keeps java as PID 1.
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
