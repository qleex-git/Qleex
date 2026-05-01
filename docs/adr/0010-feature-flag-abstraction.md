# 0010. `FeatureFlagService` abstraction (env now, Unleash later)

Date: 2026-04-30
Status: Accepted

## Context

Feature flags before W9.1 were scattered across the codebase as
`@Value("${app.payments.enabled}")`, `@ConditionalOnProperty`, and ad-hoc
`if (env == "staging")` checks. Three problems:

1. **No single inventory**. We had ~6 production flags but nowhere to read
   "all flags currently in the codebase".
2. **Restart-coupled**. Flipping `PAYMENTS_ENABLED` required a redeploy.
   That's correct for safety toggles but wrong for staged rollouts and A/B
   experiments — both of which we'll need post-launch.
3. **Migration cost**. Once we adopt a flag service (Unleash, LaunchDarkly,
   Flipper), every existing call site has to change. The longer we delay,
   the more sites.

## Decision

`com.qleex.featureflags.FeatureFlagService` is the single API for flag
lookups:

```kotlin
flags.isEnabled("chaos.injector.enabled", default = false)
flags.variant("ab.master-card-style", default = "control")
flags.isReady()  // for health surfaces
```

Two implementations, picked at startup by `app.feature-flags.provider`:

- **`EnvFeatureFlagService`** (default): reads Spring `Environment` under
  `app.feature-flags.<flag>`. Falls back to legacy `app.<flag>` key so the
  migration from `@Value("${app.payments.enabled}")` to
  `flags.isEnabled("payments.enabled")` doesn't need an env-var rename.
- **`UnleashFeatureFlagService`**: wraps `io.getunleash:unleash-client-java:9.2.6`,
  polls every 10s, caches in process. Active when
  `app.feature-flags.provider=unleash` AND `unleash.url` is set; otherwise
  the bean factory falls through to env (config typo can't crash app).

Flag names are `dot.separated.lower.kebab` to match Spring's relaxed
property binding.

`docs/feature-flags.md` is the inventory of operational flags. CI guards
against drift via `scripts/check-feature-flags.sh` (W3.9 part 5,
commit `36e561d`):

- **UNKNOWN flag**: used in code via `flags.isEnabled("X")` but missing
  from inventory → CI fails.
- **STALE flag**: in inventory but no code reference → CI fails.

The script scopes to the `## Flag inventory` markdown section so other
tables in the doc don't pollute the comparison.

## Consequences

**Easier:**
- Adding a new flag is one row in `docs/feature-flags.md` + a call site.
- Flipping to Unleash later is one config change per environment, no code
  changes.
- Stale flags get caught by CI instead of accumulating as dead branches.

**Harder:**
- Two providers means two test paths. Mitigated by `EnvFeatureFlagServiceTest`
  + the integration smoke that runs `provider=env` in CI.
- The legacy-fallback path (`app.<flag>`) is a footgun if someone names a
  new flag the same as an existing Spring property — discovery is "the
  flag mysteriously returns the wrong value at boot". Convention review at
  PR time is the mitigation.

**Traded off:**
- We picked Unleash over LaunchDarkly because it's self-hostable
  (Russia-resident, no third-party data flow). LaunchDarkly would have been
  faster to spin up. Unleash server is post-launch ops work — until then,
  `provider=env` is the operational default.

## Migration plan

Existing `@ConditionalOnProperty` flags (`payments.enabled`,
`turnstile.enabled`, `oauth.{google,apple}.enabled`, `payouts.enabled`,
`push.web.enabled`) stay startup-time until there's a concrete need to flip
them at runtime. Per-flag migration is one PR each — not a coordinated big
bang.
