// Smoke test — CI-friendly: 5 VUs, 30s, "nothing crashed"
import http from 'k6/http';
import { sleep } from 'k6';
import { smokeThresholds, BASE_URL } from '../lib/config.js';
import { checkSuccess } from '../lib/checks.js';
import { setup, teardown } from '../lib/setup.js';

export { setup, teardown };

export const options = {
  vus: 5,
  duration: '30s',
  thresholds: smokeThresholds,
};

export default function (data) {
  checkSuccess(http.get(`${BASE_URL}/api/v1/public/masters`), 'smoke masters');
  if (data?.masterId) {
    checkSuccess(
      http.get(`${BASE_URL}/api/v1/public/masters/${data.masterId}`),
      'smoke profile',
    );
  }
  sleep(1);
}
