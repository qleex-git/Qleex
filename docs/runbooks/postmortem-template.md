# Postmortem template

Copy this into `docs/postmortems/YYYY-MM-DD-<slug>.md` after every SEV1/SEV2 (and any SEV3 the team decides is worth retrospecting).

We do **blameless postmortems**: the goal is to find systemic causes, not to assign individual fault. If a person made a mistake, ask "what made the mistake easy?" — that's the action item, not the person.

---

```markdown
# YYYY-MM-DD — <one-line incident name>

**Severity**: SEV1 | SEV2 | SEV3
**Status**: Draft | Under review | Final
**Authors**: <names>
**Reviewers**: <names>
**Linked alerts**: <Alertmanager URLs>

## TL;DR

One paragraph: what happened, what was the impact, what we did, what we changed.

## Impact

- **Duration**: HH:MM Moscow → HH:MM Moscow (UTC equivalent)
- **Users affected**: <number or %>
- **Business impact**: <bookings lost, revenue, support tickets, etc.>
- **Detection**: <how we noticed — alert? user report? proactive monitoring?>
- **Detection-to-mitigation time**: <minutes>
- **Detection-to-resolution time**: <minutes>

## Timeline

All times Moscow timezone unless noted.

| Time | Event |
|---|---|
| HH:MM | First symptom (chronologically earliest) |
| HH:MM | Alert fired |
| HH:MM | On-call acknowledged |
| HH:MM | Mitigation step 1 |
| HH:MM | Mitigation step 2 |
| HH:MM | Service restored |
| HH:MM | Postmortem started |

Be specific. "Around 14:00" is useless; "14:03 — N's first 500 in Sentry" is useful.

## Root cause

What actually happened, technically. Be precise.

Avoid:
- "Human error" (always shallow — what enabled the human error?)
- "Bad code" (what about the code? was it tested? what assumption broke?)
- "We forgot" (what process would have prevented forgetting?)

Aim for:
- "The Flyway migration V31 used `||` for string concat in `COMMENT ON COLUMN`, which Postgres only allows in expression context, not DDL. The migration ran in test profile (which uses h2 / different parser) and was not exercised in CI against PG 18 before deploy. The error surfaced only at production startup."

## Five whys

1. Why did <symptom> happen?
2. Why did <answer 1> happen?
3. Why did <answer 2> happen?
4. Why did <answer 3> happen?
5. Why did <answer 4> happen?

Stop when you reach a systemic cause (process, tooling, organization) rather than another symptom.

## What went well

- <Things that limited the blast radius>
- <Tools / runbooks / monitoring that worked>
- <People who acted well>

Always have at least 2 entries. We learn from successes too.

## What went poorly

- <Things that made it worse or longer>
- <Missed signals>
- <Communication gaps>

Specific, factual, no blame.

## Where we got lucky

What could have made it worse but didn't?

> "If the audit-chain verifier had been disabled, we wouldn't have noticed the
> data corruption for hours longer. We were lucky to have W3.6 in place."

## Action items

| # | Action | Owner | Due | Severity |
|---|---|---|---|---|
| 1 | Add CI test that runs Flyway migrations against real PG 18 in matrix | <name> | YYYY-MM-DD | P0 |
| 2 | Update `docs/runbooks/deploy-rollback.md` with migration-rollback section | <name> | YYYY-MM-DD | P1 |
| 3 | Add Loki alert for "BUILD FAILED" in deploy logs | <name> | YYYY-MM-DD | P2 |

Severity:
- **P0**: must complete before next deploy
- **P1**: must complete within 30 days
- **P2**: nice-to-have, file as backlog item

## Glossary / context for outsiders

If terms or systems specific to Qleex appear, define them. The postmortem should be readable by a new hire.

## Links

- Sentry issue: <url>
- Grafana dashboard at incident time: <url>
- Slack thread / Telegram chat: <url>
- Related deploys: `<sha-before>..<sha-after>`
- Related migrations: `V31__notification_delivery_content.sql`
- Previous postmortems: <if any patterns>
```

---

## Filing process

1. **Within 24h of resolution**: someone (usually on-call) creates the postmortem doc with TL;DR + Impact + Timeline filled. Status: Draft.
2. **Within 5 business days**: full postmortem (including action items) drafted; tag reviewers.
3. **Within 7 business days**: review meeting (30 min). Action items assigned with owners and dates. Status: Under review.
4. **After review**: status → Final. Action items tracked separately in issue tracker.
5. **30/60/90-day check-ins**: do action items still make sense? Were they completed? File closing comments.

## Common pitfalls to avoid

- ❌ "We need better monitoring" — vague. ✅ "Add Prometheus alert for X with threshold Y."
- ❌ "We need better documentation" — vague. ✅ "Add section to runbook X covering scenario Y."
- ❌ "Engineer should have known" — blame. ✅ "Onboarding doc didn't cover this; add section."
- ❌ Open-ended action items with no owner or date. They never close.
- ❌ Skipping the postmortem because the incident "wasn't that bad" — over time the team blinds itself to recurring patterns.
