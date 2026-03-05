// I22-4: Concurrent booking on the same slot
// 20 VUs, 20 iterations — verifies GIST EXCLUDE constraint: exactly 1 success, 19 conflicts
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import { concurrentThresholds, BASE_URL } from '../lib/config.js';
import { authHeaders } from '../lib/auth.js';
import { setup, teardown } from '../lib/setup.js';

export { setup, teardown };

const slotSuccess  = new Counter('slot_success');
const slotConflict = new Counter('slot_conflict');

// 409 is expected — do not count as failure
http.setResponseCallback(http.expectedStatuses({ min: 200, max: 299 }, 409));

export const options = {
  scenarios: {
    concurrent: {
      executor: 'shared-iterations',
      vus: 20,
      iterations: 20,
      maxDuration: '30s',
      tags: { scenario: 'concurrent' },
    },
  },
  thresholds: {
    ...concurrentThresholds,
    slot_conflict: ['count>=19'],
    slot_success:  ['count>=1'],
  },
};

export default function (data) {
  const { masterId, serviceIds, clientToken, slotBaseEpoch } = data;
  // All VUs race for the same slot
  const startsAt = new Date(slotBaseEpoch).toISOString();

  const res = http.post(
    `${BASE_URL}/api/v1/app/bookings`,
    JSON.stringify({ masterId, serviceId: serviceIds[0], startsAt }),
    { headers: authHeaders(clientToken), tags: { scenario: 'concurrent', endpoint: 'create_booking' } },
  );

  if (check(res, { 'booking created (201)': r => r.status === 201 || r.status === 200 })) {
    slotSuccess.add(1);
  } else if (check(res, { 'conflict expected (409)': r => r.status === 409 })) {
    slotConflict.add(1);
  } else {
    console.error(`Unexpected status ${res.status}: ${res.body}`);
  }
}
