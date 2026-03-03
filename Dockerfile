FROM eclipse-temurin:23-jdk AS builder
WORKDIR /app

COPY gradle gradle
COPY gradlew build.gradle.kts settings.gradle.kts gradle.properties ./
RUN chmod +x gradlew \
    && ./gradlew dependencies --no-daemon -Dorg.gradle.java.home=$JAVA_HOME || true

COPY src src
RUN ./gradlew bootJar --no-daemon -Dorg.gradle.java.home=$JAVA_HOME -x test

FROM eclipse-temurin:23-jre-alpine
WORKDIR /app

# OpenTelemetry agent (opt-in: set OTEL_JAVAAGENT_ENABLED=true + OTEL_EXPORTER_OTLP_ENDPOINT)
ADD https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases/latest/download/opentelemetry-javaagent.jar /app/opentelemetry-javaagent.jar

COPY --from=builder /app/build/libs/qleex-0.0.1-SNAPSHOT.jar app.jar

ENV OTEL_JAVAAGENT_ENABLED=false

EXPOSE 8080
ENTRYPOINT ["sh", "-c", "if [ \"$OTEL_JAVAAGENT_ENABLED\" = \"true\" ]; then exec java -javaagent:/app/opentelemetry-javaagent.jar -jar app.jar; else exec java -jar app.jar; fi"]
