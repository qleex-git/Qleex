# Apple Sign-In (Apple OAuth)

**I-block**: I27-12
**Effort**: 1-3 days (Apple Developer account approval lag for first-time)
**Pre-requisites**: Apple ID, paid Apple Developer Program enrolment ($99/year), Privacy Policy + Terms live
**Cost**: $99/year for the Developer Program

Less commonly used in RU than Google, but iOS App Store requires
"Sign in with Apple" if your app offers any other social-sign-in.
Plan to enable when launching the iOS native app (post-MVP, see
infra-plan I50-2).

## Pre-flight

- [ ] Apple Developer Program subscription active (https://developer.apple.com/programs/enroll/).
      Renews annually; auto-payment recommended.
- [ ] Privacy Policy URL: `qleex.com/legal/privacy`.

## Walkthrough

### Step 1 — App ID

1. https://developer.apple.com/account → Certificates, IDs & Profiles
   → Identifiers → Add → App IDs → Type: App.
2. Bundle ID: `com.qleex.app` (reverse-DNS).
3. Capabilities: enable "Sign In with Apple".
4. Save.

### Step 2 — Service ID (this is the "client_id" for web sign-in)

1. Identifiers → Add → Services IDs.
2. Identifier: `com.qleex.web`.
3. Description: "Qleex Web Sign In with Apple".
4. Enable "Sign In with Apple" → Configure:
   - Primary App ID: select the App ID from Step 1.
   - Domains and Subdomains: `qleex.com`, `master.qleex.com`.
   - Return URLs:
     - `https://qleex.com/auth/apple/callback`
     - `https://master.qleex.com/auth/apple/callback`
5. Save. The Services ID becomes the `APPLE_CLIENT_ID` env value.

### Step 3 — domain verification

Apple requires hosting a verification file on each domain you
listed:

1. Apple console shows a download for `apple-developer-domain-association.txt`.
2. Place at `https://qleex.com/.well-known/apple-developer-domain-association.txt`
   (and same on `master.qleex.com`).
3. Click "Verify" in Apple console.

### Step 4 — Sign In with Apple key (optional, for ID-token validation)

Apple's ID tokens are JWT-signed; backend validates against Apple's
public JWKS at `https://appleid.apple.com/auth/keys`. No private
key on our side needed if we use the ID-token flow only.

If you ever switch to the auth-code flow (rarely necessary), you'd
generate a private key here. Skip for now.

## Map results to env vars

| Apple Console | `.env.prod` / Lockbox |
|---|---|
| Services ID `com.qleex.web` | `APPLE_CLIENT_ID` |
| (toggle, default off) | `app.auth.oauth.apple.enabled=true` |

## Verification

```bash
# 1. JWKS reachable
curl -fsS https://appleid.apple.com/auth/keys | jq '.keys[0].kty'
# Expected: "RSA"

# 2. Frontend sign-in flow
# Toggle on staging → "Войти через Apple" button on /auth →
# Apple consent → redirect → backend validates ID token →
# OAUTH_LOGIN audit event with provider='apple'.

# 3. Disabled state safe
# Toggle off → endpoint returns 403 OAuthProviderDisabledException.
```

## Common pitfalls

- **Domain verification file 404**: Apple's verifier is strict — file
  must serve `text/plain`, exact bytes from Apple's download. Any
  CDN minification or HTML wrapper kills it.
- **Subdomain coverage**: each subdomain needs its own verification
  file (Apple checks each Domain entry separately).
- **Annual key rotation by Apple**: their JWKS endpoint rotates
  signing keys. Backend's `AppleOAuthService` re-fetches JWKS and
  caches with TTL — verify it still works after Apple's key
  rotation events (every ~6 months).
- **Email relay vs real email**: Apple gives users a "Hide my
  email" option which sends a `private-relay@privaterelay.appleid.com`
  address. Backend must accept these as valid emails. Already
  handled in `AppleOAuthService`.

## Rotation

Services ID doesn't rotate by default. If compromised: Apple console
→ delete → recreate → Lockbox swap → restart backend.

## See also

- [`google-oauth.md`](google-oauth.md) (parallel flow)
- Apple Sign In docs: https://developer.apple.com/documentation/sign_in_with_apple
