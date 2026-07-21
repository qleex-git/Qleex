package com.qleex.common.config

import java.time.ZoneId

data class CityRecord(
    val id: String,
    val name: String,
    val slug: String,
    val timezone: String,
    val region: String? = null,
    val aliases: List<String> = emptyList(),
    val priority: Int = 0,
    /**
     * MaxMind / geonames.org numeric ID for the city. Used by Nginx
     * `ngx_http_geoip2_module` lookups (header `X-Geo-City-GeonameId`)
     * to resolve incoming requests to this record. Nullable because future
     * additions (ambient/alias records, settlements without a unique geonames
     * row) may legitimately not have one — they still serve manually-picked
     * traffic via [findById]/[resolve], they just fall through to fallback
     * Moscow on GeoIP-hit. As of 2026-05-08 every record in the registry has
     * a mapping (see `CityRegistryGeonameTest.every city ... has a geonameId
     * mapping`); the test gates new additions.
     * See [CityRegistry.GEONAME_ID_MAP] for the overlay source-of-truth.
     */
    val geonameId: Long? = null,
) {
    /**
     * The city name in the Russian prepositional case (предложный падеж) —
     * the form that belongs after «в»: «в Москве», not «в Москва».
     *
     * Derived from the [CityPrepositionalNames] overlay rather than stored on
     * the record so the 70+ `CityRecord(...)` literals below stay readable.
     * Falls back to [name] for an unmapped city: grammatically wrong, but
     * never blank and never a crash. `CityPrepositionalNamesTest` fails if any
     * registry city relies on that fallback.
     */
    val namePrepositional: String get() = CityPrepositionalNames.of(id, name)
}

/**
 * Overlay map: city.id → name in the Russian prepositional case.
 *
 * Enumerated, not computed. Russian toponym declension is genuinely irregular
 * (Орёл → Орле loses the ё and the fluent vowel; Ростов-на-Дону declines only
 * its first element; Нижний Новгород declines both; Сочи does not decline at
 * all), and the city list is small and closed — a rules engine here would be
 * more code, more dependencies and less correct than 71 literals.
 *
 * To extend: add the entry, then run
 * `./gradlew test --tests CityPrepositionalNamesTest`.
 */
object CityPrepositionalNames {

