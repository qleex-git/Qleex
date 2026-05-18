package com.qleex.notifications.transport.postbox

import com.qleex.notifications.content.EmailEngineFlag
import com.qleex.notifications.transport.EmailProvider
import com.qleex.notifications.transport.EmailSendResult
import com.qleex.notifications.transport.OutgoingEmail
import com.qleex.notifications.transport.SendStatus
import io.github.resilience4j.bulkhead.annotation.Bulkhead
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker
import io.github.resilience4j.retry.annotation.Retry
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.SdkBytes
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.sesv2.SesV2Client
import software.amazon.awssdk.services.sesv2.model.BadRequestException
import software.amazon.awssdk.services.sesv2.model.LimitExceededException
import software.amazon.awssdk.services.sesv2.model.MailFromDomainNotVerifiedException
import software.amazon.awssdk.services.sesv2.model.MessageRejectedException
import software.amazon.awssdk.services.sesv2.model.NotFoundException
import software.amazon.awssdk.services.sesv2.model.RawMessage
import software.amazon.awssdk.services.sesv2.model.SendEmailRequest
import software.amazon.awssdk.services.sesv2.model.SendingPausedException
import software.amazon.awssdk.services.sesv2.model.SesV2Exception
import software.amazon.awssdk.services.sesv2.model.TooManyRequestsException
import java.net.URI

/**
 * Production transport — sends through Yandex Cloud Postbox via the AWS SES v2 SDK.
 * Active in every profile EXCEPT `local`, `test`, `e2e` (where `MockEmailProvider` lives).
 *
 * The SES v2 surface is what Postbox documents as its "AWS SES API-compatible" interface
 * (https://yandex.cloud/en/docs/postbox). We pin:
 *  - `endpointOverride` to the Postbox endpoint (`https://postbox.cloud.yandex.net` by default).
 *  - `region("ru-central1")` — the SDK requires SOMETHING; Postbox routes irrespective of
 *    the region label.
 *  - `StaticCredentialsProvider` over the access-key / secret-key pair issued by Yandex IAM
 *    for the `postbox-sender` service account.
 *
 * Resilience4j (annotation-driven, definitions in `application.yml#resilience4j.*postbox`):
 *  - `@CircuitBreaker(name="postbox")` opens after 50 % failure over a 10-call window; sheds
 *    load when Postbox is in a bad state.
 *  - `@Retry(name="postbox")` retries TRANSIENT (5xx, IO, timeout) up to three times with
 *    exponential backoff; one retry on RATE_LIMITED.
 *  - `@Bulkhead(name="postbox")` caps in-flight Postbox calls at eight; tuned for the
 *    documented 14 sends/sec/identity default.
 *
 * Error mapping is exhaustive — every documented SES exception is handled here. Anything
 * unmapped (new exception type from a future SDK version) lands in `TRANSIENT` so it gets a
 * retry + an alert via `notification.email.template{status=TRANSIENT}` rather than silently
 * succeeding.
 */
