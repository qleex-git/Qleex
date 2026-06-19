# Chat real-time (WebSocket/STOMP) — enable procedure

Real-time chat (M4) ships **disabled by default**. The unified chat inbox works on polling
without it; enabling realtime is a pure latency upgrade. Enable it in prod **only after** the
nginx `/ws` upgrade block is in place and verified.

## What it is

- Backend: `app.chat.realtime.enabled` (`CHAT_REALTIME_ENABLED`, default `false`) loads
  `WebSocketConfig` — a STOMP endpoint at `/ws` with an in-memory simple broker. When the flag
  is off, the config and the `SimpMessagingTemplate` bean don't load and `ChatRealtimePublisher`
  is a no-op, so the app falls back to polling.
- Auth: `/ws` is `permitAll` at the HTTP layer; the **STOMP CONNECT frame** carries the JWT in an
  `Authorization` header, validated by `JwtStompChannelInterceptor` (the only gate). SUBSCRIBE is
  restricted to the caller's own `/user/` queues.
- Push trigger: `ChatNotificationHandler` (outbox consumer) emits `/user/queue/chat` +
  `/user/queue/unread` after persisting an inbox notification — reliable + deduped. Silent
  `MASTER_ONLY` system cards never reach it, so they never leak to the client over the socket.
- Frontend: `CHAT_REALTIME_ENABLED` → `NEXT_PUBLIC_CHAT_REALTIME_ENABLED` (build-time inlined).
  `useChatSocket` connects, invalidates the react-query caches on each frame, and keeps polling
  as the fallback while disconnected. Single mount in `Providers` (`ChatRealtimeMount`).

## nginx `/ws` block (the gating infra step)

Single prod VM → in-memory broker is fine (no sticky-session concern). Add a dedicated `/ws/`
location to the **API host** vhost (the one fronting the Spring backend on `:8080`). It MUST be
ordered so it is not swallowed by a broad `^~ /api/` block and is not routed to the Next.js BFF
(see the 2026-06 nginx-shadowing incident).

```nginx
location /ws/ {
    proxy_pass http://127.0.0.1:8080;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_set_header Host $host;
    proxy_read_timeout 3600s;   # keep long-lived sockets open
    proxy_send_timeout 3600s;
}
```

## Enable procedure

1. Deploy the backend image with the M4 code (flag still `false`).
2. Apply the nginx `/ws` block on the VM; `nginx -t && systemctl reload nginx`.
3. **Verify the upgrade before flipping anything** — from the VM (or with a valid token):
   ```bash
   npx wscat -c "wss://api.qleex.com/ws"   # expect a 101 Switching Protocols, not 200/404
   ```
   A 200/HTML response means the location is shadowed — fix ordering before continuing.
4. Set `CHAT_REALTIME_ENABLED=true` on the backend and recreate the container.
5. Rebuild the frontend with `NEXT_PUBLIC_CHAT_REALTIME_ENABLED=true` (build-time inlined → a
   rebuild is required, an env flip is not enough) and deploy.
6. Smoke: open two browsers (client + master), send a message — it should appear without the
   ~30s poll delay; the nav badge updates live.

## Rollback

Flag off (`CHAT_REALTIME_ENABLED=false` + a frontend rebuild without the public flag, or just the
backend flag — the client silently falls back to polling when the socket can't connect). No data
or schema change is involved.

## Known constraint

The in-memory simple broker holds all sessions on one node. A second app node would need an
external broker relay / Redis Pub/Sub — document + implement before horizontal scaling.
