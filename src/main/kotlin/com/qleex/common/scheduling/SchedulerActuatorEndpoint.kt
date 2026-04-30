package com.qleex.common.scheduling

import org.springframework.boot.actuate.endpoint.annotation.Endpoint
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation
import org.springframework.boot.actuate.endpoint.annotation.Selector
import org.springframework.stereotype.Component

/**
 * Spring Boot Actuator endpoint at `/actuator/schedulers`.
 *
 * GET /actuator/schedulers           → list of all scheduler statuses
 * GET /actuator/schedulers/{name}    → one scheduler by name (404 if unknown)
 *
 * To enable, add `schedulers` to
 *   management.endpoints.web.exposure.include
 *
 * already done in src/main/resources/application.yml.
 *
 * Auth: same as other actuator endpoints — protected by SecurityConfig
 * (currently `permitAll` for /actuator/health, /actuator/prometheus,
 * /actuator/info; everything else requires auth — verify before
 * exposing publicly).
 */
@Component
@Endpoint(id = "schedulers")
class SchedulerActuatorEndpoint(
    private val registry: SchedulerRegistry,
) {

    @ReadOperation
    fun list(): SchedulersResponse {
        val all = registry.snapshot()
        return SchedulersResponse(
            count = all.size,
            schedulers = all,
        )
    }

    @ReadOperation
    fun byName(@Selector name: String): JobStatus? = registry.get(name)
}

data class SchedulersResponse(
    val count: Int,
    val schedulers: List<JobStatus>,
)
