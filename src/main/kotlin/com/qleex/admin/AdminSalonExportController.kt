package com.qleex.admin

import com.qleex.salons.SalonService
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Staff-only CSV export of all active salons, formatted for upload to
 * Yandex Business Profile / 2GIS partner templates.
 *
 * Columns match the fields those platforms accept on a CSV import. Phone
 * and hours are currently blank — the salon entity doesn't carry them
 * yet, so staff fills those in manually after downloading. When/if we
 * add phone + hours to Salon (Phase 7.2 follow-up), they flow through
 * without a controller change.
 *
 * UTF-8 BOM is prepended so Excel opens the file with Cyrillic intact —
 * without it, Excel defaults to cp1251 on Russian Windows.
 */
@RestController
class AdminSalonExportController(
    private val salonService: SalonService,
    private val userAuthIdentityRepository: com.qleex.users.repository.UserAuthIdentityRepository,
    private val lifecycleEmailService: com.qleex.notifications.transport.LifecycleEmailService,
) {
    // F35: salon CSV export carries addresses/coordinates/landmark. SUPPORT
    // does not need bulk export — the management permission is the right gate.
    // ADMIN/SUPER_ADMIN both have PERM_MANAGE_SALONS via RolePermissions.
    @GetMapping(
        "/api/v1/admin/salons/export.csv",
        produces = ["text/csv; charset=UTF-8"],
    )
    @PreAuthorize("hasAuthority('PERM_MANAGE_SALONS')")
    fun exportCsv(
        @org.springframework.security.core.annotation.AuthenticationPrincipal actor: com.qleex.users.entity.User,
    ): ResponseEntity<ByteArray> {
        val dateStamp = DateTimeFormatter.ofPattern("yyyy-MM-dd")
            .withZone(ZoneOffset.UTC)
            .format(java.time.Instant.now())

        val body = buildString {
            append("\uFEFF") // UTF-8 BOM for Excel
            append(HEADER_ROW).append('\n')
            salonService.listActiveSalonEntities()
                .sortedWith(compareBy({ it.city ?: "" }, { it.name }))
                .forEach { salon ->
                    append(
                        listOf(
                            csvEscape(salon.name),
                            csvEscape(salon.address ?: ""),
                            csvEscape(salon.city ?: ""),
                            salon.latitude?.toString() ?: "",
                            salon.longitude?.toString() ?: "",
                            "", // phone — filled by staff
                            "", // hours — filled by staff
                            "BEAUTY", // default category
                            salon.precisionLevel.name,
                            csvEscape(salon.landmark ?: ""),
                            csvEscape(salon.description ?: ""),
                        ).joinToString(","),
                    )
                    append('\n')
                }
        }

        val bytes = body.toByteArray(Charsets.UTF_8)

        // Phase C+ part 4: email confirmation to the admin — paper-trail
        // for non-trivial CSV exports. Best-effort; failure does not block
        // CSV delivery.
        val salonCount = salonService.listActiveSalonEntities().size.toLong()
        runCatching {
            val email = userAuthIdentityRepository
                .findAllByUserId(actor.id!!)
                .firstOrNull { it.provider == com.qleex.users.enums.AuthProvider.EMAIL && it.verified }
                ?.providerUserId ?: return@runCatching
            val locale = java.util.Locale.forLanguageTag(actor.preferredLanguage.name.lowercase())
            val fileSize = "%.1f КБ".format(bytes.size / 1024.0)
            val expiresAt = java.time.Instant.now().plusSeconds(7L * 24 * 3600)
            lifecycleEmailService.sendSalonExportReady(
                to = email,
                locale = locale,
                salonCount = salonCount,
                fileSize = fileSize,
                downloadUrl = "https://admin.qleex.com/salons",
                expiresAt = expiresAt,
            )
        }

        return ResponseEntity.ok()
            .header(
                HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"qleex-salons-$dateStamp.csv\"",
            )
            .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
            .body(bytes)
    }

    /**
     * RFC 4180 minimum: wrap in quotes + double internal quotes if the
     * field contains a comma, double-quote, newline, or leading whitespace.
     */
    private fun csvEscape(value: String): String {
        if (value.isEmpty()) return ""
        val needsQuoting = value.any { it == ',' || it == '"' || it == '\n' || it == '\r' } ||
            value.first().isWhitespace() || value.last().isWhitespace()
        return if (needsQuoting) "\"${value.replace("\"", "\"\"")}\"" else value
    }

    companion object {
        private const val HEADER_ROW =
            "name,address,city,latitude,longitude,phone,hours,category,precision,landmark,description"
    }
}
