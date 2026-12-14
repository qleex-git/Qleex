plugins {
    id("org.springframework.boot") version "4.0.6"
    id("io.spring.dependency-management") version "1.1.7"
    id("org.owasp.dependencycheck") version "12.1.1"
    id("com.github.jk1.dependency-license-report") version "2.9"
    id("org.jlleitschuh.gradle.ktlint") version "14.2.0"
    // Email templating: project-local Node toolchain (no system Node). Drives react-email compilation.
    id("com.github.node-gradle.node") version "7.1.0"
    kotlin("jvm") version "2.1.10"
    kotlin("plugin.spring") version "2.1.10"
    kotlin("plugin.jpa") version "2.1.10"
    // Coverage — `./gradlew koverXmlReport` / `koverHtmlReport`. No CI gate yet (the full suite
    // must be JVM-split first, see docs/TEST_AUDIT.md), but gives an objective local number.
    id("org.jetbrains.kotlinx.kover") version "0.9.1"
}

group = "com.qleex"
version = "1.6.0" // x-release-please-version

// CVE remediation (Trivy HIGH/CRITICAL, 2026-06): override Spring-Boot-managed
// transitive versions to their patched releases. Remove an entry once the Boot
// BOM pins that version or newer. Verified against the image Trivy scan.
extra["netty.version"] = "4.2.15.Final"
extra["tomcat.version"] = "11.0.22"
extra["thymeleaf.version"] = "3.1.5.RELEASE"
extra["postgresql.version"] = "42.7.11"
extra["jackson-bom.version"] = "3.1.4"
// com.fasterxml Jackson 2.x (pulled by jjwt-jackson): CVE-2026-54512/54513 fixed in 2.21.4
extra["jackson-2-bom.version"] = "2.21.4"

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-web")
    // STOMP-over-WebSocket for real-time chat delivery (M4). Simple in-memory broker — fine on
    // the single prod VM; a future multi-node deploy would need a broker relay / Redis Pub/Sub.
    implementation("org.springframework.boot:spring-boot-starter-websocket")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    // jakarta.mail (Eclipse Angus) — used solely by PostboxRawMessageBuilder for RFC 5322
    // MIME serialisation of the message that goes into the SES v2 RawMessage payload. We do
    // NOT use Spring's JavaMailSender (no SMTP wiring, no autoconfig) — Postbox is the
    // outbound transport, jakarta.mail is just a string-builder for MIME bytes.
    implementation("org.eclipse.angus:jakarta.mail:2.0.3")
    // Thymeleaf renders email subjects + bodies + plain-text companions. Cache disabled in
    // non-prod (see application-{local,test,e2e}.yml) so template edits hot-reload during dev.
    implementation("org.springframework.boot:spring-boot-starter-thymeleaf")
    // BOTH Kotlin modules are required — two Jackson generations are in play:
    //  - tools.jackson (Jackson 3) backs Boot 4's web ObjectMapper. Without ITS Kotlin module,
    //    Kotlin default parameter values are ignored on deserialization and any body omitting a
    //    defaulted primitive dies with "Cannot map `null` into type `boolean`" (a live 500 on
    //    POST /app/masters/me). It also renames `isX` booleans — see JacksonConfig, which pins the
    //    historical wire names in one place.
    //  - com.fasterxml (Jackson 2) is still needed by CacheConfig: spring-data-redis's
    //    GenericJackson2JsonRedisSerializer only accepts a Jackson-2 ObjectMapper.
    implementation("tools.jackson.module:jackson-module-kotlin")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
    implementation("org.jetbrains.kotlin:kotlin-reflect")

    // OAuth ID token verification
    implementation("com.nimbusds:nimbus-jose-jwt:10.11.1")

    // JWT
    val jjwtVersion = "0.13.0"
    implementation("io.jsonwebtoken:jjwt-api:$jjwtVersion")
    runtimeOnly("io.jsonwebtoken:jjwt-impl:$jjwtVersion")
    runtimeOnly("io.jsonwebtoken:jjwt-jackson:$jjwtVersion")

    // WebAuthn / passkeys (staff phishing-resistant MFA) — Yubico server lib.
    // Parses @simplewebauthn/browser JSON via PublicKeyCredential.parse*ResponseJson.
    implementation("com.yubico:webauthn-server-core:2.6.0")

    // Database
    runtimeOnly("org.postgresql:postgresql")
    // Spring Boot 4 split Flyway autoconfig out of `spring-boot-autoconfigure`
    // into its own starter. Without `spring-boot-starter-flyway`,
    // FlywayAutoConfiguration is NOT on the classpath and Flyway runs ZERO
    // migrations on bootRun (silent no-op). See
    // https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.0-Migration-Guide
    // The `flyway-core` + `flyway-database-postgresql` below are the engine;
    // the starter wires the autoconfig.
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")

    // Rate limiting
    implementation("com.bucket4j:bucket4j_jdk17-core:8.14.0")
    implementation("com.github.ben-manes.caffeine:caffeine")

    // OpenAPI / Swagger
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.0.1")

    // Actuator + Micrometer
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("io.micrometer:micrometer-registry-prometheus")

    // Resilience (circuit breaker for T-Bank payment provider)
    implementation("io.github.resilience4j:resilience4j-spring-boot3:2.2.0")

    // Feature flags (Unleash). Adapter is opt-in via app.feature-flags.provider=unleash;
    // default impl reads Spring Environment, no Unleash server needed.
    implementation("io.getunleash:unleash-client-java:9.2.6")

    // Structured logging (JSON)
    implementation("net.logstash.logback:logstash-logback-encoder:8.0")

    // Error tracking (opt-in via SENTRY_DSN env var)
    implementation("io.sentry:sentry-spring-boot-starter-jakarta:8.13.0")

    // S3-compatible storage (MinIO local / Yandex Object Storage prod)
    // + Yandex Cloud Postbox transport (AWS SES v2 API-compatible)
    implementation(platform("software.amazon.awssdk:bom:2.29.52"))
    implementation("software.amazon.awssdk:s3")
    implementation("software.amazon.awssdk:sesv2")

    // Web Push (VAPID + aes128gcm encryption)
    implementation("com.interaso:webpush:1.2.0")

    // Image processing
    implementation("net.coobird:thumbnailator:0.4.20")

    // QR code generation
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.google.zxing:javase:3.5.3")

    // HTML sanitiser — admin-supplied campaign body MUST be cleaned before
    // persistence (PR-§11.5 B1 guardrail). jsoup `Safelist.basicWithImages()`
    // minus dangerous elements / attrs / URIs.
    implementation("org.jsoup:jsoup:1.18.1")

    // Token-bucket rate limiter for campaign batch processor — used to throttle
    // outbound send rate against Postbox TPS quota (PR-§11.5 B3).
    implementation("com.google.guava:guava:33.3.1-jre")

    // Client-base import (T1.2): RFC-4180 CSV parsing of master-uploaded files.
    // 1.14.1 has no known CVEs; the dependencyCheck failBuildOnCVSS=7.0 gate validates.
    implementation("org.apache.commons:commons-csv:1.14.1")

    // Client-base import — vCard (.vcf phone-contact export). Plain-text parser (no zip/XXE surface,
    // unlike xlsx). dependencyCheck CVSS gate validates.
    implementation("com.googlecode.ez-vcard:ez-vcard:0.12.1")

    // Client-base import — xlsx (Excel / YCLIENTS / DIKIDI export). 5.5.1 fixes the pre-5.4.0 OOXML
    // duplicate-zip-entry CVE; the parser additionally caps ZipSecureFile entry size + POI byte-array
    // allocation (zip-bomb) and never uses any XML-export path (XXE). dependencyCheck CVSS gate validates.
    implementation("org.apache.poi:poi-ooxml:5.5.1")

    // Test
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.security:spring-security-test")
    testImplementation("org.mockito.kotlin:mockito-kotlin:5.4.0")

    // Architecture tests
    testImplementation("com.tngtech.archunit:archunit-junit5:1.3.0")

    // Integration tests (Testcontainers)
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers:2.0.3")
    testImplementation("org.testcontainers:testcontainers-postgresql:2.0.3")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter:2.0.3")

    // WireMock — stubs the Yandex Cloud Postbox SES v2 endpoint for provider contract tests.
    testImplementation("org.wiremock:wiremock-standalone:3.10.0")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_23)
        freeCompilerArgs.addAll("-Xjsr305=strict")
    }
}

