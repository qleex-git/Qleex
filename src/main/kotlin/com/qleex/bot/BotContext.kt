package com.qleex.bot

import com.qleex.auth.AccountContext

enum class BotContext {
    CLIENT, MASTER;

    fun toAccountContext(): AccountContext = when (this) {
        CLIENT -> AccountContext.CLIENT
        MASTER -> AccountContext.MASTER
    }

    companion object {
        fun fromAccountContext(ctx: AccountContext): BotContext = when (ctx) {
            AccountContext.CLIENT -> CLIENT
            AccountContext.MASTER -> MASTER
        }
    }
}
