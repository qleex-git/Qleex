package com.qleex.content

import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Tier 2 #2 «AI-контент-студия». Resolves the master (and an optional own service) and asks the
 * [ContentGenerationPort] for caption variants. Read-only + WRITE-ONLY output: never writes to the
 * calendar or bookings. The booking link is returned as a relative path so the frontend can build a
 * same-origin URL + QR and substitute the `{link}` token in each variant.
 */
@Service
class ContentStudioService(
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val port: ContentGenerationPort,
) {
    @Transactional(readOnly = true)
    fun generate(masterUser: User, dto: GenerateContentRequestDto): GeneratedContentDto {
        val master = masterProfileRepository.findByUserId(requireNotNull(masterUser.id))
            ?: throw NotFoundException("Профиль мастера не найден")
        val masterId = requireNotNull(master.id)

        // Only the master's OWN service. An unknown or foreign serviceId degrades to a generic post
        // (not an error, and never leaks another master's service title/price).
        val service = dto.serviceId?.let { sid ->
            masterServiceRepository.findById(sid).orElse(null)?.takeIf { it.master.id == masterId }
        }

        val request = ContentGenerationRequest(
            platform = dto.platform,
            tone = dto.tone,
            masterName = master.displayName,
            city = master.city,
            serviceTitle = service?.name,
            priceRubles = service?.priceKopecks?.let { it / 100 },
        )
        return GeneratedContentDto(
            // Vanity booking path `/m/{slug}` — what a client actually opens. Null when the master has
            // no slug yet; the frontend then nudges them to set one before the link works in a post.
            variants = port.generate(request),
            bookingPath = master.slug?.let { "/m/$it" },
            provider = port.providerName,
        )
    }
}
