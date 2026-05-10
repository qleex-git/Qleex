package com.qleex.masters.dto

import com.qleex.masters.enums.TaxStatus
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

/**
 * Body of `POST /api/v1/app/masters/me/tax-status`.
 *
 * Mandatory at master signup wizard (step «выбор формы регистрации»).
 *
 * - `taxStatus` is **immutable post-set** at the application layer. After a
 *   master declares NPD/IP/OOO, change requires admin approval (audit
 *   evidence for tax disputes — налоговая опирается на исторические данные).
 * - `inn` checksum is validated synchronously via `InnValidator`; real
 *   verification (DaData / npd.nalog.ru) is asynchronous and updates
 *   `inn_verified_at` out-of-band.
 *
 * Length validation: 10 digits for OOO, 12 for физ.лицо/ИП. The pattern
 * accepts both lengths; the service additionally cross-checks length matches
 * declared status (10 для OOO, 12 для NPD/IP).
 */
data class DeclareTaxStatusDto(
    @field:NotNull val taxStatus: TaxStatus,
    @field:Size(min = 10, max = 12)
    @field:Pattern(regexp = "^\\d{10}|\\d{12}$", message = "ИНН должен содержать 10 или 12 цифр")
    val inn: String,
)
