package com.qleex.finance.enums

/**
 * Beauty-first expense buckets (stored as TEXT + CHECK). Out-of-the-box presets a master actually
 * uses; `OTHER` covers anything else (the note carries the specifics) so the product never forces a
 * full chart-of-accounts. Used in the P&L: чистая прибыль = доход − материалы(COGS) − расходы.
 */
enum class ExpenseCategory {
    MATERIALS, // расходники партией (закуп не через склад)
    RENT, // аренда места / кресла
    EDUCATION, // обучение
    MARKETING, // реклама / продвижение
    TAX, // налоги / взносы
    OTHER,
}
