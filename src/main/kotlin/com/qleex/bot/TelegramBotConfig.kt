package com.qleex.bot

import com.qleex.auth.telegram.TelegramLoginService
import com.qleex.users.repository.TelegramLinkTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import io.github.resilience4j.bulkhead.BulkheadRegistry
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry
import io.github.resilience4j.ratelimiter.RateLimiterRegistry
import io.github.resilience4j.retry.RetryRegistry
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
@EnableConfigurationProperties(TelegramBotProperties::class)
class TelegramBotConfig(private val props: TelegramBotProperties) {

    @Bean("clientBotClient")
    fun clientBotClient(
        cbRegistry: CircuitBreakerRegistry,
        bulkheadRegistry: BulkheadRegistry,
        retryRegistry: RetryRegistry,
        rateLimiterRegistry: RateLimiterRegistry,
    ): TelegramBotClient =
        TelegramBotClient(props.clientBot.token, cbRegistry, bulkheadRegistry, retryRegistry, rateLimiterRegistry)

    @Bean("masterBotClient")
    fun masterBotClient(
        cbRegistry: CircuitBreakerRegistry,
        bulkheadRegistry: BulkheadRegistry,
        retryRegistry: RetryRegistry,
        rateLimiterRegistry: RateLimiterRegistry,
    ): TelegramBotClient =
        TelegramBotClient(props.masterBot.token, cbRegistry, bulkheadRegistry, retryRegistry, rateLimiterRegistry)

    @Bean("clientUpdateHandler")
    fun clientUpdateHandler(
        @Qualifier("clientBotClient") botClient: TelegramBotClient,
        userRepository: UserRepository,
        userAuthIdentityRepository: UserAuthIdentityRepository,
        telegramLinkTokenRepository: TelegramLinkTokenRepository,
        telegramLoginService: TelegramLoginService?,
        identityManagementService: com.qleex.auth.identity.IdentityManagementService?,
        auditService: com.qleex.audit.AuditService,
        clock: java.time.Clock,
    ): TelegramUpdateHandler = TelegramUpdateHandler(
        botContext = BotContext.CLIENT,
        telegramBotClient = botClient,
        userRepository = userRepository,
        userAuthIdentityRepository = userAuthIdentityRepository,
        telegramLinkTokenRepository = telegramLinkTokenRepository,
        miniAppUrl = props.clientBot.miniAppUrl,
        telegramLoginService = telegramLoginService,
        clock = clock,
        identityManagementService = identityManagementService,
        auditService = auditService,
    )

    @Bean("masterUpdateHandler")
    fun masterUpdateHandler(
        @Qualifier("masterBotClient") botClient: TelegramBotClient,
        userRepository: UserRepository,
        userAuthIdentityRepository: UserAuthIdentityRepository,
        telegramLinkTokenRepository: TelegramLinkTokenRepository,
        telegramLoginService: TelegramLoginService?,
        identityManagementService: com.qleex.auth.identity.IdentityManagementService?,
        auditService: com.qleex.audit.AuditService,
        clock: java.time.Clock,
    ): TelegramUpdateHandler = TelegramUpdateHandler(
        botContext = BotContext.MASTER,
        telegramBotClient = botClient,
        userRepository = userRepository,
        userAuthIdentityRepository = userAuthIdentityRepository,
        telegramLinkTokenRepository = telegramLinkTokenRepository,
        miniAppUrl = props.masterBot.miniAppUrl,
        telegramLoginService = telegramLoginService,
        clock = clock,
        identityManagementService = identityManagementService,
        auditService = auditService,
    )

    @Bean
    fun clientPollerRunner(
        @Qualifier("clientBotClient") botClient: TelegramBotClient,
        @Qualifier("clientUpdateHandler") handler: TelegramUpdateHandler,
        leaderElection: BotPollerLeaderElection,
        offsetStore: RedisBotOffsetStore,
    ) = ApplicationRunner {
        val name = "client-bot-poller"
        leaderElection.register(name)
        TelegramUpdatePoller.startPolling(
            threadName = name,
            botClient = botClient,
            handler = handler,
            isLeader = { leaderElection.isLeader(name) },
            offsetStore = offsetStore,
        )
    }

    @Bean
    fun masterPollerRunner(
        @Qualifier("masterBotClient") botClient: TelegramBotClient,
        @Qualifier("masterUpdateHandler") handler: TelegramUpdateHandler,
        leaderElection: BotPollerLeaderElection,
        offsetStore: RedisBotOffsetStore,
    ) = ApplicationRunner {
        val name = "master-bot-poller"
        leaderElection.register(name)
        TelegramUpdatePoller.startPolling(
            threadName = name,
            botClient = botClient,
            handler = handler,
            isLeader = { leaderElection.isLeader(name) },
            offsetStore = offsetStore,
        )
    }
}
