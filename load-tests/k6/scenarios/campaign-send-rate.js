// PR-§11.5 — campaign send-rate validation k6 scenario.
//
// Plan acceptance criterion: "Send rate matches configured rate ±10%
// under k6 load". The worker is paced by a Guava `RateLimiter` reading
// `app.email.campaigns.send-rate-per-second`; this scenario observes
// the actual emitted rate by polling the Prometheus endpoint while a
// campaign drains, then asserts plateau matches configured rate.
//
// SETUP (call-out before running):
//   1. Pre-seed an audience of >= 10 * EMAIL_CAMPAIGNS_SEND_RATE_PER_SECOND
//      users so the worker can sustain the rate for at least 10s — the
//      observation window.
//   2. Configure MockEmailProvider OR a Postbox sandbox where Postbox
//      itself isn't the bottleneck — this scenario validates THE WORKER
//      pacing, not provider throughput.
//   3. Provide an admin auth token + a DRAFT campaign id that targets
//      that audience.
//   4. /actuator/prometheus must be reachable from the k6 host. In prod
//      it's IP-allowlisted to the Prometheus scraper — run k6 from the
//      same network (or set PROMETHEUS_URL to a host that can reach it).
//
// RUN:
//   BASE_URL=http://localhost:8080 \
//   PROMETHEUS_URL=http://localhost:8080 \
//   ADMIN_TOKEN=<jwt> \
//   CAMPAIGN_ID=<uuid> \
//   EXPECTED_RATE=10 \
//   k6 run load-tests/k6/scenarios/campaign-send-rate.js
//
// What it does:
//   - In setup(): schedules the campaign + returns metadata to VUs.
//   - Default function (1 VU, ~30 iterations over 60s): each iteration
//     scrapes /actuator/prometheus, computes per-poll delta-rate against
//     a module-level cache from the previous scrape (state persists
//     within a single VU's execution), and asserts the value is within
//     ±tolerance of EXPECTED_RATE.
//   - In teardown(): cancels the campaign so leftover PENDING rows
//     don't pollute the env.
//
// Thresholds:
//   - At least 80 % of post-warmup samples must fall within ±10 % of
//     expected rate.
//   - 0 % error rate on the metrics scrape itself.
//
// What this scenario does NOT validate:
//   - Provider acceptance latency (use Postbox dashboard).
//   - Bounce / complaint handling (covered by EmailCampaignAutoPauseServiceTest).
//   - Multi-instance lock correctness (covered by lifecycle integration test).

import http from 'k6/http';
import { check, sleep } from 'k6';
import { Trend, Rate } from 'k6/metrics';
import { BASE_URL } from '../lib/config.js';

const ADMIN_TOKEN = __ENV.ADMIN_TOKEN || '';
const CAMPAIGN_ID = __ENV.CAMPAIGN_ID || '';
const PROMETHEUS_URL = __ENV.PROMETHEUS_URL || BASE_URL;
const EXPECTED_RATE = parseFloat(__ENV.EXPECTED_RATE || '10');
const TOLERANCE = parseFloat(__ENV.RATE_TOLERANCE || '0.10');
const POLL_INTERVAL_SEC = 2;
const WARMUP_POLLS = 4;

const observedRate = new Trend('campaign_observed_send_rate');
const inToleranceRate = new Rate('campaign_rate_in_tolerance');

// Module-level state — persists across iterations of the same VU.
// Each VU sees a fresh copy of setup() data per iteration, so accumulators
// have to live at module scope.
let prevCounterValue = null;
let prevCounterTimestamp = null;
let pollIndex = 0;

export const options = {
  scenarios: {
    sendRate: {
      executor: 'constant-vus',
      vus: 1,
      duration: '60s',
      gracefulStop: '5s',
      tags: { scenario: 'campaign_send_rate' },
    },
  },
  thresholds: {
    'http_req_failed{scenario:campaign_send_rate}':   ['rate<0.01'],
    'campaign_rate_in_tolerance':                     ['rate>=0.80'],
    'campaign_observed_send_rate':                    [
      `p(95)<=${EXPECTED_RATE * (1 + 2 * TOLERANCE)}`,
      `p(95)>=${EXPECTED_RATE * (1 - 2 * TOLERANCE)}`,
    ],
  },
};

export function setup() {
  if (!ADMIN_TOKEN || !CAMPAIGN_ID) {
    throw new Error(
      'campaign-send-rate requires ADMIN_TOKEN + CAMPAIGN_ID env vars. ' +
      'See scenario header for setup steps.',
    );
  }
  const scheduleAt = new Date(Date.now() + 5000).toISOString();
  const scheduleRes = http.post(
    `${BASE_URL}/api/v1/admin/email-campaigns/${CAMPAIGN_ID}/schedule`,
    JSON.stringify({ scheduledAt: scheduleAt, reason: 'k6 send-rate validation' }),
    {
      headers: {
        Authorization: `Bearer ${ADMIN_TOKEN}`,
        'Content-Type': 'application/json',
      },
    },
  );
  if (scheduleRes.status !== 200) {
    throw new Error(`Failed to schedule campaign: ${scheduleRes.status} ${scheduleRes.body}`);
  }
  return { token: ADMIN_TOKEN, campaignId: CAMPAIGN_ID };
}

export default function () {
  const res = http.get(`${PROMETHEUS_URL}/actuator/prometheus`, {
    tags: { scenario: 'campaign_send_rate', endpoint: 'prometheus' },
  });
  check(res, { 'prometheus scrape returns 200': (r) => r.status === 200 });
  if (res.status !== 200) {
    sleep(POLL_INTERVAL_SEC);
    return;
  }

  const value = extractSentCounter(res.body);
  const now = Date.now();
  pollIndex += 1;

  if (prevCounterValue !== null && pollIndex > WARMUP_POLLS) {
    const elapsedSec = (now - prevCounterTimestamp) / 1000;
    const delta = value - prevCounterValue;
    const rate = elapsedSec > 0 ? delta / elapsedSec : 0;
    observedRate.add(rate);

    const lo = EXPECTED_RATE * (1 - TOLERANCE);
    const hi = EXPECTED_RATE * (1 + TOLERANCE);
    const inBand = rate >= lo && rate <= hi;
    inToleranceRate.add(inBand);
    check(rate, {
      [`rate within ±${(TOLERANCE * 100).toFixed(0)}% of ${EXPECTED_RATE}/s`]: () => inBand,
    });
  }

  prevCounterValue = value;
  prevCounterTimestamp = now;
  sleep(POLL_INTERVAL_SEC);
}

export function teardown(data) {
  http.post(
    `${BASE_URL}/api/v1/admin/email-campaigns/${data.campaignId}/cancel`,
    JSON.stringify({ reason: 'k6 send-rate scenario teardown' }),
    {
      headers: {
        Authorization: `Bearer ${data.token}`,
        'Content-Type': 'application/json',
      },
    },
  );
}

/**
 * Parse the Prometheus text-format response for the
 * `notification_email_campaign_send_total{result="sent"}` counter value.
 * Returns 0 if the series hasn't been observed yet.
 */
function extractSentCounter(body) {
  const lines = body.split('\n');
  let total = 0;
  for (const line of lines) {
    if (!line.startsWith('notification_email_campaign_send_total')) continue;
    if (!line.includes('result="sent"')) continue;
    const parts = line.trim().split(/\s+/);
    const value = parseFloat(parts[parts.length - 1]);
    if (!Number.isNaN(value)) {
      total += value;
    }
  }
  return total;
}
