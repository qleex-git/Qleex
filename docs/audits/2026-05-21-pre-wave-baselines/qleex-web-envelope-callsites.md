# F10 envelope callsite inventory (qleex-web)

Captured 2026-05-21 from mac-dev branch.

## Counts

| Pattern | Count | Note |
|---|---|---|
| `.data!` | 73 | mostly TanStack Query `queryFn` returns |
| `.success` | 159 | **95% are `toast.success(...)`** — not envelope checks |
| `.errorCode` | 8 | all `err.response?.data?.errorCode` in catch blocks |

## `.data!` classification

After audit of all 73 sites:

- **~65 sites** = `.then((r) => r.data.data!)` inside `useQuery` / `useMutation` `queryFn` or `.mutationFn`. **Safely converts** because axios interceptor throw'ing on `success:false` raises before `.then` runs; React Query handles thrown errors via `isError`. После Wave 6 envelope guard эти сайты не нуждаются в изменении.
- **~5 sites** = `setState(res.data.data!)` после await (e.g. `setUser(res.data.data!)`, `setUploadResult(res.data!)`). **Needs work** — даже после envelope guard, `data` может быть undefined если backend вернул успешный ответ без data. Заменить на explicit guard.
- **~3 sites** = `qc.setQueryData(['admin', 'user', id], res.data.data!)` — same as above.

### Top 5 representative `.data!` sites

```
src/app/admin/email-campaigns/[id]/page.tsx:77   — queryFn pattern (safe)
src/app/admin/users/[id]/page.tsx:58              — setQueryData pattern (NEEDS WORK)
src/features/auth/AdminAuthPage.tsx:51            — const tokens = res.data.data! (NEEDS WORK — auth-critical)
src/components/salon/SalonLocationSection.tsx:40  — queryFn pattern (safe)
src/lib/upload-api.ts:52                          — const { uploadUrl, ...} = resp.data! (NEEDS WORK)
```

## `.success` classification (sample of 30 read)

| Category | Approx count |
|---|---|
| `toast.success(...)` | 145 |
| TanStack Query `onSuccess` callback | 8 |
| Actual envelope `if (r.data.success)` branch | ~6 |

The 6 actual envelope-branch sites that need refactor:
- (need targeted grep — patterns like `if (!response.data.success)` or `if (data?.success === false)`)

## `.errorCode` classification

All 8 sites read `err.response?.data?.errorCode` in `catch` blocks — these handle backend business errors (`EMAIL_REQUIRED_FOR_BOOKING`, slug conflicts, etc.) — envelope guard's `ApiError` class must expose `errorCode` field so these continue to work via `error.errorCode` instead of `err.response.data.errorCode`.

## Wave 6 implementation plan adjustment

1. axios interceptor throws `ApiError` (extends Error) with `message`, `errorCode`, `status`, `originalResponse` fields.
2. ~5-8 setState patterns and 6 explicit `.success` branches converted in same wave.
3. 65+ `queryFn` sites — no change needed (React Query already handles thrown errors).
4. Catch blocks reading `err.response?.data?.errorCode` — migrate to `error instanceof ApiError ? error.errorCode : ...`.

Total real refactor scope: **~20 callsites** (much less than initial "73 + N" worry).

## Real callsite count to migrate

After this inventory, F10 wave 6 effort revised from "could be N hundred sites" → "~20 explicit sites + axios interceptor + ApiError class". Effort estimate ~2-3h for code changes + 2-3h for test additions.

## Verification commands (for re-run)

```bash
cd qleex-web
grep -rn "\.data!" src/ --include="*.ts" --include="*.tsx" | wc -l
grep -rn "\.success\b" src/ --include="*.ts" --include="*.tsx" | wc -l
grep -rn "\.errorCode\b" src/ --include="*.ts" --include="*.tsx" | wc -l
# Real envelope-branch sites:
grep -rEn 'if\s*\([^)]*\.success\s*===?\s*(false|true)' src/ --include="*.ts" --include="*.tsx"
grep -rEn 'if\s*\(\s*!.*\.success\b' src/ --include="*.ts" --include="*.tsx"
```