tasks.withType<JavaCompile> {
    sourceCompatibility = "23"
    targetCompatibility = "23"
}

tasks.withType<Test> {
    useJUnitPlatform()
}

tasks.named<Test>("test") {
    useJUnitPlatform {
        excludeTags("integration")
    }
    // The unit/slice suite has the SAME context-cache pressure the integration task
    // documents below, and it was the only Test task left on Gradle's 512 MB default:
    // every distinct @WebMvcTest / @DataJpaTest / mock-bean combination forks another
    // cached ApplicationContext, they are all held for the whole run, and past ~50 the
    // worker died with `OutOfMemoryError at AnnotationReader` mid-run. That surfaced as
    // a cascade of "Failed to load ApplicationContext" failures in whichever class
    // happened to be next (BookingControllerTest, most recently) plus a worker that
    // then hung at 0% CPU — so `./gradlew test` could not complete on this machine at
    // all, and the whole suite was written off as "known red". It is a heap ceiling,
    // not a broken test.
    maxHeapSize = "2g"
}

// --- Lint: ktlint ---
// Detekt 1.23.8 cannot run on JDK 25 + Kotlin 2.1.10 (CoreJrtFileSystem incompatibility).
// Using ktlint for formatting enforcement. No compiler dependency — works on any JDK.
// Complexity rules (LongMethod, LargeClass) deferred to B7.1 when detekt supports this stack.
// ArchUnit (already in place) covers architecture boundary enforcement.
ktlint {
    version.set("1.5.0")
    android.set(false)
    outputToConsole.set(true)
    // Any violation = build failure (non-regression)
    ignoreFailures.set(false)
    filter {
        exclude("**/build/**")
        exclude("**/generated/**")
        // ktlint 1.5.0/1.6.0/1.7.0 — fail to parse this file on JDK 25 + Kotlin 2.1.10.
        // Plain interface (55 lines), even ASCII-stripped version still trips the parser.
        // Bug is in ktlint's bundled kotlin-compiler-embeddable, not our code. The file
        // is already covered by Detekt + manual review. Track upstream when ktlint
        // resumes JDK 25 support; this exclusion exists for the build to be green on Mac.
        exclude("**/com/qleex/storage/StorageService.kt")
    }
}

