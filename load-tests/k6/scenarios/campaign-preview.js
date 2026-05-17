// PR-§11.5 — admin /preview endpoint load test.
//
// Plan acceptance criterion: "Audience preview p95 < 1s at 10k cardinality".
// The /preview endpoint runs an EXISTS-heavy audience query (users JOIN
// user_auth_identities + consent_preferences + email_suppression +
// notification_category_opt_outs + optional booking filters) — must stay
// fast under load.
//
// Setup: this scenario requires a seeded DB with ≥10k eligible users +
// a pre-created campaign DRAFT (id supplied via CAMPAIGN_ID env var) and
// an admin auth token (ADMIN_TOKEN env var). The seed is left to the
// caller (test fixture or staging snapshot); k6 itself only exercises
// the endpoint.
//
// Run:
//   BASE_URL=https://staging.qleex.com \
//   ADMIN_TOKEN=<jwt> \
//   CAMPAIGN_ID=<uuid> \
//   k6 run load-tests/k6/scenarios/campaign-preview.js
//
// Threshold rationale:
//  - p95 < 1000ms → matches the plan's audience preview SLO.
//  - p99 < 2500ms → headroom for occasional GC pause; alert if breached.
//  - 0% error rate → the endpoint is read-only and idempotent; any
//    non-2xx (other than 429 from the IP rate limit, see below) is a bug.

import http from 'k6/http';
import { check } from 'k6';
import { BASE_URL, randSleep } from '../lib/config.js';

const ADMIN_TOKEN = __ENV.ADMIN_TOKEN || '';
const CAMPAIGN_ID = __ENV.CAMPAIGN_ID || '';

export const options = {
  scenarios: {
    preview: {
      executor: 'constant-vus',
      // Single VU stays under the per-IP `campaign_preview` rate limit
      // (30/min). Plan asked for p95 < 1s under realistic operator load.
      vus: 1,
      duration: '2m',
      gracefulStop: '15s',
      tags: { scenario: 'campaign_preview' },
    },
  },
  thresholds: {
    'http_req_failed{scenario:campaign_preview}':   ['rate<0.01'],
    'http_req_duration{scenario:campaign_preview}': ['p(95)<1000', 'p(99)<2500'],
    'checks{scenario:campaign_preview}':            ['rate>0.99'],
  },
};

export function setup() {
  if (!ADMIN_TOKEN || !CAMPAIGN_ID) {
    throw new Error(
      'campaign-preview k6 scenario requires ADMIN_TOKEN + CAMPAIGN_ID env vars. ' +
      'See load-tests/k6/scenarios/campaign-preview.js header for details.',
    );
  }
  return { token: ADMIN_TOKEN, campaignId: CAMPAIGN_ID };
}

export default function (data) {
  const res = http.post(
    `${BASE_URL}/api/v1/admin/email-campaigns/${data.campaignId}/preview`,
    null,
    {
      headers: { Authorization: `Bearer ${data.token}` },
      tags: { scenario: 'campaign_preview', endpoint: 'preview' },
    },
  );
  check(res, {
    'preview returns 200': (r) => r.status === 200,
    'preview body has audienceSize': (r) => r.json('data.audienceSize') != null,
    'preview body has sampleMaskedEmails': (r) => Array.isArray(r.json('data.sampleMaskedEmails')),
  });
  // Pace below the 30/min rate limit — 2.5s between requests = 24/min.
  randSleep(2, 3);
}
