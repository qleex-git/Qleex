// I22-2: Read-heavy catalog scenario
// 50 VUs, 2m — weighted branching: 100% list / 30% profile / 15% slots
import http from 'k6/http';
import { group } from 'k6';
import { catalogThresholds, BASE_URL, randSleep } from '../lib/config.js';
import { checkSuccess } from '../lib/checks.js';
import { setup, teardown } from '../lib/setup.js';

export { setup, teardown };

export const options = {
  scenarios: {
    catalog: {
      executor: 'constant-vus',
      vus: 50,
      duration: '2m',
      gracefulStop: '30s',
      tags: { scenario: 'catalog' },
    },
  },
  thresholds: catalogThresholds,
};

export default function (data) {
  // Always: list masters
  const listRes = http.get(`${BASE_URL}/api/v1/public/masters`,
    { tags: { scenario: 'catalog', endpoint: 'masters_list' } });
  checkSuccess(listRes, 'masters list');

  const masters = listRes.json('data');
  if (!masters || !masters.length) { randSleep(1, 2); return; }

  const master = masters[Math.floor(Math.random() * masters.length)];

  // 30%: profile
  if (Math.random() < 0.30) {
    group('master_profile', () => {
      const res = http.get(`${BASE_URL}/api/v1/public/masters/${master.id}`,
        { tags: { scenario: 'catalog', endpoint: 'master_profile' } });
      checkSuccess(res, 'master profile');

      // 50% of profile branch (~15% overall): slots
      if (Math.random() < 0.50 && master.services?.length) {
        const svcId = master.services[0].id;
        const date = new Date();
        date.setDate(date.getDate() + 1);
        const slotDate = date.toISOString().slice(0, 10);
        const slotsRes = http.get(
          `${BASE_URL}/api/v1/public/masters/${master.id}/slots?date=${slotDate}&serviceId=${svcId}`,
          { tags: { scenario: 'catalog', endpoint: 'slots' } },
        );
        checkSuccess(slotsRes, 'slots');
      }
    });
  }

  randSleep(1, 3);
}
