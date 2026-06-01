# Feature Flags

> Status: W9.1 + W9.4 (2026-04-30). Abstraction live; Unleash adapter
> compiled but no Unleash server provisioned yet — `provider=env` is
> the operational default.

## Why

Decouple flag-decisions from the deployment cycle:
- Toggle a code path in <30s (no rebuild, no restart) once the Unleash
  adapter is wired.
- A/B test variants without scattering `if (envName == ...)` checks.
- Roll out incrementally: 1% → 10% → 100% via Unleash gradual-rollout
  strategy.

The current pre-launch posture uses the env-based provider so flags
behave identically to existing `${VAR:default}` reads — no regression
risk during the migration period.

## API

```kotlin
@Service
class BookingService(
    private val flags: FeatureFlagService,
) {
    fun create(...) {
        val paymentsEnabled = flags.isEnabled("payments.enabled", default = false)
        if (paymentsEnabled) { ... }
    }
}
```

Flag-name convention: `dot.separated.lower.kebab`. Matches Spring's
relaxed property binding so the env provider can map directly:

| Flag                       | Env provider reads             |
|----------------------------|--------------------------------|
| `payments.enabled`         | `app.feature-flags.payments.enabled` (or legacy `app.payments.enabled`) |
| `chaos.injector.enabled`   | `app.feature-flags.chaos.injector.enabled` |

The legacy fallback (`app.<flag>`) lets a caller migrate from
`@Value("\${app.payments.enabled}")` to `flags.isEnabled("payments.enabled")`
without coordinating an env-var rename.

## Providers

### `env` (default)

`EnvFeatureFlagService` reads Spring `Environment`. Same source as
`@Value` — change requires a redeploy. Useful for compile-time-style
toggles that genuinely need a restart anyway (DB-schema-driven flags,
auth provider toggles).

```yaml
app:
  feature-flags:
    provider: env
    payments.enabled: true
    chaos.injector.enabled: false
```

### `unleash`

`UnleashFeatureFlagService` polls a self-hosted Unleash every 10s
(default) and caches decisions in-process. Flag-decision is a memory
hit, not a network round-trip.

```yaml
app:
  feature-flags:
    provider: unleash
    unleash:
      app-name: qleex-backend
      instance-id: ${HOSTNAME}
      url: https://unleash.qleex.com/api/
      token: ${UNLEASH_TOKEN}
```

Failure mode: if Unleash is unreachable on cold start, every flag
returns its `default`. After the first successful poll, the cache
survives further outages.

When this gets activated:
1. Provision Unleash (docker-compose service + dedicated Postgres).
2. Define flags in the Unleash UI matching the names used in code.
3. Set `FEATURE_FLAGS_PROVIDER=unleash` + `UNLEASH_URL` +
   `UNLEASH_TOKEN` in `.env.prod`.

## Flag inventory

Flags currently consulted by the codebase. When adding a new one,
update this table.

| Flag                       | Default | Owner          | Notes |
|----------------------------|---------|----------------|-------|
| `chaos.injector.enabled`   | false   | infra          | Staging-only; bean is `@Profile("staging")`. |
| `mobile.booking.enabled`    | true    | mobile         | Mobile kill-switch (GET /api/v1/public/config): client booking flow. Fail-open. |
| `mobile.chat.enabled`       | true    | mobile         | Mobile kill-switch: in-app chat. Fail-open. |
| `mobile.gift-cards.enabled` | true    | mobile         | Mobile kill-switch: gift cards. Fail-open. |
| `mobile.payments.enabled`   | false   | mobile         | Mobile kill-switch: payments UI. Fail-closed (money). |

(Migration of `payments.enabled`, `turnstile.enabled`, `oauth.google.enabled`,
`oauth.apple.enabled`, `payouts.enabled`, `push.web.enabled` to this
abstraction is a follow-up — they currently use `@ConditionalOnProperty`
or direct `@Value` reads and stay that way until there's a concrete
need to flip them at runtime.)

## Adding a flag

1. Pick a name. Read existing inventory; reuse if a logical match
   exists. Don't introduce two flags that gate the same code path.
2. Set the default in `application.yml`:
   ```yaml
   app:
     feature-flags:
       my.new.flag: false
   ```
3. Read it in code:
   ```kotlin
   if (flags.isEnabled("my.new.flag", default = false)) { ... }
   ```
4. Add a row to the table above.
5. Once Unleash is up, mirror the flag definition in the Unleash UI.

## Anti-patterns

- **Flags that never get removed.** A flag at 100% rollout for >180
  days is technical debt. CI fails the build on stale flags via
  `scripts/check-feature-flags.sh` — reconciles every
  `flags.isEnabled("X")` / `flags.variant("X")` call against the
  inventory table above. Two failure modes:
    - Unknown: in code, not in inventory (typo or doc gap).
    - Stale: in inventory, no code reference (flag is dead — remove it).
- **Branching on environment.** Use a flag, not `if (profile == "staging")`.
  Profile checks are less observable, less toggleable, and fragment
  the test surface.
- **Silently defaulting to `true` for safety toggles.** Default `false`;
  explicit opt-in. Reasoning: an outage of the flag provider must not
  silently widen the blast radius.
