package com.qleex.cities.sypexgeo

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Configuration

/**
 * Wires [SypexGeoProperties] and [GeoIpProperties] into the Spring context.
 *
 * The actual @Component beans ([SypexGeoDatabase], [SypexGeoHealthIndicator],
 * [HmacIpHasher], [GeoIpResolver]) are package-local and self-register; this
 * class exists solely to enable property binding in one place.
 */
@Configuration
@EnableConfigurationProperties(SypexGeoProperties::class, GeoIpProperties::class)
class SypexGeoConfig
