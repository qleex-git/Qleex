package com.qlee.auth.oauth

import com.qlee.common.response.ErrorCode

class OAuthProviderDisabledException(provider: String) :
    RuntimeException("OAuth provider '$provider' is currently disabled") {
    val errorCode: ErrorCode = ErrorCode.OAUTH_PROVIDER_DISABLED
}
