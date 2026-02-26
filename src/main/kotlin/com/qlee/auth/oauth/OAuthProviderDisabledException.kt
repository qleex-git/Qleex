package com.qlee.auth.oauth

class OAuthProviderDisabledException(provider: String) :
    RuntimeException("OAuth provider '$provider' is currently disabled")
