package com.qleex.masters.enums

/**
 * Master tax status declared during signup wizard. Drives the booking
 * pre-confirm disclosure (ЗоЗПП ст.10) — клиент видит, кто оказывает услугу
 * и в какой налоговой форме.
 *
 * Mapping to actual tax behaviour:
 * - **NOT_SET** — wizard not completed; master не показывается в каталоге
 *   и не может принимать бронирования (через гейт в `MasterCatalogService`).
 * - **NPD** — самозанятый по 422-ФЗ. Лимит дохода 2 400 000 ₽/год.
 *   Чек выпускается мастером в «Мой налог» в момент получения оплаты.
 *   Ставки 4%/6% (от физ./юр.лиц).
 * - **IP** — индивидуальный предприниматель (УСН/ОСНО/патент). Чеки через
 *   ККТ или агентскую схему. Платформа в чеке указывается как агент с
 *   тегами 1057/1222 при необходимости.
 * - **OOO** — юридическое лицо (ООО, АО). Чеки через ККТ или агентскую
 *   схему. Чаще для салонов.
 *
 * Once set, change of tax_status requires admin approval (audit reasons —
 * налоговые проверки опираются на исторические данные).
 */
enum class TaxStatus {
    NOT_SET,
    NPD,
    IP,
    OOO,
}
