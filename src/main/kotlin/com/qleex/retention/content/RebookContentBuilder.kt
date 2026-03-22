package com.qleex.retention.content

import org.springframework.stereotype.Component
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@Component
class RebookContentBuilder {

    fun buildTitle(masterName: String): String = "Давно не были у $masterName!"

    fun buildBody(serviceName: String?, nextSlotInfo: String?): String {
        val parts = mutableListOf<String>()
        if (!serviceName.isNullOrBlank()) parts.add(serviceName)
        if (!nextSlotInfo.isNullOrBlank()) parts.add("Ближайшее: $nextSlotInfo")
        parts.add("Записаться?")
        return parts.joinToString(". ")
    }

    fun buildTelegramText(masterName: String, serviceName: String?, nextSlotInfo: String?): String {
        val slotLine = nextSlotInfo?.let { "\nБлижайшее время: $it" } ?: ""
        val serviceLine = if (!serviceName.isNullOrBlank()) "\nУслуга: $serviceName" else ""
        return "<b>Давно не были у $masterName!</b>$serviceLine$slotLine"
    }

    fun formatSlotDateTime(slotAt: Instant, timezone: String): String {
        val zone = try { ZoneId.of(timezone) } catch (_: Exception) { ZoneOffset.UTC }
        return slotAt.atZone(zone).format(DATE_TIME_FORMATTER)
    }

    companion object {
        private val DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("dd.MM HH:mm")
    }
}
