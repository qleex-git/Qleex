package com.qleex.common.config

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.config.BeanFactoryPostProcessor
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.context.annotation.Configuration

/**
 * Forces `entityManagerFactory` to depend on `flyway` so Hibernate's EMF
 * bootstrap waits for Flyway migrations to finish before opening its
 * schema-probe transaction.
 *
 * # Why this is needed
 *
 * Spring Boot 3's `spring-boot-autoconfigure` shipped a
 * `FlywaySchemaManagementProvider` that hooked into the JPA autoconfig and
 * added `@DependsOn(flyway)` on the EMF bean automatically. That kept the
 * EMF from racing Flyway during startup.
 *
 * Spring Boot 4 modularised autoconfig out of `spring-boot-autoconfigure`
 * into `spring-boot-starter-flyway`. The starter wires
 * `FlywayMigrationInitializer` correctly but **does NOT** add the
 * `@DependsOn` link on the EMF (as of 4.0.3 / Flyway 11.14.1). Without
 * that link, Hibernate opens a `SELECT FROM pg_namespace` schema-probe
 * transaction at startup that runs IN PARALLEL with Flyway's migration
 * stream.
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
 * # Fix
 *
 * Register a [BeanFactoryPostProcessor] that adds `flyway` to the EMF
 * bean's `dependsOn` list. This is the same wiring SB3's autoconfig did
 * implicitly. Re-runnable, idempotent — if the SB4 starter ever fixes
 * this upstream, this no-op'd add will be safe to leave in.
 *
 * # Why a BFPP and not @DependsOn on a @Bean
 *
 * The EMF bean is created by `JpaBaseConfiguration.entityManagerFactory()`
 * inside `spring-boot-jpa`. We don't control that bean definition.
 * A `BeanFactoryPostProcessor` runs BEFORE bean instantiation, sees the
 * bean definition registered by autoconfig, and can mutate its
 * `dependsOn` array. This is the standard escape hatch for "I need to
 * add @DependsOn to a bean I didn't author."
 *
 * # When to remove
 *
 * Track `https://github.com/spring-projects/spring-boot/issues` for a
 * SB4 fix that restores the SB3 behaviour. When `spring-boot-starter-flyway`
 * (version > 4.0.3) ships with the @DependsOn auto-wiring, this class
 * becomes redundant and can be deleted.
 */
@Configuration
class JpaFlywayOrderingConfig : BeanFactoryPostProcessor {

    private val log = LoggerFactory.getLogger(JpaFlywayOrderingConfig::class.java)

    override fun postProcessBeanFactory(beanFactory: ConfigurableListableBeanFactory) {
        // Only act if both beans are registered. If Flyway is absent (test
        // profile without the starter, etc.) we silently skip — there's no
        // race to prevent. If the EMF bean is named differently in a future
        // SB4 revision, we log a warning so the operator notices.
        val flywayBeanName = "flyway"
        val emfBeanName = "entityManagerFactory"

        if (!beanFactory.containsBeanDefinition(flywayBeanName)) {
            log.debug(
                "JpaFlywayOrderingConfig: no '{}' bean registered — skipping @DependsOn wiring",
                flywayBeanName,
            )
            return
        }
        if (!beanFactory.containsBeanDefinition(emfBeanName)) {
            log.warn(
                "JpaFlywayOrderingConfig: '{}' bean not found — Hibernate/Flyway race remains possible. " +
                    "Check whether Spring Boot 4 renamed the EMF bean.",
                emfBeanName,
            )
            return
        }

        val emfDef = beanFactory.getBeanDefinition(emfBeanName)
        val existingDeps = emfDef.dependsOn?.toMutableList() ?: mutableListOf()
        if (flywayBeanName in existingDeps) {
            log.debug("JpaFlywayOrderingConfig: '{}' already depends on '{}' — no-op", emfBeanName, flywayBeanName)
            return
        }
        existingDeps.add(flywayBeanName)
        emfDef.setDependsOn(*existingDeps.toTypedArray())
        log.info(
            "JpaFlywayOrderingConfig: added @DependsOn('{}') to '{}' (workaround for SB4 starter not auto-wiring)",
            flywayBeanName, emfBeanName,
        )
    }
}