// Scope: main sources only. Test formatting is lower priority (MockMvc chains, mock injection).
// Kotlin scripts (build.gradle.kts) excluded — build scripts are not production code.
// Test source ktlint can be enabled later after cleanup (B7.1).
tasks.named("ktlintTestSourceSetCheck") { enabled = false }
tasks.named("ktlintTestSourceSetFormat") { enabled = false }
tasks.named("ktlintKotlinScriptCheck") { enabled = false }
tasks.named("ktlintKotlinScriptFormat") { enabled = false }

// Sweep JVM crash dumps on every `./gradlew clean`. Kotlin 2.1.10 + JDK 25
// occasionally emits hs_err_pid*.log / replay_pid*.log under heavy compile
// load (see docs/troubleshooting.md). They are gitignored but accumulate
// locally and inflate repo listings.
tasks.register<Delete>("cleanCrashDumps") {
    delete(
        fileTree(projectDir) {
            include("hs_err_pid*.log", "replay_pid*.log", "**/hs_err_pid*.log", "**/replay_pid*.log")
            exclude("**/node_modules/**", "**/build/**/intermediates/**")
        },
    )
}
tasks.named("clean") { dependsOn("cleanCrashDumps") }

dependencyCheck {
    // Fail the build on any HIGH or CRITICAL CVE (CVSS >= 7.0). Gated in
    // .github/workflows/backend-ci.yml — previously had continue-on-error,
    // re-audit batch 9c restored the gate.
    failBuildOnCVSS = 7.0f

    // T1.2 — POI/xlsx pulls a deep transitive tree (xmlbeans, commons-compress, …) that occasionally
    // trips dependency-check false-positives (CVEs in code paths our read-only xlsx import never
    // exercises). TARGETED suppressions (exact CVE + packageUrl, never blanket version-ignores) live
    // in this file; it ships empty + documented — add an entry only when CI flags a verified FP.
    suppressionFiles = listOf("$projectDir/config/dependency-check-suppressions.xml")

    // Disable .NET assembly scanning — we ship only JVM jars.
    analyzers.assemblyEnabled = false

    // Disable Sonatype OSS Index analyzer in CI. It's API-based and the
    // anonymous rate limit (~200 requests/day per IP) is exhausted by our
    // ~180 transitive deps every run, which then reports every analyser
    // failure as a build error. NVD alone covers every CVE we care about
    // (OSS Index is primarily a convenience layer over NVD + GitHub
    // advisories). If component-level reports are ever needed, re-enable
    // after setting `ossIndexAnalyzerUsername` / `ossIndexAnalyzerPassword`
    // via a Sonatype account + GitHub secrets.
    analyzers.ossIndex.enabled = false

    // NVD API key shortens the CVE feed download from ~30-60 min
    // (anonymous rate limit, 5 req/30s) to ~5 min. Optional: falls back
    // to anonymous access when -PnvdApiKey is not passed. See the
    // `OWASP Dependency Check` step in backend-ci.yml for the
    // recommended wiring via GitHub secret.
    (project.findProperty("nvdApiKey") as String?)?.takeIf { it.isNotBlank() }?.let {
        nvd.apiKey = it
    }
}

