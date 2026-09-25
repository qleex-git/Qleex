package com.qleex.auth

import com.qleex.security.JwtService
import com.qleex.users.entity.RefreshToken
import com.qleex.users.entity.User

/**
 * Mints the access token that pairs with a just-saved [refreshToken]: same session,
 * same surface. The ONLY way login/rotation paths should mint an AT.
 *
 * The surface (`srf` claim) is what JwtAuthFilter's cross-surface check compares;
 * a claim-less AT is treated as unbound and let through anywhere. Phone-OTP,
 * email-OTP, magic-link and registration-complete used to call
 * `generateAccessToken(user, sessionId)` by hand, dropping the surface — for 15
 * minutes after every such login a client-site token worked on the master site.
 */
fun JwtService.accessTokenFor(user: User, refreshToken: RefreshToken): String =
    generateAccessToken(user, refreshToken.sessionId, AuthSurface.fromName(refreshToken.surface))
