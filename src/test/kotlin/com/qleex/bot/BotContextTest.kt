package com.qleex.bot

import com.qleex.auth.AccountContext
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class BotContextTest {

    @Test
    fun `CLIENT toAccountContext returns AccountContext CLIENT`() {
        assertEquals(AccountContext.CLIENT, BotContext.CLIENT.toAccountContext())
    }

    @Test
    fun `MASTER toAccountContext returns AccountContext MASTER`() {
        assertEquals(AccountContext.MASTER, BotContext.MASTER.toAccountContext())
    }

    @Test
    fun `fromAccountContext CLIENT returns BotContext CLIENT`() {
        assertEquals(BotContext.CLIENT, BotContext.fromAccountContext(AccountContext.CLIENT))
    }

    @Test
    fun `fromAccountContext MASTER returns BotContext MASTER`() {
        assertEquals(BotContext.MASTER, BotContext.fromAccountContext(AccountContext.MASTER))
    }
}