    private val BY_ID: Map<String, String> = mapOf(
        // ── Feminine -а/-я → -е ──────────────────────────────────────────
        "moscow"           to "Москве",
        "ufa"              to "Уфе",
        "samara"           to "Самаре",
        "tula"             to "Туле",
        "penza"            to "Пензе",
        "kaluga"           to "Калуге",
        "kostroma"         to "Костроме",
        "vologda"          to "Вологде",
        "makhachkala"      to "Махачкале",
        "chita"            to "Чите",
        "yoshkar-ola"      to "Йошкар-Оле",
        // ── Feminine -ь → -и ─────────────────────────────────────────────
        "kazan"            to "Казани",
        "ryazan"           to "Рязани",
        "tver"             to "Твери",
        "perm"             to "Перми",
        "tyumen"           to "Тюмени",
        "astrakhan"        to "Астрахани",
        // ── Masculine -ь → -е ────────────────────────────────────────────
        "yaroslavl"        to "Ярославле",
        "simferopol"       to "Симферополе",
        "sevastopol"       to "Севастополе",
        "stavropol"        to "Ставрополе",
        // ── Masculine consonant-final → -е ───────────────────────────────
        "kaliningrad"      to "Калининграде",
        "krasnodar"        to "Краснодаре",
        "voronezh"         to "Воронеже",
        "volgograd"        to "Волгограде",
        "saratov"          to "Саратове",
        "lipetsk"          to "Липецке",
        "kirov"            to "Кирове",
        "kursk"            to "Курске",
        "bryansk"          to "Брянске",
        "belgorod"         to "Белгороде",
        "vladimir"         to "Владимире",
        "smolensk"         to "Смоленске",
        "murmansk"         to "Мурманске",
        "arkhangelsk"      to "Архангельске",
        "tambov"           to "Тамбове",
        "petrozavodsk"     to "Петрозаводске",
        "pskov"            to "Пскове",
        "saransk"          to "Саранске",
        "novorossiysk"     to "Новороссийске",
        "izhevsk"          to "Ижевске",
        "ulyanovsk"        to "Ульяновске",
        "ekaterinburg"     to "Екатеринбурге",
        "chelyabinsk"      to "Челябинске",
        "orenburg"         to "Оренбурге",
        "kurgan"           to "Кургане",
        "magnitogorsk"     to "Магнитогорске",
        "surgut"           to "Сургуте",
        "nizhnevartovsk"   to "Нижневартовске",
        "omsk"             to "Омске",
        "novosibirsk"      to "Новосибирске",
        "krasnoyarsk"      to "Красноярске",
        "barnaul"          to "Барнауле",
        "tomsk"            to "Томске",
        "novokuznetsk"     to "Новокузнецке",
        "irkutsk"          to "Иркутске",
        "yakutsk"          to "Якутске",
        "vladivostok"      to "Владивостоке",
        "khabarovsk"       to "Хабаровске",
        // ── Fluent vowel / ё in the stem ─────────────────────────────────
        "orel"             to "Орле",          // Орёл: ё drops, е is fluent
        // ── Neuter -ово: literary norm declines (gramota.ru) ─────────────
        "ivanovo"          to "Иванове",
        "kemerovo"         to "Кемерове",
        // ── Plural-form toponyms → -ах ───────────────────────────────────
        "cheboksary"       to "Чебоксарах",
        // ── Hyphenated / multi-word ──────────────────────────────────────
        "spb"              to "Санкт-Петербурге",     // only the noun declines
        "rostov"           to "Ростове-на-Дону",      // only the first element
        "nizhny-novgorod"  to "Нижнем Новгороде",     // adjective + noun, both
        "nizhny-tagil"     to "Нижнем Тагиле",        // adjective + noun, both
        "veliky-novgorod"  to "Великом Новгороде",    // adjective + noun, both
        "petropavlovsk"    to "Петропавловске-Камчатском", // noun + adjective, both
        // ── Indeclinable ─────────────────────────────────────────────────
        "sochi"            to "Сочи",
        "tolyatti"         to "Тольятти",
    )

    /** Ids covered by the overlay — used by the drift test. */
    val ids: Set<String> get() = BY_ID.keys

    /** The mapped form, or `null` when the city is not covered. */
    fun forId(id: String): String? = BY_ID[id]

    /**
     * The prepositional form for [id], falling back to [nominative] when the
     * city is unmapped. Wrong Russian beats an empty string or an exception on
     * a public landing page.
     */
    fun of(id: String, nominative: String): String = BY_ID[id] ?: nominative
}

object CityNormalizer {
    fun normalize(input: String): String =
        input.trim()
            .replace("ё", "е").replace("Ё", "Е")
            .replace(Regex("\\s+"), " ")
            .replace(Regex("-+"), "-")
            .lowercase()
}

sealed class CityResolution {
    data class Exact(val city: CityRecord) : CityResolution()
    data class AliasMatch(val city: CityRecord, val matchedAlias: String) : CityResolution()
    data class Ambiguous(val candidates: List<CityRecord>) : CityResolution()
    data object NotFound : CityResolution()
}

// Keep CityRegistry in code while city additions are infrequent and deploy-based updates are acceptable.
// Migrate to DB-backed registry when city change operations become operationally frequent:
// - >= 3 addition/change requests in a rolling 30-day window, or
// - runtime activation/deactivation without deploy becomes necessary.
object CityRegistry {

    /** Cities with priority ≤ this are the "popular" set (shown first / starred).
     *  Single source so /cities and /cities/manifest can't diverge. */
    const val POPULAR_PRIORITY_THRESHOLD = 15

