# Client stub merge — operator runbook (T1.1)

How a master merges a duplicate off-platform **STUB** client into one of their existing clients (the
**survivor**), and what the operation guarantees. Reflects `ClientMergeService.merge` as shipped — if
the code changes, update this doc.

## When it happens

Two paths surface a merge:

1. **Promotion collision.** A master adds a phone to a STUB (`PUT /api/v1/app/masters/me/clients/{id}/contact`).
   If that phone already belongs to **another of the master's clients**, the endpoint returns **409
   `CLIENT_PHONE_TAKEN`** with `details.existingClientId`. The FE then offers an explicit merge. (If the
   phone belongs to a *stranger* — not this master's client — the id is **withheld**; merge is impossible.)
2. **Manual dedupe.** The master picks two of their own client cards and merges them.

Merge is **destructive and never automatic** — always behind an explicit confirm.

## Endpoint

```
POST /api/v1/app/masters/me/clients/{stubId}/merge-into/{survivorId}
```
- Auth: `MASTER`. One `@Transactional`.
- `stubId` MUST be **this master's own STUB** (`contact_kind='STUB'` AND `created_by_master_id = me`),
  else **404** (we never leak that a foreign id exists).
- `survivorId` MUST be a **live** client of this master (a booking with them OR another stub they
  created) and **not** itself a tombstone — else 404 / 409.
- Idempotent: re-merging the same stub into the same survivor is a no-op (returns the survivor); merging
  an already-merged stub into a *different* survivor is rejected (409).
- Concurrency: both stub and survivor are taken with `findByIdForUpdate` (PESSIMISTIC_WRITE) so two
  concurrent merges serialise (no lost note-merge, no double-repoint).

## What it does

1. Resolves the **UNIQUE collisions** first (the stub's row loses):
   - `client_tag_assignments (master_id, client_id, tag_id)` → delete the stub's duplicate tags.
   - `waitlist_entries` → delete the stub's colliding ACTIVE/OFFERED rows (the V44 partial unique).
   - `recurring_bookings (…, status='ACTIVE')` → delete the stub's duplicate active series.
   - `client_notes (master_id, client_id)` → **text-merge** the stub's note into the survivor's
     (capped at the 2000-char CHECK), then drop the stub's note.
   - `booking_chat_threads` relationship thread (`booking_id IS NULL`, V37 unique) → drop the stub's.
2. **Repoints every `client_id` row** stub→survivor across the authoritative `CLIENT_ID_TABLES`:
   `booking_intents, bookings, booking_chat_threads, client_notes, client_packages,
   client_tag_assignments, imported_visit, recurring_bookings, retention_reminders, reviews,
   visit_photos, waitlist_entries`. **`imported_visit` is included** → the stub's imported visit
   history (manual past-visits + file-import history) moves to the survivor. The list is verified
   exhaustive against `information_schema` by `ClientMergeIntegrationTest` (a guard test fails if a new
   `client_id → users` FK is added without being added here).
3. **Tombstones the stub**: `users.merged_into_user_id = survivorId`. Tombstoned users are excluded
   from analytics counters, the CRM list (read-model filters `merged_into_user_id IS NULL`), and cannot
   authenticate (token-gate). The stub row is **kept** (not deleted) — it's the audit anchor.
4. Audits `CLIENT_MERGED` (actor = master, `entityId` = stubId, metadata `{survivorId, masterId,
   rowsRepointed}`).

## Rollback

There is **no automatic un-merge** — the operation is destructive (repointed FKs + a text-merged note).
Before confirming, the master sees both cards. If a merge is performed in error, recovery is manual
(re-create the lost client + re-point via SQL using the audit `rowsRepointed`/`survivorId`). This is why
merge is always behind an explicit confirm and never triggered automatically.

## 152-ФЗ

The master is the controller; the audit row is the legal basis. No data leaves RU. Merging only moves
the master's own clients' rows between two ids; it does not expose any third party's data.

## Flags

Gated by `app.clients.stub-contacts.enabled` (the whole off-platform stub surface). Default OFF.
