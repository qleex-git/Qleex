package com.qleex.config

import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableAsync

/**
 * Включает поддержку @Async.
 * С spring.threads.virtual.enabled=true Spring Boot автоматически
 * настраивает AsyncTaskExecutor на virtual threads — явный bean не нужен.
 */
@Configuration
@EnableAsync
class AsyncConfig
