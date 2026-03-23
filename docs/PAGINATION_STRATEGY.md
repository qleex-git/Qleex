# Pagination Strategy

> **Document type**: Design guidance (advisory)
> **Implements**: Refactoring v4, section V — backward-compatible pagination.
> **Target batch**: B2.7 (shared primitive + BookingController migration)

## Current state

- `GET /app/bookings` returns `ApiResponse<List<BookingDto>>` — unbounded
- Already paginated: reviews (`PagedReviewsDto`), payouts, notifications

## Target response shape

```json
{
  "success": true,
  "data": {
    "items": [...],
    "page": 0,
    "size": 50,
    "totalElements": 234,
    "totalPages": 5,
    "hasNext": true
  }
}
```

**`items`** (not `content`): clients parsing `data` as array will get a deserialization error — explicit breakage, not silent corruption.

## Shared primitive

Created in B2.7:

- `common/response/PagedResponse.kt`
- `common/response/PaginationDefaults.kt`: `DEFAULT_PAGE_SIZE = 50`, `MAX_PAGE_SIZE = 200`
- Extension: `fun <T> Page<T>.toPagedResponse(): PagedResponse<T>`

## Compatibility mode

| Config | Behavior |
|--------|----------|
| `app.booking.paginated-list.enabled: false` (default) | Legacy `List<T>` response |
| `app.booking.paginated-list.enabled: true` | `PagedResponse<T>` response |

Flag removal: B7.3 (only after prod validation confirms no client breakage).

## Query parameters

| Param | Default | Max | Notes |
|-------|---------|-----|-------|
| `page` | 0 | — | 0-based. Out-of-range → empty items, not 404 |
| `size` | 50 | 200 | Enforced server-side |
| `sort` | `startsAt,desc` | — | See sorting stability contract |

## Sorting stability contract

- **Primary sort**: `startsAt DESC`
- **Secondary sort**: `id DESC` — deterministic ordering when multiple bookings share the same `startsAt` timestamp
- Concurrent inserts with identical `startsAt` → stable order via `id`
- **Invariant**: results are deterministic across repeated queries unless data is mutated between requests

### Cursor vs offset

Offset-based for v1. Rationale:
- Booking volumes are bounded per user (typically <1000 lifetime)
- Offset is simpler to implement and debug
- Cursor-based reserved for future if performance requires it

## Total count cost

- `COUNT(*)` runs on indexed columns (`master_id`, `status`, `starts_at`)
- Acceptable for booking volumes (<100k per user)
- **Fallback** if perf becomes an issue: switch to `hasNext`-only mode (extra `LIMIT size+1` query, no separate count)

## Endpoint migration plan

| Endpoint | Current | Target | Batch |
|----------|---------|--------|-------|
| `GET /app/bookings` | Unbounded `List<BookingDto>` | `PagedResponse<BookingDto>` | B2.7 |
| Other list endpoints | Already paginated or small cardinality | No change needed | — |

## Observability

| Metric | Type | Purpose |
|--------|------|---------|
| `bookings.list.page_size` | Histogram | Track actual page sizes requested |
| `bookings.list.total_elements` | Histogram | Track result set sizes |
| `bookings.list.query_duration_ms` | Timer | Performance baseline |