    /**
     * Overlay map: city.id → MaxMind geonames.org numeric ID.
     *
     * Source: https://www.geonames.org/RU/, cross-referenced against
     * MaxMind GeoLite2-City.mmdb (queried via mmdblookup with sample IPs).
     *
     * Only cities with verified mappings are listed here. Rest stay
     * `geonameId = null` and are reachable via [resolve] / [findById]
     * but not via [findByGeonameId]. The cron that refreshes the
     * .mmdb file does NOT change geonames IDs, so this map is stable.
     *
     * To extend: pick a city, look it up at https://www.geonames.org/search.html?country=RU,
     * verify the geonames row matches MaxMind via
     *   `mmdblookup --file /etc/nginx/geoip/GeoLite2-City.mmdb --ip <known-city-ip> city geoname_id`,
     * then add to this map and run `./gradlew test --tests CityRegistryGeonameTest`.
     */
    private val GEONAME_ID_MAP: Map<String, Long> = mapOf(
        // ── Top-25 cities by RU population (covers ~85% of traffic) ──────
        "moscow"           to 524901L,
        "spb"              to 498817L,
        "novosibirsk"      to 1496747L,
        "ekaterinburg"     to 1486209L,
        "kazan"            to 551487L,
        "nizhny-novgorod"  to 520555L,
        "chelyabinsk"      to 1508291L,
        "samara"           to 499099L,
        "ufa"              to 479561L,
        "rostov"           to 501175L,
        "krasnoyarsk"      to 1502026L,
        "perm"             to 511196L,
        "voronezh"         to 472045L,
        "volgograd"        to 472757L,
        "krasnodar"        to 542420L,
        "saratov"          to 498677L,
        "tyumen"           to 1488754L,
        "tolyatti"         to 482283L,
        "izhevsk"          to 554840L,
        "barnaul"          to 1510853L,
        "ulyanovsk"        to 479123L,
        "irkutsk"          to 2023469L,
        "khabarovsk"       to 2022890L,
        "yaroslavl"        to 468902L,
        "vladivostok"      to 2013348L,
        // ── Next-20 (covers ~95% of RU population) ───────────────────────
        "makhachkala"      to 569696L,  // Махачкала
        "tomsk"            to 1489425L,
        "orenburg"         to 515003L,
        "kemerovo"         to 1503901L,
        "novokuznetsk"     to 1496990L,
        "ryazan"           to 500096L,
        "astrakhan"        to 580497L,
        "penza"            to 511565L,
        "lipetsk"          to 535121L,
        "kirov"            to 548408L,
        "cheboksary"       to 567183L,
        "kaliningrad"      to 554234L,
        "tula"             to 480562L,
        "kursk"            to 545787L,
        "stavropol"        to 518377L,
        "sochi"            to 491422L,
        "tver"             to 480041L,
        "magnitogorsk"     to 525658L,
        "bryansk"          to 571155L,
        "ivanovo"          to 555236L,
        "belgorod"         to 578072L,
        "vladimir"         to 826371L,
        "surgut"           to 1490624L,
        "kaluga"           to 553725L,
        "smolensk"         to 491685L,
        "murmansk"         to 524305L,
        "arkhangelsk"      to 581049L,
        "nizhny-tagil"     to 1497337L,
        "yakutsk"          to 2013159L,
        "chita"            to 1508716L,
        "petropavlovsk"    to 2122104L,
        "omsk"             to 1496153L,
        // ── Tail-14 (covers ~99% RU population — admin-capital cities below top-55) ──
        "tambov"           to 484646L,
        "kostroma"         to 543878L,
        "petrozavodsk"     to 509820L,
        "veliky-novgorod"  to 519336L,
        "pskov"            to 504341L,
        "vologda"          to 472459L,
        "saransk"          to 498698L,
        "yoshkar-ola"      to 466806L,
        "simferopol"       to 693805L,
        "sevastopol"       to 694423L,
        "orel"             to 515012L,
        "novorossiysk"     to 518255L,
        "kurgan"           to 1501321L,
        "nizhnevartovsk"   to 1497543L,
    )