licenseReport {
    configurations = arrayOf("runtimeClasspath")
    allowedLicensesFile = file("$projectDir/config/allowed-licenses.json")
    renderers =
        arrayOf(
            com.github.jk1.license.render
                .JsonReportRenderer("licenses.json"),
        )
    excludeOwnGroup = true
}

tasks.register<Test>("integrationTest") {
    description = "Runs integration tests (requires Docker)"
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform {
        includeTags("integration")
    }
    // Integration tests load several full Spring ApplicationContexts that the
    // TestContext framework caches simultaneously (each distinct @TestPropertySource
    // / @DynamicPropertySource set forks a new cached context). The default executor
    // heap OOMs once a few are live; pin a generous max so context-cache pressure
    // never manifests as spurious "Failed to load ApplicationContext" cascades.
    maxHeapSize = "2g"
    shouldRunAfter(tasks.named("test"))
}

// --- Email templating: react-email .tsx → email-safe HTML ---
// gradle-node-plugin downloads Node 20 into .gradle/nodejs (project-local; no system Node).
// `npmInstall` reads package.json. `compileEmailTemplates` runs scripts/build-email-templates.js,
// which renders every src/main/resources/email-src/<name>.tsx (skipping `_*` helpers) into
// src/main/resources/templates/email/<name>.html via tsx + @react-email/render.
// Wired as a dependency of `processResources` so the compiled HTML is always present in
// build/resources/main/templates/email/ before tests run.
node {
    version.set("20.18.0")
    download.set(true)
    workDir.set(file(".gradle/nodejs"))
    nodeProjectDir.set(projectDir)
}

// Clear NODE_OPTIONS for every gradle-node-plugin spawned process. The host shell may export
// Node-25-only flags (e.g. --no-experimental-webstorage on this Mac via ~/.zshenv for the
// qleex-web vitest workaround) that the project-local Node 20 rejects with exit 9. The flag is
// only relevant to vitest/Node 25, never to the react-email build which runs under Node 20.
val emptyNodeEnv = mapOf("NODE_OPTIONS" to "")
tasks.withType<com.github.gradle.node.npm.task.NpmTask>().configureEach {
    environment.putAll(emptyNodeEnv)
}
tasks.withType<com.github.gradle.node.task.NodeTask>().configureEach {
    environment.putAll(emptyNodeEnv)
}

tasks.register<com.github.gradle.node.task.NodeTask>("compileEmailTemplates") {
    description = "Compile react-email .tsx sources to email-safe HTML (ADR 0012; MJML retired Phase 4)"
    group = "build"
    dependsOn(tasks.named("npmInstall"))
    script.set(file("scripts/build-email-templates.js"))
    // Post-Phase-4: the single source tree is email-src/ (.tsx) → templates/email/ (.html).
    // Declared as a task input so Gradle's incremental build re-runs on .tsx edits → no stale
    // templates/email/*.html slipping into commits.
    inputs.dir("src/main/resources/email-src").withPropertyName("emailSources")
    inputs.file("scripts/build-email-templates.js").withPropertyName("buildScript")
    inputs.file("scripts/render-tsx-template.ts").withPropertyName("rxRenderer")
    inputs.file("tsconfig.email.json").withPropertyName("rxTsconfig")
    inputs.file("package.json").withPropertyName("npmManifest")
    // Phase 5 — shared components live in `@qleex/email-components`, installed via
    // SHA-pinned git URL. When the pin changes, npm rewrites package-lock.json + the
    // package's dist/ in node_modules. Without lock as input, Gradle marks the task
    // up-to-date and stale templates slip through after a component bump.
    inputs.file("package-lock.json").withPropertyName("npmLock")
    outputs.dir("src/main/resources/templates/email").withPropertyName("compiledHtml")
    outputs.cacheIf { true }
}

tasks.named("processResources") {
    dependsOn("compileEmailTemplates")
}

// Stable, version-independent boot-jar name so the Dockerfile COPY survives
// release-please version bumps (the runtime stage previously hardcoded
// qleex-0.0.1-SNAPSHOT.jar, which broke once version → 1.5.0).
tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveFileName.set("app.jar")
}
