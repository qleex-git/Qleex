package com.qleex.bot

import com.qleex.auth.telegram.TelegramLoginService
import com.qleex.users.repository.TelegramLinkTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
@EnableConfigurationProperties(TelegramBotProperties::class)
class TelegramBotConfig(private val props: TelegramBotProperties) {

    @Bean("clientBotClient")
    fun clientBotClient(): TelegramBotClient =
        TelegramBotClient(props.clientBot.token)

    @Bean("masterBotClient")
    fun masterBotClient(): TelegramBotClient =
        TelegramBotClient(props.masterBot.token)

    @Bean("clientUpdateHandler")
    fun clientUpdateHandler(
        @Qualifier("clientBotClient") botClient: TelegramBotClient,
        userRepository: UserRepository,
        userAuthIdentityRepository: UserAuthIdentityRepository,
        telegramLinkTokenRepository: TelegramLinkTokenRepository,
        telegramLoginService: TelegramLoginService?,
    ): TelegramUpdateHandler = TelegramUpdateHandler(
        botContext = BotContext.CLIENT,
        telegramBotClient = botClient,
        userRepository = userRepository,
        userAuthIdentityRepository = userAuthIdentityRepository,
        telegramLinkTokenRepository = telegramLinkTokenRepository,
        miniAppUrl = props.clientBot.miniAppUrl,
        telegramLoginService = telegramLoginService,
    )

    @Bean("masterUpdateHandler")
    fun masterUpdateHandler(
        @Qualifier("masterBotClient") botClient: TelegramBotClient,
        userRepository: UserRepository,
        userAuthIdentityRepository: UserAuthIdentityRepository,
        telegramLinkTokenRepository: TelegramLinkTokenRepository,
        telegramLoginService: TelegramLoginService?,
    ): TelegramUpdateHandler = TelegramUpdateHandler(
        botContext = BotContext.MASTER,
        telegramBotClient = botClient,
        userRepository = userRepository,
        userAuthIdentityRepository = userAuthIdentityRepository,
        telegramLinkTokenRepository = telegramLinkTokenRepository,
        miniAppUrl = props.masterBot.miniAppUrl,
        telegramLoginService = telegramLoginService,
    )

    @Bean
    fun clientPollerRunner(
        @Qualifier("clientBotClient") botClient: TelegramBotClient,
        @Qualifier("clientUpdateHandler") handler: TelegramUpdateHandler,
    ) = ApplicationRunner {
        TelegramUpdatePoller.startPolling("client-bot-poller", botClient, handler)
    }

    @Bean
    fun masterPollerRunner(
        @Qualifier("masterBotClient") botClient: TelegramBotClient,
        @Qualifier("masterUpdateHandler") handler: TelegramUpdateHandler,
    ) = ApplicationRunner {
        TelegramUpdatePoller.startPolling("master-bot-poller", botClient, handler)
    }
}
