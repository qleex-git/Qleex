package com.qleex.common.config

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.jsontype.BasicPolymorphicTypeValidator
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.KotlinModule
import org.slf4j.LoggerFactory
import org.springframework.cache.Cache
import org.springframework.cache.annotation.CachingConfigurer
import org.springframework.cache.annotation.EnableCaching
import org.springframework.cache.interceptor.CacheErrorHandler
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.cache.RedisCacheConfiguration
import org.springframework.data.redis.cache.RedisCacheManager
import org.springframework.data.redis.connection.RedisConnectionFactory
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer
import org.springframework.data.redis.serializer.RedisSerializationContext
import java.time.Duration

@Configuration
@EnableCaching
class CacheConfig(
    private val connectionFactory: RedisConnectionFactory,
) : CachingConfigurer {

    override fun errorHandler(): CacheErrorHandler = ResilientCacheErrorHandler()

    @Bean
    @Suppress("DEPRECATION")
    override fun cacheManager(): RedisCacheManager {
        val mapper = ObjectMapper()
            .registerModule(JavaTimeModule())
            .registerModule(KotlinModule.Builder().build())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
        val ptv = BasicPolymorphicTypeValidator.builder()
            .allowIfBaseType("com.qleex.")
            .allowIfBaseType("java.util.")
            .allowIfBaseType("java.time.")
            .allowIfBaseType("kotlin.")
            .build()
        mapper.activateDefaultTyping(ptv, ObjectMapper.DefaultTyping.NON_FINAL)

        val defaultConfig = RedisCacheConfiguration.defaultCacheConfig()
            .entryTtl(Duration.ofSeconds(60))
            .serializeValuesWith(
                RedisSerializationContext.SerializationPair.fromSerializer(
                    GenericJackson2JsonRedisSerializer(mapper)
                )
            )

        return RedisCacheManager.builder(connectionFactory)
            .cacheDefaults(defaultConfig)
            .withCacheConfiguration("masters-list", defaultConfig.entryTtl(Duration.ofSeconds(60)))
            .withCacheConfiguration("master-profile", defaultConfig.entryTtl(Duration.ofSeconds(60)))
            .withCacheConfiguration("any-master-slots", defaultConfig.entryTtl(Duration.ofSeconds(60)))
            // Slot-accurate availability catalog. Shorter TTL than the plain
            // catalog because a single booking can invalidate a free slot — 30s
            // bounds staleness while still absorbing repeated identical filters.
            .withCacheConfiguration("masters-availability", defaultConfig.entryTtl(Duration.ofSeconds(30)))
            .withCacheConfiguration("master-profile-slug", defaultConfig.entryTtl(Duration.ofSeconds(60)))
            .withCacheConfiguration("consent-mode", defaultConfig.entryTtl(Duration.ofMinutes(5)))
            .withCacheConfiguration("landmark-lookup", defaultConfig.entryTtl(Duration.ofHours(24)))
            // Catalog-filter option lists (metro / district). Seed data is
            // effectively immutable → long TTL.
            .withCacheConfiguration("landmark-options", defaultConfig.entryTtl(Duration.ofHours(24)))
            // SEO landing fact blocks (city / category / city×category supply,
            // price and rating aggregates). Supply statistics move on the order
            // of days, and every city × category is a crawlable URL, so a long
            // TTL is what keeps the long tail off the DB. 10 min is short enough
            // that a newly approved master shows up within one crawl cycle.
            .withCacheConfiguration("landing-aggregates", defaultConfig.entryTtl(Duration.ofMinutes(10)))
            .build()
    }

    private class ResilientCacheErrorHandler : CacheErrorHandler {
        private val log = LoggerFactory.getLogger(ResilientCacheErrorHandler::class.java)

        override fun handleCacheGetError(ex: RuntimeException, cache: Cache, key: Any) {
            log.warn("Cache GET error [{}::{}]: {}", cache.name, key, ex.message)
        }

        override fun handleCachePutError(ex: RuntimeException, cache: Cache, key: Any, value: Any?) {
            log.warn("Cache PUT error [{}::{}]: {}", cache.name, key, ex.message)
        }

        override fun handleCacheEvictError(ex: RuntimeException, cache: Cache, key: Any) {
            log.warn("Cache EVICT error [{}::{}]: {}", cache.name, key, ex.message)
        }

        override fun handleCacheClearError(ex: RuntimeException, cache: Cache) {
            log.warn("Cache CLEAR error [{}]: {}", cache.name, ex.message)
        }
    }
}
