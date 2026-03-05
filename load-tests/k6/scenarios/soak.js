// Soak test — run manually: k6 run load-tests/k6/scenarios/soak.js
// 20 VUs, 30 min sustained — detects memory leaks and HikariCP exhaustion
import http from 'k6/http';
import { BASE_URL, randSleep } from '../lib/config.js';
import { checkSuccess } from '../lib/checks.js';
import { setup, teardown } from '../lib/setup.js';

export { setup, teardown };

export const options = {
  stages: [
    { duration: '2m',  target: 20 },  // ramp up
    { duration: '26m', target: 20 },  // sustained load
    { duration: '2m',  target: 0 },   // ramp down
  ],
  thresholds: {
    http_req_failed:   ['rate<0.01'],
    http_req_duration: ['p(95)<600'],
  },
};

export default function (data) {
  checkSuccess(http.get(`${BASE_URL}/api/v1/public/masters`), 'soak list');
  if (data?.masterId) {
    checkSuccess(
      http.get(`${BASE_URL}/api/v1/public/masters/${data.masterId}`),
      'soak profile',
    );
  }
  randSleep(1, 3);
}
