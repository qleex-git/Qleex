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
)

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
        add(CityRecord("kurgan-msk", "Махачкала", "makhachkala", "Europe/Moscow", aliases = listOf("Makhachkala"), priority = 33))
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
    }

    private val byId: Map<String, CityRecord> = cities.associateBy { it.id }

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
