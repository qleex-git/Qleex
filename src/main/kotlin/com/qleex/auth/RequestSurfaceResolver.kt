package com.qleex.auth

import jakarta.servlet.http.HttpServletRequest
import org.springframework.stereotype.Component
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes

/**
 * Resolves the [AuthSurface] of an HTTP request from its headers.
 *
 * Browser API calls reach `api.qleex.com`, so the Host header is NOT the surface
 * — the surface is carried by the browser `Origin` (cross-origin XHR/fetch) or,
 * for the BFF→backend refresh hop (server-to-server, no Origin), the explicit
 * `X-Qleex-Surface` header the Next.js BFF forwards.
 */
@Component
class RequestSurfaceResolver {

    /** Resolve unambiguously or null (non-browser / unknown → caller skips enforcement). */
    fun resolveOrNull(request: HttpServletRequest?): AuthSurface? {
        if (request == null) return null
        return AuthSurface.resolveOrNull(
            surfaceHeader = request.getHeader("X-Qleex-Surface"),
            host = request.getHeader("Host"),
            origin = request.getHeader("Origin"),
        )
    }

    /** Resolve for the in-flight request bound to this thread, if any. */
    fun resolveCurrentOrNull(): AuthSurface? = resolveOrNull(currentRequest())

    private fun currentRequest(): HttpServletRequest? =
        (RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes)?.request
}
