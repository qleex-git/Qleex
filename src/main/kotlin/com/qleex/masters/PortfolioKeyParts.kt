package com.qleex.masters

data class PortfolioKeyParts(val masterId: String, val filename: String) {
    val thumbKey get() = "portfolio/thumb/$masterId/$filename.jpg"
    val mediumKey get() = "portfolio/medium/$masterId/$filename.jpg"

    companion object {
        /** Parses portfolio storage key in format "portfolio/original/{masterId}/{filename}.ext".
         *  Invalid keys are treated as infrastructure errors (IllegalArgumentException). */
        fun parse(storageKey: String): PortfolioKeyParts {
            val parts = storageKey.split("/")
            require(parts.size == 4 && parts[0] == "portfolio" && parts[1] == "original") {
                "Invalid portfolio key format: $storageKey"
            }
            return PortfolioKeyParts(
                masterId = parts[2],
                filename = parts[3].substringBeforeLast("."),
            )
        }
    }
}
