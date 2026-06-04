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
     * userVerification is requested per-ceremony (preferred) in StaffMfaService. allowOriginPort
     * lets dev hosts (admin.localhost:3000) match; prod origins are exact https hosts.
     */
    @Bean
    fun relyingParty(props: WebAuthnProperties, credentialRepository: CredentialRepository): RelyingParty =
        RelyingParty.builder()
            .identity(RelyingPartyIdentity.builder().id(props.rpId).name(props.rpName).build())
            .credentialRepository(credentialRepository)
            .origins(props.origins.toMutableSet())
            .attestationConveyancePreference(AttestationConveyancePreference.NONE)
            .allowOriginPort(true)
            .build()
}
