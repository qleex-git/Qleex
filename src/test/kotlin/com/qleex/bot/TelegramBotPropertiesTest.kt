package com.qleex.bot

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TelegramBotPropertiesTest {

    @Test
    fun `clientBot isConfigured true when token present`() {
        val props = TelegramBotProperties(
            clientBot = TelegramBotProperties.BotConfig(token = "some-token", username = "Bot"),
        )
        assertTrue(props.clientBot.isConfigured)
    }

    @Test
    fun `clientBot isConfigured false when token blank`() {
        val props = TelegramBotProperties(
            clientBot = TelegramBotProperties.BotConfig(token = "", username = "Bot"),
        )
        assertFalse(props.clientBot.isConfigured)
    }

    @Test
    fun `masterBot defaults to not configured`() {
        val props = TelegramBotProperties()
        assertFalse(props.masterBot.isConfigured)
    }

    @Test
    fun `configFor returns correct config by BotContext`() {
        val clientConfig = TelegramBotProperties.BotConfig(token = "client-token", username = "ClientBot")
        val masterConfig = TelegramBotProperties.BotConfig(token = "master-token", username = "MasterBot")
        val props = TelegramBotProperties(clientBot = clientConfig, masterBot = masterConfig)

        assertEquals(clientConfig, props.configFor(BotContext.CLIENT))
        assertEquals(masterConfig, props.configFor(BotContext.MASTER))
    }
}
