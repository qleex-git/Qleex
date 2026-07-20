package com.qleex.common.upload

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Turns a [ScanVerdict] into the one decision callers care about: does this upload proceed?
 *
 * Kept apart from [UploadScanner] so the policy (what an unanswered scan means, what gets audited)
 * lives in one place instead of being re-decided at every upload endpoint.
 */
@Component
class UploadScanGuard(
    private val scanner: UploadScanner,
    private val props: UploadScanProperties,
    private val auditService: AuditService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * @throws BusinessRuleException if the upload is infected, or if the scanner is configured,
     *   silent, and [UploadScanProperties.failClosed] is on.
     */
    fun require(bytes: ByteArray, context: String, actorId: UUID?) {
        when (val verdict = scanner.scan(bytes, context)) {
            is ScanVerdict.Clean, is ScanVerdict.Skipped -> Unit

            is ScanVerdict.Infected -> {
                // Audited because it is a security event about a real person's action, and because
                // a repeat pattern from one account is worth being able to see later. The file is
                // never stored, so the signature name is all the evidence that survives.
                auditService.log(
                    action = "UPLOAD_REJECTED_INFECTED",
                    actorId = actorId,
                    entityType = "UPLOAD",
                    entityId = context,
                    reason = verdict.signature,
                )
                log.warn("rejected infected upload in {} ({})", context, verdict.signature)
                throw BusinessRuleException(
                    "Файл не загружен: антивирус нашёл в нём угрозу (${verdict.signature}). " +
                        "Проверьте файл на своём компьютере и попробуйте снова.",
                )
            }

            is ScanVerdict.Unavailable -> {
                log.warn("upload scan unavailable in {} ({}), failClosed={}", context, verdict.reason, props.failClosed)
                if (props.failClosed) {
                    throw BusinessRuleException("Проверка файла временно недоступна — попробуйте через несколько минут")
                }
            }
        }
    }
}