    val cities: List<CityRecord> = buildList {
        // ── Europe/Kaliningrad (UTC+2) ──────────────────────────────────────
        add(CityRecord("kaliningrad", "Калининград", "kaliningrad", "Europe/Kaliningrad", aliases = listOf("Kaliningrad", "Кёниг", "Кенигсберг"), priority = 50))

        // ── Europe/Moscow (UTC+3) ───────────────────────────────────────────
        add(CityRecord("moscow", "Москва", "moscow", "Europe/Moscow", aliases = listOf("Мск", "Moscow", "Moskva"), priority = 1))
        add(CityRecord("spb", "Санкт-Петербург", "spb", "Europe/Moscow", aliases = listOf("СПб", "SPB", "Питер", "Петербург", "Saint Petersburg"), priority = 2))
        add(CityRecord("kazan", "Казань", "kazan", "Europe/Moscow", aliases = listOf("Kazan"), priority = 5))
        add(CityRecord("nizhny-novgorod", "Нижний Новгород", "nizhny-novgorod", "Europe/Moscow", aliases = listOf("Нижний", "Nizhny Novgorod"), priority = 6))
        add(CityRecord("rostov", "Ростов-на-Дону", "rostov-na-donu", "Europe/Moscow", aliases = listOf("Ростов", "Rostov"), priority = 10))
        add(CityRecord("krasnodar", "Краснодар", "krasnodar", "Europe/Moscow", aliases = listOf("Krasnodar"), priority = 12))
        add(CityRecord("voronezh", "Воронеж", "voronezh", "Europe/Moscow", aliases = listOf("Voronezh"), priority = 13))
        add(CityRecord("volgograd", "Волгоград", "volgograd", "Europe/Moscow", aliases = listOf("Volgograd"), priority = 15))
        add(CityRecord("saratov", "Саратов", "saratov", "Europe/Moscow", aliases = listOf("Saratov"), priority = 20))
        add(CityRecord("yaroslavl", "Ярославль", "yaroslavl", "Europe/Moscow", aliases = listOf("Yaroslavl"), priority = 30))
        add(CityRecord("sochi", "Сочи", "sochi", "Europe/Moscow", aliases = listOf("Sochi"), priority = 32))
        add(CityRecord("ryazan", "Рязань", "ryazan", "Europe/Moscow", aliases = listOf("Ryazan"), priority = 34))
        add(CityRecord("tula", "Тула", "tula", "Europe/Moscow", aliases = listOf("Tula"), priority = 35))
        add(CityRecord("penza", "Пенза", "penza", "Europe/Moscow", aliases = listOf("Penza"), priority = 36))
        add(CityRecord("lipetsk", "Липецк", "lipetsk", "Europe/Moscow", aliases = listOf("Lipetsk"), priority = 37))
        add(CityRecord("kirov", "Киров", "kirov", "Europe/Moscow", aliases = listOf("Kirov"), priority = 38))
        add(CityRecord("cheboksary", "Чебоксары", "cheboksary", "Europe/Moscow", aliases = listOf("Cheboksary"), priority = 39))
        add(CityRecord("kursk", "Курск", "kursk", "Europe/Moscow", aliases = listOf("Kursk"), priority = 40))
        add(CityRecord("tver", "Тверь", "tver", "Europe/Moscow", aliases = listOf("Tver"), priority = 41))
        add(CityRecord("bryansk", "Брянск", "bryansk", "Europe/Moscow", aliases = listOf("Bryansk"), priority = 42))
        add(CityRecord("ivanovo", "Иваново", "ivanovo", "Europe/Moscow", aliases = listOf("Ivanovo"), priority = 43))
        add(CityRecord("belgorod", "Белгород", "belgorod", "Europe/Moscow", aliases = listOf("Belgorod"), priority = 44))
        add(CityRecord("vladimir", "Владимир", "vladimir", "Europe/Moscow", aliases = listOf("Vladimir"), priority = 45))
        add(CityRecord("kaluga", "Калуга", "kaluga", "Europe/Moscow", aliases = listOf("Kaluga"), priority = 46))
        add(CityRecord("smolensk", "Смоленск", "smolensk", "Europe/Moscow", aliases = listOf("Smolensk"), priority = 47))
        add(CityRecord("murmansk", "Мурманск", "murmansk", "Europe/Moscow", aliases = listOf("Murmansk"), priority = 48))
        add(CityRecord("arkhangelsk", "Архангельск", "arkhangelsk", "Europe/Moscow", aliases = listOf("Arkhangelsk"), priority = 49))
        add(CityRecord("tambov", "Тамбов", "tambov", "Europe/Moscow", aliases = listOf("Tambov"), priority = 51))
        add(CityRecord("kostroma", "Кострома", "kostroma", "Europe/Moscow", aliases = listOf("Kostroma"), priority = 52))
        add(CityRecord("petrozavodsk", "Петрозаводск", "petrozavodsk", "Europe/Moscow", aliases = listOf("Petrozavodsk"), priority = 53))
        add(CityRecord("veliky-novgorod", "Великий Новгород", "veliky-novgorod", "Europe/Moscow", aliases = listOf("Новгород", "Veliky Novgorod"), priority = 54))
        add(CityRecord("pskov", "Псков", "pskov", "Europe/Moscow", aliases = listOf("Pskov"), priority = 55))
        add(CityRecord("vologda", "Вологда", "vologda", "Europe/Moscow", aliases = listOf("Vologda"), priority = 56))
        add(CityRecord("saransk", "Саранск", "saransk", "Europe/Moscow", aliases = listOf("Saransk"), priority = 57))
        add(CityRecord("yoshkar-ola", "Йошкар-Ола", "yoshkar-ola", "Europe/Moscow", aliases = listOf("Yoshkar-Ola"), priority = 58))
        add(CityRecord("simferopol", "Симферополь", "simferopol", "Europe/Moscow", aliases = listOf("Simferopol"), priority = 59))
        add(CityRecord("sevastopol", "Севастополь", "sevastopol", "Europe/Moscow", aliases = listOf("Sevastopol"), priority = 60))
        add(CityRecord("orel", "Орёл", "orel", "Europe/Moscow", aliases = listOf("Орел", "Orel"), priority = 61))
        add(CityRecord("makhachkala", "Махачкала", "makhachkala", "Europe/Moscow", aliases = listOf("Makhachkala"), priority = 33))
        add(CityRecord("stavropol", "Ставрополь", "stavropol", "Europe/Moscow", aliases = listOf("Stavropol"), priority = 62))
        add(CityRecord("novorossiysk", "Новороссийск", "novorossiysk", "Europe/Moscow", aliases = listOf("Novorossiysk"), priority = 63))

        // ── Europe/Samara (UTC+4) ───────────────────────────────────────────
        add(CityRecord("samara", "Самара", "samara", "Europe/Samara", aliases = listOf("Samara"), priority = 8))
        add(CityRecord("tolyatti", "Тольятти", "tolyatti", "Europe/Samara", aliases = listOf("Tolyatti", "Тольяти"), priority = 19))
        add(CityRecord("izhevsk", "Ижевск", "izhevsk", "Europe/Samara", aliases = listOf("Izhevsk"), priority = 22))
        add(CityRecord("ulyanovsk", "Ульяновск", "ulyanovsk", "Europe/Samara", aliases = listOf("Ulyanovsk"), priority = 23))
        add(CityRecord("astrakhan", "Астрахань", "astrakhan", "Europe/Samara", aliases = listOf("Astrakhan"), priority = 25))

        // ── Asia/Yekaterinburg (UTC+5) ──────────────────────────────────────
        add(CityRecord("ekaterinburg", "Екатеринбург", "ekaterinburg", "Asia/Yekaterinburg", aliases = listOf("Екб", "Ekaterinburg", "Ekb"), priority = 4))
        add(CityRecord("chelyabinsk", "Челябинск", "chelyabinsk", "Asia/Yekaterinburg", aliases = listOf("Челяб", "Chelyabinsk"), priority = 7))
        add(CityRecord("ufa", "Уфа", "ufa", "Asia/Yekaterinburg", aliases = listOf("Ufa"), priority = 9))
        add(CityRecord("perm", "Пермь", "perm", "Asia/Yekaterinburg", aliases = listOf("Perm"), priority = 14))
        add(CityRecord("tyumen", "Тюмень", "tyumen", "Asia/Yekaterinburg", aliases = listOf("Tyumen"), priority = 16))
        add(CityRecord("orenburg", "Оренбург", "orenburg", "Asia/Yekaterinburg", aliases = listOf("Orenburg"), priority = 21))
        add(CityRecord("kurgan", "Курган", "kurgan", "Asia/Yekaterinburg", aliases = listOf("Kurgan"), priority = 64))
        add(CityRecord("magnitogorsk", "Магнитогорск", "magnitogorsk", "Asia/Yekaterinburg", aliases = listOf("Магнитка", "Magnitogorsk"), priority = 28))
        add(CityRecord("nizhny-tagil", "Нижний Тагил", "nizhny-tagil", "Asia/Yekaterinburg", aliases = listOf("Тагил", "Nizhny Tagil"), priority = 29))
        add(CityRecord("surgut", "Сургут", "surgut", "Asia/Yekaterinburg", aliases = listOf("Surgut"), priority = 31))
        add(CityRecord("nizhnevartovsk", "Нижневартовск", "nizhnevartovsk", "Asia/Yekaterinburg", aliases = listOf("Nizhnevartovsk"), priority = 65))

        // ── Asia/Omsk (UTC+6) ───────────────────────────────────────────────
        add(CityRecord("omsk", "Омск", "omsk", "Asia/Omsk", aliases = listOf("Omsk"), priority = 11))

        // ── Asia/Novosibirsk / Asia/Krasnoyarsk (UTC+7) ────────────────────
        add(CityRecord("novosibirsk", "Новосибирск", "novosibirsk", "Asia/Novosibirsk", aliases = listOf("Новосиб", "Novosibirsk", "Nsk"), priority = 3))
        add(CityRecord("krasnoyarsk", "Красноярск", "krasnoyarsk", "Asia/Krasnoyarsk", aliases = listOf("Krasnoyarsk"), priority = 17))
        add(CityRecord("barnaul", "Барнаул", "barnaul", "Asia/Barnaul", aliases = listOf("Barnaul"), priority = 18))
        add(CityRecord("tomsk", "Томск", "tomsk", "Asia/Tomsk", aliases = listOf("Tomsk"), priority = 24))
        add(CityRecord("kemerovo", "Кемерово", "kemerovo", "Asia/Novokuznetsk", aliases = listOf("Kemerovo"), priority = 26))
        add(CityRecord("novokuznetsk", "Новокузнецк", "novokuznetsk", "Asia/Novokuznetsk", aliases = listOf("Novokuznetsk"), priority = 27))

        // ── Asia/Irkutsk (UTC+8) ───────────────────────────────────────────
        add(CityRecord("irkutsk", "Иркутск", "irkutsk", "Asia/Irkutsk", aliases = listOf("Irkutsk"), priority = 35))

        // ── Asia/Yakutsk (UTC+9) ────────────────────────────────────────────
        add(CityRecord("yakutsk", "Якутск", "yakutsk", "Asia/Yakutsk", aliases = listOf("Yakutsk"), priority = 66))
        add(CityRecord("chita", "Чита", "chita", "Asia/Chita", aliases = listOf("Chita"), priority = 67))

        // ── Asia/Vladivostok (UTC+10) ───────────────────────────────────────
        add(CityRecord("vladivostok", "Владивосток", "vladivostok", "Asia/Vladivostok", aliases = listOf("Vladivostok"), priority = 68))
        add(CityRecord("khabarovsk", "Хабаровск", "khabarovsk", "Asia/Vladivostok", aliases = listOf("Khabarovsk"), priority = 69))

        // ── Asia/Kamchatka (UTC+12) ─────────────────────────────────────────
        add(CityRecord("petropavlovsk", "Петропавловск-Камчатский", "petropavlovsk-kamchatsky", "Asia/Kamchatka", aliases = listOf("Камчатка", "Petropavlovsk"), priority = 70))
    }.map { record ->
        // Overlay verified geonames IDs without rewriting every `add()` line.
        // Cities not in GEONAME_ID_MAP keep `geonameId = null`.
        GEONAME_ID_MAP[record.id]?.let { record.copy(geonameId = it) } ?: record
    }

