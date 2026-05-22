# Wave 11 TS strict baseline (F23)

Captured 2026-05-21 via CLI override (no file modification):

```bash
cd qleex-web
npx tsc --noEmit --noUncheckedIndexedAccess --exactOptionalPropertyTypes 2>&1 | tee /tmp/ts-strict-baseline.log
```

## Total errors: **518**

Per plan template (`>500 = 4 commits`), Wave 11 ships as 4 sub-commits split by directory.

## Distribution by error code

| Code | Count | Meaning |
|---|---|---|
| TS2375 | 153 | `Type 'X' is not assignable to type 'Y' with 'exactOptionalPropertyTypes: true'.` — explicit optional vs `\| undefined` mismatch |
| TS2532 | 142 | `Object is possibly 'undefined'.` — `noUncheckedIndexedAccess` direct hit on `arr[0]` |
| TS2379 | 78 | Argument type mismatch with optional |
| TS2345 | 75 | Argument not assignable |
| TS18048 | 36 | `'X' is possibly 'undefined'.` |
| TS2322 | 20 | Assignment type mismatch |
| TS2769 | 9 | No overload matches |
| TS2719 | 2 | Two types with same name not identical |
| TS2488 | 1 | Iterator must have `Symbol.iterator` |
| TS2412 | 1 | Property in derived class missing |
| TS2339 | 1 | Property does not exist |

`TS2375` + `TS2379` (231 errors total) = `exactOptionalPropertyTypes` related — many can be fixed by switching `prop?: T` → `prop?: T | undefined` или by passing the field only when defined.

`TS2532` + `TS18048` (178 errors) = `noUncheckedIndexedAccess` — array/Map access without null check.

## Distribution by directory

| Directory | Errors |
|---|---|
| src/components/master | 117 |
| src/components/shared | 105 |
| src/app/master | 74 |
| src/lib/__tests__ | 26 |
| src/app/admin | 20 |
| src/components/location | 19 |
| src/features/masters | 16 |
| src/hooks/__tests__ | 15 |
| src/features/home | 11 |
| src/app/masters | 9 |
| src/lib/location | 8 |
| src/app/profile | 6 |
| src/features/master-profile | 5 |
| src/components/admin | 5 |
| src/components/salon | 4 |
| src/components/auth | 4 |
| src/app/support | 4 |
| src/lib/server | 3 |
| src/components/consent | 3 |
| src/styles/__tests__ | 2 |
| (other) | ~62 |

## Wave 11 split plan

4 sub-commits:

**11.1 (large hotspot)** — `src/components/master` + `src/components/location` (136 errors). Calendar + location components.
**11.2 (largest single dir)** — `src/components/shared` (105 errors). Shared UI components — likely high-impact, run last to absorb any test failures from earlier.
**11.3 (apps)** — `src/app/master` + `src/app/admin` + `src/app/masters` + `src/app/profile` + `src/app/support` + `src/app/auth` (~115 errors). Pages.
**11.4 (lib + tests + remaining)** — `src/lib`, `src/hooks`, `src/features`, `src/components/{admin,salon,auth,consent}`, `src/styles` (~162 errors).

Each sub-commit: `npx tsc --noEmit --noUncheckedIndexedAccess --exactOptionalPropertyTypes` zero errors **in that directory** (other directories still red until their turn). Final commit enables flags in `tsconfig.json` itself after all 4 sub-commits land.

## Effort revision

Plan v2 estimated 2-12h. With 518 errors:
- Tooling pass (mechanical fixes via codemod e.g. `!` for known-safe array access) — 2-3h
- Manual fixes for genuinely buggy null-derefs — 4-6h
- Test updates — 2-3h

Realistic: **8-12h spread over 4 sub-commits**. Single session insufficient; ~2 sessions с staging soak в каждой.

## Sample errors (top of /tmp/ts-strict-baseline.log)

Available at `/tmp/ts-strict-baseline.log` on Kirill's machine until reboot or `tmpwatch` clears. **Not committed to repo** (large + transient).
