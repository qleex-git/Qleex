# Runbook — Email templates

The transactional email pipeline: how the 21 MJML sources turn into the HTML
that lands in a user's inbox, how to add a new template, how to preview locally
without sending, and what to check before merging template changes.

## TL;DR

- MJML sources live in `src/main/resources/email-src/`, plain-text
  companions in `src/main/resources/templates/email/*.txt`.
- `./gradlew compileEmailTemplates` rebuilds `src/main/resources/templates/email/*.html`
  via the project-local Node toolchain (auto-installed by gradle-node-plugin —
  no system Node required).
- Compiled HTML files are committed so reviewers can read what ships.
- Preview every template × locale × role at `http://localhost:8080/api/v1/admin/email-preview`
  (admin role only). Same renderer, same fixtures, same headers as production.
- All 8 compliance headers are populated automatically by `EmailTemplateRenderer`;
  no template can ship without them. See `EmailTemplateRenderer.REQUIRED_HEADERS`.

## File layout

```
src/main/resources/
  email-src/                            # MJML sources (NOT shipped to runtime)
    _layout.mjml                        # 600 px wrapper, header, footer, slot
    _partials/                          # mj-include'd from templates + layout
      preview.mjml
      header.mjml
      cta.mjml
      legal_footer.mjml
      reason_for_receipt.mjml
    booking-confirmed.mjml              # one MJML per event type
    otp-login.mjml
    ... (21 total — see ls email-src/*.mjml)
  templates/email/                      # COMPILED — what Spring Boot reads
    booking-confirmed.html              # MJML → juice-inlined → html-validate-clean
    booking-confirmed.txt               # hand-written plain-text companion
    ... (one .html + one .txt per template)
  messages/email/
    email.properties                    # default (RU)
    email_ru.properties                 # explicit RU
    email_en.properties                 # EN translations
    legal.properties / legal_ru / _en   # legal entity boilerplate
```

## Adding a new template

1. **Decide the event type** — should match the `eventType` column on
   `notification_deliveries` so engagement metrics can break down by template.
2. **Create the MJML source** — `src/main/resources/email-src/<event-type>.mjml`.
   Include the layout: `<mj-include path="./_layout.mjml" />` is the wrong
   pattern (we use a full-page approach); copy the structure of an existing
   template (`booking-confirmed.mjml` is the canonical example).
3. **Subject + preview text** — add the two i18n keys to
   `messages/email/email.properties` (RU) AND `messages/email/email_en.properties` (EN):
   ```
   <event-type>.subject=Подтверждение записи · Qleex
   <event-type>.preview=Ваша запись подтверждена.
   ```
   Missing keys throw at render time (`useCodeAsDefaultMessage = false`) — that
   is by design, not a bug.
4. **Plain-text companion** — `src/main/resources/templates/email/<event-type>.txt`.
   Hand-written, NOT regex-stripped from HTML. Same Thymeleaf engine renders
   it (templateMode=TEXT), same model variables available.
5. **Compile** — `./gradlew compileEmailTemplates`. Output is committed:
   ```
   src/main/resources/templates/email/<event-type>.html
   ```
6. **Add a fixture** — `src/main/kotlin/com/qleex/notifications/content/EmailPreviewFixtures.kt`.
   This seeds the model variables for preview AND tests, ensuring the preview
   tool's HTML matches what `EmailTemplateRendererTest` asserts.
7. **Wire the sender** — typically a new branch in
   `BookingEmailSmsNotificationHandler` or its receipt counterpart that builds
   `EmailContent` via `NotificationContentBuilder.buildEmail(...)`. The unit
   test for the handler asserts the right template + locale flows through.
8. **Add to the feature flag** — if it's a new category, add it to
   `SyntheticEmailCategory` (in `EmailFeatureFlag.kt`) and wire it into the
   handler's `EmailFeatureFlag.isEnabled(...)` call.
9. **Preview cross-client** — start the server (`./gradlew bootRun
   --args='--spring.profiles.active=local'`), open
   `http://localhost:8080/api/v1/admin/email-preview/<event-type>?locale=ru&role=client`,
   confirm the rendered HTML matches expectations. Repeat for `en` and
   `role=master` if the template has master-side copy.

## Editing an existing template

- Edit `email-src/<name>.mjml`. Save.
- `./gradlew compileEmailTemplates` (or just `./gradlew build` — the task is
  wired as a `processResources` dependency so it runs automatically).
- Review the diff in `src/main/resources/templates/email/<name>.html`. The CI
  drift-guard (`.github/workflows/email-templates-drift.yml`) fails if the
  compiled HTML doesn't match the MJML source.
- If the change touches model variables, update both `EmailPreviewFixtures` AND
  the relevant `messages/email/email_*.properties` keys.

## Preview locally

The preview tool uses the SAME renderer + fixtures as the runtime. Browse to:

```
http://localhost:8080/api/v1/admin/email-preview                          # index
http://localhost:8080/api/v1/admin/email-preview/<template>?locale=ru&role=client
http://localhost:8080/api/v1/admin/email-preview/<template>/text?locale=ru&role=client
```

Authentication: requires `STAFF` authority (Qleex convention). On a fresh
local DB, seed a STAFF user via the `seed-data.sql` Flyway baseline.

## What can go wrong

| Symptom | Cause | Fix |
|---|---|---|
| `compileEmailTemplates` exits 9 | Host's `NODE_OPTIONS` exports a flag the project-local Node 20 rejects (e.g. `--no-experimental-webstorage` from a vitest workaround). | The build script clears NODE_OPTIONS for spawned Node processes — see `build.gradle.kts:241`. If exit 9 still happens, run `unset NODE_OPTIONS` in the shell first. |
| `TemplateInputException: Error resolving template "email/<name>"` | Compiled `templates/email/<name>.html` is missing — usually because `compileEmailTemplates` was skipped (Gradle cached output, or the source was edited but the IDE didn't trigger build). | `./gradlew compileEmailTemplates --rerun-tasks`. |
| `NoSuchMessageException: No message found under code '<key>' for locale '<locale>'` | i18n key missing from one of the two locale property files. | Add the key to BOTH `email.properties` (RU default) AND `email_en.properties`. The `useCodeAsDefaultMessage = false` setting throws by design. |
| `OutgoingEmail missing required headers: [...]` at runtime | Renderer didn't populate the 8 compliance headers — usually a hand-rolled bypass that doesn't go through `EmailTemplateRenderer.render()`. | Route the send through `EmailDeliveryService.send` which calls `email.requireCompleteHeaders()` before SES SDK invocation. |
| Preview tool 404s on `/api/v1/admin/email-preview/...` | User isn't STAFF, or local DB hasn't been seeded with a STAFF row. | Apply baseline migration; create a STAFF user via the seed SQL or the admin onboarding flow. |
| `<title>` doesn't match subject in tests | EN subjects with apostrophes (e.g. `tomorrow's`) get HTML-entity-escaped to `&#39;` inside `<title>` — a real-world rendering, not a bug. | Test compares both raw and entity-escaped forms (see `EmailTemplateRendererTest`); if you're writing a new assertion, normalise on the same set of escapes. |

## Acceptance gate before merge

- [ ] `./gradlew compileEmailTemplates` clean, html-validate clean.
- [ ] `./gradlew test --tests 'com.qleex.notifications.content.*'` green.
- [ ] Preview every (template × locale) you touched in a browser.
- [ ] If the change shipped new copy, the i18n keys are present in BOTH RU and EN files.
- [ ] Compiled HTML diff in `src/main/resources/templates/email/` is reviewed
      and committed (the CI drift-guard rejects PRs that change MJML without
      regenerating HTML).