    private val byId: Map<String, CityRecord> = cities.associateBy { it.id }

    /**
     * Index used by GeoIP-based detection. Multiple alias-style cities can
     * theoretically share a geonames ID (none currently do — verified by
     * [CityRegistryGeonameTest.geoname IDs are unique across the registry]);
     * `List<Pair>.toMap()` is last-wins, so a future duplicate would keep
     * whichever record appears later in the cities list. Adding a duplicate
     * triggers the test failure first.
     */
    private val byGeonameId: Map<Long, CityRecord> =
        cities.mapNotNull { c -> c.geonameId?.let { it to c } }.toMap()

    private val byNormalizedName: Map<String, CityRecord> =
        cities.associateBy { CityNormalizer.normalize(it.name) }

    private val normalizedAliasIndex: Map<String, MutableList<CityRecord>> = buildMap<String, MutableList<CityRecord>> {
        for (city in cities) {
            for (alias in city.aliases) {
                getOrPut(CityNormalizer.normalize(alias)) { mutableListOf() }.add(city)
            }
        }
    }

    init {
        // Invariant checks
        val ids = cities.map { it.id }
        require(ids.size == ids.toSet().size) { "Duplicate city ids: ${ids.groupBy { it }.filter { it.value.size > 1 }.keys}" }

        val slugs = cities.map { it.slug }
        require(slugs.size == slugs.toSet().size) { "Duplicate city slugs: ${slugs.groupBy { it }.filter { it.value.size > 1 }.keys}" }

        val nameRegionPairs = cities.map { it.name to it.region }
        require(nameRegionPairs.size == nameRegionPairs.toSet().size) { "Duplicate (name, region) pairs" }

        for (city in cities) {
            require(runCatching { ZoneId.of(city.timezone) }.isSuccess) {
                "Invalid timezone '${city.timezone}' for city '${city.name}'"
            }
        }
    }

