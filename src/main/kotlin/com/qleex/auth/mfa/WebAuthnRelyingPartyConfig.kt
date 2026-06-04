package com.qleex.auth.mfa

import com.yubico.webauthn.CredentialRepository
import com.yubico.webauthn.RelyingParty
import com.yubico.webauthn.data.AttestationConveyancePreference
import com.yubico.webauthn.data.RelyingPartyIdentity
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
class WebAuthnRelyingPartyConfig {

    /**
     * The relying party. rpId is pinned per-env (immutable — see WebAuthnProperties); origins
     * cover both staff sub-sites. attestation=none (no privacy/complexity cost for a 2nd factor);
     * userVerification is requested per-ceremony (preferred) in StaffMfaService.
     *
     * allowOriginPort is enabled ONLY for the localhost (dev) rpId so `admin.localhost:3000` matches;
     * a real domain rpId pins exact https origins (no port widening) — the prod posture.
     */
    @Bean
    fun relyingParty(props: WebAuthnProperties, credentialRepository: CredentialRepository): RelyingParty {
        val isDev = props.rpId.equals("localhost", ignoreCase = true)
        return RelyingParty.builder()
            .identity(RelyingPartyIdentity.builder().id(props.rpId).name(props.rpName).build())
            .credentialRepository(credentialRepository)
            .origins(props.origins.toMutableSet())
            .attestationConveyancePreference(AttestationConveyancePreference.NONE)
            .allowOriginPort(isDev)
            .build()
    }
}
