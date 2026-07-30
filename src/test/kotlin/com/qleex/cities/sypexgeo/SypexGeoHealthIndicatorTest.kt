package com.qleex.cities.sypexgeo

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.boot.health.actuate.endpoint.HttpCodeStatusMapper
import org.springframework.boot.health.actuate.endpoint.SimpleHttpCodeStatusMapper
import org.springframework.boot.health.actuate.endpoint.SimpleStatusAggregator
import org.springframework.boot.health.contributor.Status
import java.time.Instant

/**
 * Инцидент 2026-07-30: база SypexGeo, собранная 30.04, перешагнула `max-age-days: 90`,
 * индикатор ушёл в DOWN → агрегированный `/actuator/health` = DOWN → docker healthcheck
 * пометил контейнер `unhealthy` на 8.6 часа, **при том что приложение обслуживало весь
 * трафик**. Гео-детекция при устаревшей базе деградирует, а не отказывает.
 *
 * Тест держит РАЗДЕЛЕНИЕ двух состояний и — главное — доказывает, что STALE не роняет
 * агрегат и не превращается в 503. Проверяется реальными классами Spring
 * (`SimpleStatusAggregator` / `SimpleHttpCodeStatusMapper`), а не рассуждением о них.
 */
class SypexGeoHealthIndicatorTest {

    private val properties = SypexGeoProperties(maxAgeDays = 90)

    private fun indicatorWith(
        loaded: Boolean = true,
        ageHours: Long? = 24,
        lastError: String? = null,
    ): SypexGeoHealthIndicator {
        val db = mock<SypexGeoDatabase>()
        whenever(db.status()).thenReturn(
            SypexGeoDatabase.Status(
                loaded = loaded,
                dbPath = "/etc/sypexgeo/SxGeoCity.dat",
                builtAt = Instant.parse("2026-05-18T19:46:57Z"),
                ageHours = ageHours,
                recordCount = 5_995_449,
                fileSize = 38_788_568,
                lastError = lastError,
            ),
        )
        return SypexGeoHealthIndicator(db, properties)
    }

    @Test
    fun `свежая база — UP`() {
        assertThat(indicatorWith(ageHours = 24).health().status).isEqualTo(Status.UP)
    }

    @Test
    fun `устаревшая база — STALE, а НЕ DOWN`() {
        val health = indicatorWith(ageHours = 91 * 24).health()
        assertThat(health.status).isEqualTo(SypexGeoHealthIndicator.STALE)
        assertThat(health.status).isNotEqualTo(Status.DOWN)
        // Детали обязаны объяснить оператору, почему статус нестандартный.
        assertThat(health.details["ageHours"]).isEqualTo(91L * 24)
        assertThat(health.details["maxAgeHours"]).isEqualTo(90L * 24)
    }

    @Test
    fun `база не загрузилась — DOWN (это настоящий отказ)`() {
        assertThat(indicatorWith(loaded = false).health().status).isEqualTo(Status.DOWN)
    }

    @Test
    fun `ошибка чтения — DOWN даже при свежей базе`() {
        assertThat(indicatorWith(lastError = "checksum mismatch").health().status).isEqualTo(Status.DOWN)
    }

    @Test
    fun `STALE не роняет агрегированный health — суть инцидента`() {
        val aggregator = SimpleStatusAggregator()
        val aggregate = aggregator.getAggregateStatus(
            setOf(Status.UP, SypexGeoHealthIndicator.STALE),
        )
        assertThat(aggregate).isEqualTo(Status.UP)
    }

    @Test
    fun `STALE не превращается в 503 — docker healthcheck остаётся зелёным`() {
        val mapper: HttpCodeStatusMapper = SimpleHttpCodeStatusMapper()
        assertThat(mapper.getStatusCode(SypexGeoHealthIndicator.STALE)).isEqualTo(200)
        // Контроль: настоящий отказ по-прежнему обязан давать 503.
        assertThat(mapper.getStatusCode(Status.DOWN)).isEqualTo(503)
    }

    @Test
    fun `DOWN всё ещё роняет агрегат — защита от чрезмерного смягчения`() {
        val aggregator = SimpleStatusAggregator()
        assertThat(aggregator.getAggregateStatus(setOf(Status.UP, Status.DOWN))).isEqualTo(Status.DOWN)
    }
}
