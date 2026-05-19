package com.qleex.masters.dto

import com.qleex.common.validation.ValidPublicUrl
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.util.UUID

data class AddPortfolioPhotoDto(
    // ValidPublicUrl enforces HTTPS-only on the allowed-host list — without it a MASTER
    // could persist an attacker-controlled tracking-pixel URL that the admin browser
    // hits when the portfolio review queue is opened (defense-in-depth against CSP
    // img-src 'self' data: blob: https:` which by itself does not block third-party hosts).
    @field:NotBlank @field:Size(max = 2048) @field:ValidPublicUrl val url: String,
    val sortOrder: Int = 0,
    // Set when uploaded via presigned URL — triggers async image processing
    val storageKey: String? = null,
    // Optional link to a master service (shoppable portfolio)
    val serviceId: UUID? = null,
)
