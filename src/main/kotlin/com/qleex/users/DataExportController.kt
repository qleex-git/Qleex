package com.qleex.users

import com.qleex.users.entity.User
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate

@RestController
@RequestMapping("/api/v1/app")
class DataExportController(
    private val dataExportService: DataExportService,
    private val clock: java.time.Clock,
) {

    @PostMapping("/me/data-export")
    fun exportData(@AuthenticationPrincipal user: User): ResponseEntity<ByteArray> {
        val zipBytes = dataExportService.export(user)
        val date = LocalDate.now(clock).toString()
        return ResponseEntity.ok()
            .header("Content-Disposition", "attachment; filename=\"qleex-data-export-$date.zip\"")
            .header("Cache-Control", "no-store, private")
            .header("Pragma", "no-cache")
            .contentType(MediaType.parseMediaType("application/zip"))
            .contentLength(zipBytes.size.toLong())
            .body(zipBytes)
    }
}