    fun findById(id: String): CityRecord? = byId[id]

    /**
     * Resolve a city by its MaxMind / geonames.org numeric ID — the value
     * we get back from the Nginx `X-Geo-City-GeonameId` header. Returns
     * `null` for cities not in [GEONAME_ID_MAP] (unmapped tail of the
     * registry); the caller is expected to fall back to a default city.
     */
    fun findByGeonameId(geonameId: Long): CityRecord? = byGeonameId[geonameId]

    fun resolve(input: String): CityResolution {
        val normalized = CityNormalizer.normalize(input)

        // 1. Exact canonical name match
        byNormalizedName[normalized]?.let { return CityResolution.Exact(it) }

        // 2. Alias match
        val aliasCandidates = normalizedAliasIndex[normalized]
        if (aliasCandidates != null) {
            return when {
                aliasCandidates.size == 1 -> CityResolution.AliasMatch(aliasCandidates[0], input)
                else -> CityResolution.Ambiguous(aliasCandidates.toList())
            }
        }

        return CityResolution.NotFound
    }

    fun search(query: String): List<CityRecord> {
        if (query.isBlank()) return cities.sortedBy { it.priority }

        val normalized = CityNormalizer.normalize(query)
        val nameMatches = cities.filter { CityNormalizer.normalize(it.name).startsWith(normalized) }
        val aliasMatches = cities.filter { city ->
            city !in nameMatches && city.aliases.any { CityNormalizer.normalize(it).startsWith(normalized) }
        }

        return (nameMatches + aliasMatches).sortedBy { it.priority }
    }

    fun timezoneForCityId(id: String): String =
        byId[id]?.timezone ?: "Europe/Moscow"

    fun label(city: CityRecord): String =
        if (city.region != null) "${city.name}, ${city.region}" else city.name

    fun isValid(cityId: String): Boolean = byId.containsKey(cityId)
}
