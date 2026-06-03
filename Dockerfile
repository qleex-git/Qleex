# ── Build stage ───────────────────────────────────────────────────────
# Builder digest pinned (W12.D #10 supply-chain hardening). Renovate должен
# обновлять digest вместе с тегом — см. renovate.json (W4).
FROM eclipse-temurin:23-jdk@sha256:83177670e43c17769a5402a60601545318e45e63adf634fb5022340e516cded4 AS builder
WORKDIR /app

COPY gradle gradle
COPY gradlew build.gradle.kts settings.gradle.kts gradle.properties ./
RUN chmod +x gradlew \
    && ./gradlew dependencies --no-daemon -Dorg.gradle.java.home=$JAVA_HOME || true

COPY src src
# -x compileEmailTemplates: the MJML/react-email NodeTask needs scripts/ +
# package.json + the private @qleex/email-components package (none copied into
# this builder). Its output (templates/email-rx/*.html) is committed under
# src/main/resources and arrives via `COPY src src`, so the image uses the
# committed HTML — no Node build needed here. (Recompile happens in dev/CI.)
RUN ./gradlew bootJar --no-daemon -Dorg.gradle.java.home=$JAVA_HOME -x test -x compileEmailTemplates

# ── Runtime stage ─────────────────────────────────────────────────────
# Pinned digest (verified 2026-04-28 от docker hub library/eclipse-temurin).
# Renovate должен обновлять digest вместе с тегом — добавить renovate.json (W4).
FROM eclipse-temurin:23-jre-alpine@sha256:88593498863c64b43be16e8357a3c70ea475fc20a93bf1e07f4609213a357c87
WORKDIR /app

# Patch base-image OS packages — clears Trivy HIGH/CRITICAL on alpine packages
# (gnupg, gnutls, …) that have fixes in the alpine 3.21 repo. Keeps the pinned
# base digest; pulls security patches at build time.
RUN apk --no-cache upgrade

# OpenTelemetry javaagent (opt-in: OTEL_JAVAAGENT_ENABLED=true + OTEL_EXPORTER_OTLP_ENDPOINT).
# Pinned к конкретной версии — supply-chain hardening (предотвращает silent updates).
# Bump через Renovate / dependabot (W4); версия должна совпадать с docs/observability.md.
ADD https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases/download/v2.26.1/opentelemetry-javaagent.jar /app/opentelemetry-javaagent.jar

COPY --from=builder /app/build/libs/app.jar app.jar

# ── Non-root user ─────────────────────────────────────────────────────
# Запуск под dedicated user/group qleex (uid/gid 1001) — defence-in-depth:
# при container-breakout у атакующего нет root-привилегий ни внутри, ни снаружи (с user-NS).
RUN addgroup -S -g 1001 qleex \
    && adduser -S -u 1001 -G qleex -h /app qleex \
    && chown -R qleex:qleex /app
USER qleex

ENV OTEL_JAVAAGENT_ENABLED=false

EXPOSE 8080

# ── Healthcheck ───────────────────────────────────────────────────────
# Для standalone docker run / docker-compose без orchestrator-managed probes.
# K8s / docker-compose обычно используют свои readiness/liveness probes — этот
# HEALTHCHECK безвреден в любом случае.
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
  CMD wget -q -O- http://localhost:8080/actuator/health || exit 1

ENTRYPOINT ["sh", "-c", "if [ \"$OTEL_JAVAAGENT_ENABLED\" = \"true\" ]; then exec java -javaagent:/app/opentelemetry-javaagent.jar -jar app.jar; else exec java -jar app.jar; fi"]
