# Google OAuth

**I-block**: I27-11
**Effort**: ~30 min
**Pre-requisites**: Google Cloud Console account, `qleex.com` ownership confirmed
**Cost**: free

OAuth Sign-in — secondary auth path. Currently OFF
(`app.auth.oauth.google.enabled=false`) at launch; activate via env
flip after primary OTP flow has burn-in time.

## Pre-flight

- [ ] Privacy Policy + Terms of Service live at predictable URLs:
      `qleex.com/legal/privacy`, `qleex.com/legal/terms`. Google's
      OAuth verification reviewer reads these.
- [ ] App-logo asset (120×120 PNG, ≤1MB).

## Walkthrough

1. https://console.cloud.google.com → "Select project" → "New project"
   → name `Qleex Production`. Select.
2. **APIs & Services → OAuth consent screen** → User type "External" →
   create.
3. App information:
   - App name: `Qleex`
   - User support email: `support@qleex.com`
   - App logo: upload PNG.
   - Application home page: `https://qleex.com`
   - Application privacy policy: `https://qleex.com/legal/privacy`
   - Application terms of service: `https://qleex.com/legal/terms`
   - Authorized domains: `qleex.com`
   - Developer contact: `support@qleex.com`
4. Scopes → "Add or Remove Scopes" → select `email`, `profile`,
   `openid`. NO others (least privilege).
5. Test users: add your founder email + any QA accounts so you can
   test before Google verification.
6. Submit for verification (the public-launch gate). Verification
   takes 1-7 days for `email/profile/openid` scopes (these are
   "non-sensitive"; broader scopes take weeks).
7. **APIs & Services → Credentials** → "Create credentials" → OAuth
   client ID:
   - Application type: Web application
   - Name: `qleex-prod`
   - Authorized JavaScript origins:
     `https://qleex.com`, `https://master.qleex.com`
   - Authorized redirect URIs: NONE (we use the ID-token flow,
     not auth-code; backend validates the ID token directly).
8. Copy the **Client ID** (looks like `1234567890-abcdef.apps.googleusercontent.com`).
   Client Secret NOT needed (ID-token flow).

## Map results to env vars

| Google Console | `.env.prod` / Lockbox |
|---|---|
| OAuth Client ID | `GOOGLE_CLIENT_ID` |
| (toggle, default off) | `app.auth.oauth.google.enabled=true` |

Backend `GoogleOAuthService` validates incoming ID tokens against
Google's JWKS endpoint — no client secret required.

## Verification

```bash
# 1. Toggle on temporarily (in staging first)
# Set GOOGLE_CLIENT_ID + app.auth.oauth.google.enabled=true →
# restart backend.

# 2. Frontend sign-in flow
# Visit https://staging.qleex.com/auth → "Войти через Google" appears.
# Click → Google consent → redirect back → backend issues JWT.
# audit_events shows action='OAUTH_LOGIN', metadata.provider=google.

# 3. Disabled state still safe
# Set app.auth.oauth.google.enabled=false → endpoint returns 403
# OAuthProviderDisabledException (already covered by tests).
```

## Common pitfalls

- **Verification rejected**: Google flags privacy/ToS pages that
  don't disclose data sharing with subprocessors. Make sure both
  pages list T-Bank, Yandex Cloud, Sentry, etc.
- **Authorized origins mismatch**: hostname typo → "redirect_uri_mismatch".
  Easy fix, but burns 5+ min per round-trip with Google.
- **Test mode quota**: pre-verification you can have ≤100 test
  users. Don't promote to "production verification" until you
  finish in-app flow refinements.
- **Logo size mismatch**: 120×120 hard requirement; non-square logos
  rejected.

## Rotation

Client IDs don't typically rotate (no secret). If compromised
somehow (token leak): Console → Credentials → delete + recreate.
Update Lockbox `GOOGLE_CLIENT_ID`. Frontend doesn't need this env
(ID is public).

## See also

- [`apple-oauth.md`](apple-oauth.md) (parallel flow)
- Google OAuth docs: https://developers.google.com/identity/openid-connect/openid-connect
