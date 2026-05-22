# Wave 11 strategy + fresh baseline (re-measured 2026-05-21 late)

Wave 0 measured **518 TS errors** with both `noUncheckedIndexedAccess` +
`exactOptionalPropertyTypes` enabled. Fresh re-measurement after the
30+ frontend commits across Waves 6-9: **519 errors** (+1, negligible
drift). The plan template treats this as the >500 bucket → 4-sub-commit
split.

## Strategic split — two flags, not just sub-directories

Re-measurement also captured what each flag contributes:

| Flag combo | Errors |
|---|---|
| `noUncheckedIndexedAccess` alone | **266** |
| `exactOptionalPropertyTypes` alone | ~253 (519 − 266) |
| Both together | 519 |

The two flags target different bug classes:

- **`noUncheckedIndexedAccess`** — catches real array-out-of-bounds bugs
  (`arr[i]` returns `T | undefined`). Higher safety value.
- **`exactOptionalPropertyTypes`** — refuses to widen `{ x?: T }` to
  `{ x?: T | undefined }` on assignment. Mostly API-ergonomics; the
  TS2375/TS2379 errors are real but rarely indicate prod bugs (the
  affected receiving types usually do tolerate `undefined`).

Recommendation: tackle `noUncheckedIndexedAccess` first as **Wave 11a**
(higher safety, smaller scope at 266 errors). Then
`exactOptionalPropertyTypes` as **Wave 11b** later (lower urgency,
253 more errors).

## Pilot fix (already committed, validation example)

`src/styles/__tests__/token-enforcement.test.ts:91,96` — two TS2532
errors from `lines[i]` inside a `for (let i = 0; i < lines.length;
i++)` loop. Fix pattern: cache `arr[i]` in a `const x = arr[i]!`
local because the loop invariant guarantees in-bounds. Documented
inline.

Use this as the template for the other 264 TS2532/TS18048 sites.

## Wave 11a split (266 errors → 4 sub-commits)

Per Wave 0 template (>200 errors = split per-directory). New
distribution measured today:

| Sub-commit | Directories | Errors |
|---|---|---|
| 11a.1 | `src/lib/**` + `src/styles/**` + small features | ~30 |
| 11a.2 | `src/app/master/**` + `src/app/admin/**` + `src/app/support/**` | ~52 |
| 11a.3 | `src/components/master/**` | ~92 |
| 11a.4 | `src/components/shared/**` + remaining | ~92 |

Each sub-commit:
1. Fix that directory's TS2532 + TS18048 errors using the pilot pattern.
2. Run `npx tsc --noEmit --noUncheckedIndexedAccess` to confirm error
   count drops by exactly that directory's contribution.
3. Full vitest to confirm no regressions.
4. Commit + push. Flag NOT enabled in `tsconfig.json` yet — sub-commits
   are "fix-without-enable".

Final commit (Wave 11a.5):
1. Enable `noUncheckedIndexedAccess: true` in `tsconfig.json`.
2. Verify `npx tsc --noEmit` zero errors.
3. Lock-in via CI.

## Wave 11b — `exactOptionalPropertyTypes` (deferred)

Same split pattern over ~253 TS2375 + TS2379 errors. Most fixes will
be in DTO/interface definitions (adding `| undefined` to the
receiving prop type so the assignment widens cleanly), rather than at
call sites — which is a different mechanical pattern from Wave 11a.

Schedule as a separate plan once 11a is fully landed + soaked.

## Error class breakdown (reference)

```
153 TS2375  — exactOptionalPropertyTypes target props need '| undefined'
142 TS2532  — Object is possibly 'undefined' (array access)
 79 TS2379  — argument type optional-mismatch on function calls
 75 TS2345  — argument not assignable
 36 TS18048 — value 'possibly undefined' on optional union
 20 TS2322  — assignment type mismatch
  9 TS2769  — no overload matches
  2 TS2719  — two types same name not identical
  1 TS2488  — iterator must have Symbol.iterator
  1 TS2412  — property in derived class missing
```

## Pilot validation log

- Pilot commit: TS errors `src/styles/**` count went 2 → 0.
- `npx vitest run` → 2996/2996 passed.
- Pattern `arr[i]!` inside `for (let i = 0; i < arr.length; i++)` loop
  is valid for invariant-bounded access; do NOT apply to user-input-
  driven indexing or `arr.find()` results.
