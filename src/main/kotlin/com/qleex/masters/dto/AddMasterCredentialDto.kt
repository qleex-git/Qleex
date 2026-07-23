package com.qleex.masters.dto

import com.qleex.common.validation.ValidPublicUrl
import com.qleex.masters.enums.MasterCredentialKind
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

data class AddMasterCredentialDto(
    @field:NotBlank @field:Size(max = 200) val title: String,
    val kind: MasterCredentialKind = MasterCredentialKind.CERTIFICATE,
    // ValidPublicUrl enforces HTTPS-only on the allowed-host list — without it a MASTER
    // could persist an attacker-controlled tracking-pixel URL that the admin browser
    // hits when the credential review queue is opened (same defense-in-depth as
    // AddPortfolioPhotoDto, since CSP img-src alone does not block third-party hosts).
    @field:NotBlank @field:Size(max = 2048) @field:ValidPublicUrl val url: String,
    // Set when uploaded via presigned URL. NB: credentials do NOT publish
    // ImageProcessingRequested (see MasterCredentialService.addCredential) — the sync
    // magic-bytes check at attach time is the sole, sufficient gate.
    val storageKey: String? = null,
    @field:Size(max = 200) val issuer: String? = null,
    // Bounded server-side (the FE clamps to 1950..current, a direct API call must not persist
    // a garbage year the public profile would render verbatim).
    @field:Min(1950) @field:Max(2100) val issuedYear: Int? = null,
    val sortOrder: Int = 0,
)
