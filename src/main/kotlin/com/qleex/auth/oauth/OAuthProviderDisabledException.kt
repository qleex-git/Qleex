package com.qleex.auth.oauth

import com.qleex.common.response.ErrorCode

class OAuthProviderDisabledException(provider: String) :
    RuntimeException("OAuth provider '$provider' is currently disabled") {
    val errorCode: ErrorCode = ErrorCode.OAUTH_PROVIDER_DISABLED
}
