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

COPY --from=builder /app/build/libs/qlee-0.0.1-SNAPSHOT.jar app.jar

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
