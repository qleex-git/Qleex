package com.qleex.fns

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Configuration

/**
 * Wires [FnsNpdProperties] into the Spring context.
 *
 * The @Service beans ([FnsNpdStatusAdapter], [FnsNpdPartnerService],
 * [FnsNpdPartnerController]) self-register through component scanning.
 */
@Configuration
@EnableConfigurationProperties(FnsNpdProperties::class)
class FnsNpdConfig