@Component
@Profile("!local & !test & !e2e")
@EnableConfigurationProperties(PostboxProperties::class)
class YandexPostboxEmailProvider(
    private val properties: PostboxProperties,
    private val rawMessageBuilder: PostboxRawMessageBuilder,
    private val meterRegistry: MeterRegistry,
    // ADR 0012 — the engine tag on the send counter powers Grafana's "Sends per
    // engine" panel so the Phase 3 cutover ramp is visible end-to-end (REACT_EMAIL
    // climbing, MJML draining). Default value lets tests that hand-construct the
    // provider without DI skip the flag — they default to MJML, matching the
    // engine flag's own default state.
    private val engineFlag: EmailEngineFlag = EmailEngineFlag(com.qleex.notifications.content.EmailEngineProperties()),
) : EmailProvider {
    private val log = LoggerFactory.getLogger(YandexPostboxEmailProvider::class.java)

    private val sesClient: SesV2Client by lazy {
        SesV2Client.builder()
            .endpointOverride(URI.create(properties.endpoint))
            .region(Region.of(properties.region))
            .credentialsProvider(
                StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(properties.accessKey, properties.secretKey),
                ),
            )
            .build()
    }

    @CircuitBreaker(name = "postbox")
    @Bulkhead(name = "postbox")
    @Retry(name = "postbox")
    override fun send(email: OutgoingEmail): EmailSendResult {
        email.requireCompleteHeaders()

        val rawBytes = rawMessageBuilder.build(email)
        val request = SendEmailRequest.builder()
            .fromEmailAddress(email.from)
            .destination { it.toAddresses(email.to) }
            .content { c -> c.raw(RawMessage.builder().data(SdkBytes.fromByteArray(rawBytes)).build()) }
            .configurationSetName(email.configurationSet.postboxName)
            .emailTags(email.tags.map { (k, v) -> messageTag(k, v) })
            .build()

        return try {
            val response = sesClient.sendEmail(request)
            recordMetric(email, SendStatus.SENT)
            EmailSendResult(
                status = SendStatus.SENT,
                providerMessageId = response.messageId(),
                errorCode = null,
                errorMessage = null,
            )
        } catch (e: MessageRejectedException) {
            // Postbox returns MessageRejected for both "suppressed list" and validation
            // failures. Distinguish via the error message — SES doesn't expose a typed
            // suppressed-vs-validation discriminator.
            val suppressed = e.message?.contains("suppressed", ignoreCase = true) == true ||
                e.message?.contains("inactive", ignoreCase = true) == true
            val status = if (suppressed) SendStatus.REJECTED_SUPPRESSED else SendStatus.REJECTED_VALIDATION
            log.warn("Postbox MessageRejected (deliveryId={}): {}", email.deliveryId, e.message)
            recordMetric(email, status)
            EmailSendResult(status, null, e.awsErrorDetails()?.errorCode(), e.message)
        } catch (e: BadRequestException) {
            log.warn("Postbox BadRequest (deliveryId={}): {}", email.deliveryId, e.message)
            recordMetric(email, SendStatus.REJECTED_VALIDATION)
            EmailSendResult(SendStatus.REJECTED_VALIDATION, null, e.awsErrorDetails()?.errorCode(), e.message)
        } catch (e: MailFromDomainNotVerifiedException) {
            log.error("Postbox MailFromDomainNotVerified (deliveryId={}): sender identity drift, ALERT", email.deliveryId, e)
            recordMetric(email, SendStatus.PERMANENT_PROVIDER)
            EmailSendResult(SendStatus.PERMANENT_PROVIDER, null, "MailFromDomainNotVerified", e.message)
        } catch (e: NotFoundException) {
            // SES v2 maps "ConfigurationSetDoesNotExist" / missing template / missing identity
            // to NotFoundException. Treat as infrastructure drift — alert ops, no retry.
            log.error("Postbox NotFoundException (deliveryId={}, set={}): infrastructure drift, ALERT", email.deliveryId, email.configurationSet.postboxName, e)
            recordMetric(email, SendStatus.PERMANENT_PROVIDER)
            EmailSendResult(SendStatus.PERMANENT_PROVIDER, null, "NotFound", e.message)
        } catch (e: SendingPausedException) {
            // Account-level send pause is a TEMPORARY state Postbox enters on reputation drop;
            // it lifts within minutes-to-hours once the trigger conditions clear (or ops
            // intervenes). Map to TRANSIENT so Resilience4j retries + the outbox processor
            // replays once the pause is over. ALERT log so ops still gets paged.
            log.error("Postbox SendingPaused (deliveryId={}): account-level send pause, ALERT", email.deliveryId, e)
            recordMetric(email, SendStatus.TRANSIENT)
            EmailSendResult(SendStatus.TRANSIENT, null, "SendingPaused", e.message)
        } catch (e: TooManyRequestsException) {
            log.warn("Postbox TooManyRequests (deliveryId={}): throttled, will retry", email.deliveryId)
            recordMetric(email, SendStatus.RATE_LIMITED)
            EmailSendResult(SendStatus.RATE_LIMITED, null, "TooManyRequests", e.message)
        } catch (e: LimitExceededException) {
            log.warn("Postbox LimitExceeded (deliveryId={}): account quota, will retry", email.deliveryId)
            recordMetric(email, SendStatus.RATE_LIMITED)
            EmailSendResult(SendStatus.RATE_LIMITED, null, "LimitExceeded", e.message)
        } catch (e: SesV2Exception) {
            // Catch-all for unmapped SES exceptions — also covers IO / 5xx wrapped by the SDK.
            // Status code 4xx → validation; 5xx or unknown → TRANSIENT (will be retried by
            // Resilience4j and re-thrown if exhausted, then captured by the delivery layer for
            // the existing NotificationDeliveryRetryProcessor backoff).
            val statusCode = e.statusCode()
            val mapped = if (statusCode in 400..499) SendStatus.REJECTED_VALIDATION else SendStatus.TRANSIENT
            log.warn("Postbox SesV2Exception (deliveryId={}, status={}): {}", email.deliveryId, statusCode, e.message)
            recordMetric(email, mapped)
            EmailSendResult(mapped, null, e.awsErrorDetails()?.errorCode(), e.message)
        } catch (e: Exception) {
            // Last-resort: never let a checked or unchecked exception bubble out of a transport
            // call site. Caller persists DeliveryResult and the retry processor handles it.
            log.error("Postbox unexpected exception (deliveryId={})", email.deliveryId, e)
            recordMetric(email, SendStatus.TRANSIENT)
            EmailSendResult(SendStatus.TRANSIENT, null, e.javaClass.simpleName, e.message)
        }
    }

    private fun recordMetric(email: OutgoingEmail, status: SendStatus) {
        // PR-13 review-fix HIGH: shadow-send mirrors carry tags["shadow"]="true";
        // skip them in the per-template counter so dashboards / alert rules
        // built on `notification.email.template{...}` are not silently doubled
        // when ops shadow-opts a template in for staging validation. The
        // shadow's delivery is tracked separately via
        // `notification.email.shadow_send` (emitted from
        // EmailDeliveryService.maybeShadowSend).
        if (email.tags["shadow"] == "true") return
        val template = email.tags["template"] ?: "unknown"
        // ADR 0012 — engine tag added so the Grafana "Sends per engine" panel
        // shows the MJML→REACT_EMAIL cutover ramp. "unknown" template (defensive
        // fallback) routes via the default engine; resolve() is safe to call
        // with any string since EmailEngineFlag falls back to the global.
        val engine = engineFlag.resolve(template).name.lowercase()
        meterRegistry.counter(
            "notification.email.template",
            "template", template,
            "locale", email.tags["locale"] ?: "unknown",
            "role", email.tags["role"] ?: "unknown",
            "status", status.name.lowercase(),
            "engine", engine,
        ).increment()
    }

    private fun messageTag(name: String, value: String) =
        software.amazon.awssdk.services.sesv2.model.MessageTag.builder()
            .name(name)
            .value(value.take(256).replace(Regex("[^A-Za-z0-9_\\-]"), "_"))
            .build()
}
