# Third-Party Notices — Qleex Backend

This document lists third-party software included in or used by this project,
along with their respective licenses. All libraries are used as unmodified
external dependencies unless noted otherwise.

---

## Permissive (MIT / Apache-2.0 / BSD / ISC)

These require preserving copyright notices and license text but impose no
restrictions on proprietary use.

| Library | Version | License |
|---|---|---|
| Spring Boot | 4.0.3 | Apache-2.0 |
| Spring Framework | 7.0.5 | Apache-2.0 |
| Spring Security | 7.x | Apache-2.0 |
| Spring Data JPA / Redis | 4.x | Apache-2.0 |
| Kotlin stdlib / reflect | 2.1.10 | Apache-2.0 |
| Jackson (tools.jackson) | 3.x | Apache-2.0 |
| jjwt-api / jjwt-impl / jjwt-jackson | 0.12.6 | Apache-2.0 |
| nimbus-jose-jwt | 10.0.1 | Apache-2.0 |
| Flyway Core / PostgreSQL | 11.x | Apache-2.0 |
| Bucket4j | 8.14.0 | Apache-2.0 |
| springdoc-openapi | 3.0.1 | Apache-2.0 |
| Micrometer / Prometheus | 1.x | Apache-2.0 |
| AWS SDK v2 (S3) | 2.29.52 | Apache-2.0 |
| Caffeine | 3.x | Apache-2.0 |
| HikariCP | 6.x | Apache-2.0 |
| Apache Tomcat Embed | 11.x | Apache-2.0 |
| logstash-logback-encoder | 8.0 | Apache-2.0 |
| Sentry Spring Boot | 8.13.0 | MIT |
| thumbnailator | 0.4.20 | MIT |
| PostgreSQL JDBC | 42.x | BSD-2-Clause |
| SLF4J API | 2.0.x | MIT |
| Testcontainers (test only) | 2.0.3 | MIT |
| Mockito (test only) | 5.x | MIT |
| Mockito-Kotlin (test only) | 5.4.0 | MIT |

---

## LGPL / EPL — Review Required

These are used as unmodified external libraries. LGPL permits proprietary use
when the library is not modified and can be replaced by end users. EPL-2.0
with the Classpath Exception (used by Jakarta EE APIs) allows linking from
proprietary code without copyleft propagation.

| Library | Version | License | Notes |
|---|---|---|---|
| Logback Classic | 1.5.32 | EPL-1.0 / LGPL-2.1 | Transitive via Spring Boot; unmodified; default Spring logging |
| Logback Core | 1.5.32 | EPL-1.0 / LGPL-2.1 | Transitive via Spring Boot; unmodified |
| jakarta.persistence-api | 3.2.0 | EPL-2.0 + Classpath Exception | Classpath Exception permits proprietary use |
| jakarta.transaction-api | 2.0.1 | EPL-2.0 + Classpath Exception | Same as above |
| jakarta.annotation-api | 3.0.0 | EPL-2.0 + Classpath Exception | Same as above |
| Hibernate ORM | 7.x | LGPL-2.1 | Transitive via Spring Data JPA; unmodified; standard ORM |
| JUnit 5 (test only) | 5.x | EPL-2.0 | Test-only; not distributed with production artifact |

**Assessment:** Acceptable. Libraries are used without modification as external
JARs. LGPL dynamic-linking exception applies. EPL Classpath Exception explicitly
permits proprietary linking.

---

## License Allowlist (policy)

```
Allowed:      MIT, Apache-2.0, BSD-2-Clause, BSD-3-Clause, ISC, 0BSD
Review:       LGPL-2.1, LGPL-3.0, MPL-2.0, EPL-2.0, FSL-1.1-*
Banned:       GPL-2.0, GPL-3.0, AGPL-3.0, SSPL
```

Last updated: 2026-03-07
