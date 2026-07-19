package com.qleex.notifications.push

import com.qleex.common.response.ApiResponse
import com.qleex.notifications.push.dto.PushEndpointInfoDto
import com.qleex.notifications.push.dto.RegisterPushEndpointDto
import com.qleex.notifications.push.dto.UnregisterPushEndpointDto
import com.qleex.notifications.push.dto.VapidPublicKeyDto
import com.qleex.notifications.push.enums.PushPlatform
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/app/push")
class PushController(
    private val pushEndpointService: PushEndpointService,
    private val properties: WebPushProperties,
    private val vapidKeyService: VapidKeyService,
) {
    @GetMapping("/vapid-key")
    fun getVapidKey(): ResponseEntity<ApiResponse<VapidPublicKeyDto>> {
        // Return the browser-facing applicationServerKey (uncompressed base64url),
        // NOT the stored X509 wrapper — see VapidKeyService. Null when keys are
        // unset/invalid, which also covers the "not configured" case.
        val applicationServerKey = vapidKeyService.applicationServerKeyBase64Url()
        if (!properties.enabled || !properties.web.enabled || applicationServerKey == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiResponse(success = false, error = "Push notifications are not available"))
        }
        return ResponseEntity.ok(ApiResponse(success = true, data = VapidPublicKeyDto(applicationServerKey)))
    }

    @PostMapping("/register")
    fun register(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: RegisterPushEndpointDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<PushEndpointInfoDto>> {
        val isNative = (dto.platform ?: PushPlatform.WEB) != PushPlatform.WEB
        val channelEnabled = if (isNative) properties.native.enabled else properties.web.enabled
        if (!properties.enabled || !channelEnabled) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiResponse(success = false, error = "Push notifications are not available"))
        }
        val info = pushEndpointService.subscribe(user, dto, request.getHeader("User-Agent"))
        return ResponseEntity.ok(ApiResponse(success = true, data = info))
    }

    @DeleteMapping("/unregister")
    fun unregister(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: UnregisterPushEndpointDto,
    ): ResponseEntity<ApiResponse<Nothing?>> {
        pushEndpointService.unsubscribe(user, dto.endpoint, dto.platform ?: PushPlatform.WEB)
        return ResponseEntity.ok(ApiResponse(success = true, data = null))
    }

    @GetMapping("/endpoints")
    fun listEndpoints(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<PushEndpointInfoDto>>> {
        val endpoints = pushEndpointService.listForUser(user.id!!)
        return ResponseEntity.ok(ApiResponse(success = true, data = endpoints))
    }
}
