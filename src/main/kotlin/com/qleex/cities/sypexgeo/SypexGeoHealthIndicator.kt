package com.qleex.cities.sypexgeo

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.health.contributor.Health
import org.springframework.boot.health.contributor.HealthIndicator
import org.springframework.boot.health.contributor.Status
import org.springframework.stereotype.Component

/**
 * Surfaces [SypexGeoDatabase] state on `actuator/health/sypexGeo` and via the gauges
 * [SypexGeoDatabase] registers (`sypexgeo_db_loaded`, `sypexgeo_db_age_seconds`,
 * `sypexgeo_db_records`).
 *
 * **Два разных состояния, а не одно** (инцидент 2026-07-30):
 *  - **DOWN** — база НЕ загрузилась или упала с ошибкой. Гео-детекция мертва → это
 *    настоящая неисправность компонента.
 *  - **[STALE]** — база загружена и работает, но старше [SypexGeoProperties.maxAgeDays].
 *    Детекция при этом деградирует постепенно (несколько процентов IP меняют владельца
 *    за квартал), а не отказывает.
 *
 * Почему это важно: `Status.DOWN` у ЛЮБОГО индикатора роняет агрегированный
 * `/actuator/health` в DOWN → docker healthcheck метит контейнер `unhealthy`. На проде
 * 30.07 база перешагнула порог, и бэкенд 8.6 часа висел `unhealthy`, **обслуживая при
 * этом весь трафик**. Индикатор, который красен при живом сервисе, обесценивает сигнал
 * ровно так же, как вечно-красный алерт свежести бэкапа.
 *
 * `STALE` — небазовый статус, поэтому Spring НЕ считает его сбоем при агрегации
 * (в `HealthAggregator` неизвестные статусы упорядочены ниже DOWN/OUT_OF_SERVICE),
 * но он виден и в `/actuator/health/sypexGeo`, и в Prometheus как отдельное значение.
 * Операторам алертить на `sypexgeo_db_age_seconds`, а не на общий health.
 */
@Component("sypexGeo")
@ConditionalOnProperty(prefix = "app.geo.sypexgeo", name = ["enabled"], havingValue = "true", matchIfMissing = true)
class SypexGeoHealthIndicator(
    private val database: SypexGeoDatabase,
    private val properties: SypexGeoProperties,
) : HealthIndicator {

    override fun health(): Health {
        val status = database.status()
        val maxAgeHours = properties.maxAgeDays * 24
        val ageOk = status.ageHours == null || status.ageHours <= maxAgeHours
        val usable = status.loaded && status.lastError == null

        val builder = when {
            !usable -> Health.down()
            ageOk -> Health.up()
            else -> Health.status(STALE)
        }

        return builder
            .withDetail("loaded", status.loaded)
            .withDetail("dbPath", status.dbPath)
            .withDetail("builtAt", status.builtAt?.toString() ?: "unknown")
            .withDetail("ageHours", status.ageHours ?: -1)
            .withDetail("recordCount", status.recordCount)
            .withDetail("fileSize", status.fileSize)
            .withDetail("maxAgeHours", maxAgeHours)
            .withDetail("lastError", status.lastError ?: "")
            .build()
    }

    companion object {
        /** База работает, но устарела — деградация, не отказ. Не роняет агрегированный health. */
        val STALE: Status = Status("STALE", "Geo database is usable but older than the configured max age")
    }
}
