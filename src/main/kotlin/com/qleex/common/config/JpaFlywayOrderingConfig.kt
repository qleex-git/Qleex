package com.qleex.common.config

import org.flywaydb.database.postgresql.PostgreSQLConfigurationExtension
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.config.BeanFactoryPostProcessor
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * Forces `entityManagerFactory` to depend on `flywayInitializer` so
 * Hibernate's EMF bootstrap waits for Flyway migrations to finish before
 * opening its schema-probe transaction.
 *
 * # Why this is needed
 *
 * Spring Boot 3's `spring-boot-autoconfigure` shipped a
 * `FlywaySchemaManagementProvider` that hooked into the JPA autoconfig and
 * added `@DependsOn(flywayInitializer)` on the EMF bean automatically.
 * That kept the EMF from racing Flyway during startup.
 *
 * Spring Boot 4 modularised autoconfig out of `spring-boot-autoconfigure`
 * into `spring-boot-starter-flyway`. The starter wires
 * `FlywayMigrationInitializer` correctly but **does NOT** add the
 * `@DependsOn` link on the EMF (as of 4.0.3 / Flyway 11.14.1). Without
 * that link, Hibernate opens a `SELECT COUNT(*) FROM pg_namespace`
 * schema-probe transaction at startup that runs IN PARALLEL with Flyway's
 * migration stream.
 *
 * The race is benign for transactional migrations (Postgres MVCC sorts it
 * out) but **deadlocks indefinitely** on `CREATE INDEX CONCURRENTLY`:
 * CONCURRENTLY runs out-of-transaction, but it cannot proceed while any
 * other transaction (Hibernate's idle-in-tx probe) holds a virtualxid
 * lock visible to the index builder. Symptom: bootRun hangs at the first
 * V*.sql containing `CREATE INDEX CONCURRENTLY`, with two Postgres PIDs:
 *  - `idle in transaction` running `SELECT COUNT(*) FROM pg_namespace`
 *  - `active` running the CONCURRENTLY index build
 *
 * # Why `flywayInitializer`, not `flyway`
 *
 * `flyway` is just the `Flyway` core object — it exists before any
 * migration runs. `flywayInitializer` is the `FlywayMigrationInitializer`
 * whose `afterPropertiesSet()` actually invokes `flyway.migrate()`.
 * Depending on the wrong one makes EMF wait for the bean's *existence*,
 * not its *initialization*, which doesn't block the race.
 *
 * # Why a static `@Bean` factory (not `@Configuration implements BFPP`)
 *
 * `@Configuration` classes that *also* implement `BeanFactoryPostProcessor`
 * are NOT reliably picked up — Spring scans for @Configuration during
 * its refresh phase, but BFPPs need to be registered BEFORE that scan.
 * The class would be detected too late and the postProcessBeanFactory
 * callback would never fire. The canonical fix is a `static @Bean`
 * method returning the BFPP — Spring detects @Bean methods on
 * @Configuration classes early, and `static` keeps the BFPP independent
 * of the enclosing class's lifecycle.
 *
 * # When to remove
 *
 * Track `https://github.com/spring-projects/spring-boot/issues` for a
 * SB4 fix that restores the SB3 behaviour. When `spring-boot-starter-flyway`
 * (version > 4.0.3) ships with the @DependsOn auto-wiring, this class
 * becomes redundant and can be deleted.
 */
@Configuration
class JpaFlywayOrderingConfig {

    /**
     * Acquire Flyway's PostgreSQL advisory lock OUTSIDE a transaction.
     *
     * The default keeps a session "idle in transaction" while migrations
     * run, which deadlocks on `CREATE INDEX CONCURRENTLY` (V57_0*): CIC
     * waits forever on a virtualxid lock held by the advisory-lock
     * session, and that session can't commit until migrations finish —
     * fatal circular wait. Symptom: TWO Postgres PIDs from the JDBC
     * driver, one `idle in transaction` running `SELECT COUNT(*) FROM
     * pg_namespace`, the other `active` running the CIC statement.
     *
     * Only surfaces on a fresh DB (testcontainers, CI from-scratch).
     * `bootRun` against the persistent dev Postgres skips V57_0* (already
     * applied) so it never hits the deadlock — that's why this slipped
     * through earlier.
     *
     * Spring Boot 4's [FlywayProperties] does not expose this
     * PostgreSQL-specific setting, so we configure it via a customizer
     * that mutates the underlying [PostgreSQLConfigurationExtension].
     */
    @Bean
    fun postgresqlNonTransactionalLockCustomizer(): FlywayConfigurationCustomizer = FlywayConfigurationCustomizer {
        it.pluginRegister
            .getPlugin(PostgreSQLConfigurationExtension::class.java)
            .isTransactionalLock = false
    }

    companion object {
        private val log = LoggerFactory.getLogger(JpaFlywayOrderingConfig::class.java)

        // Must be static (@JvmStatic) — see class KDoc. Non-static @Bean for a
        // BFPP forces Spring to instantiate the enclosing @Configuration class
        // before the BFPP can register, defeating the early-phase intent.
        @Bean
        @JvmStatic
        fun jpaFlywayOrderingPostProcessor(): BeanFactoryPostProcessor = BeanFactoryPostProcessor { beanFactory ->
            val flywayInitializerBeanName = "flywayInitializer"
            val emfBeanName = "entityManagerFactory"

            if (!beanFactory.containsBeanDefinition(flywayInitializerBeanName)) {
                log.debug(
                    "JpaFlywayOrderingConfig: no '{}' bean — skipping",
                    flywayInitializerBeanName,
                )
                return@BeanFactoryPostProcessor
            }
            if (!beanFactory.containsBeanDefinition(emfBeanName)) {
                log.warn(
                    "JpaFlywayOrderingConfig: '{}' bean not found — Hibernate/Flyway race possible. " +
                        "Check if Spring Boot 4 renamed the EMF bean.",
                    emfBeanName,
                )
                return@BeanFactoryPostProcessor
            }

            val emfDef = beanFactory.getBeanDefinition(emfBeanName)
            val existingDeps = emfDef.dependsOn?.toMutableList() ?: mutableListOf()
            if (flywayInitializerBeanName in existingDeps) return@BeanFactoryPostProcessor

            existingDeps.add(flywayInitializerBeanName)
            emfDef.setDependsOn(*existingDeps.toTypedArray())
            log.info(
                "JpaFlywayOrderingConfig: added @DependsOn('{}') to '{}' (SB4 starter does not auto-wire this)",
                flywayInitializerBeanName, emfBeanName,
            )
        }
    }
}
