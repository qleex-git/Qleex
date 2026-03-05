// I22-3: Full booking lifecycle scenario
// 20 VUs, 2m — create → confirm → complete (each VU uses a unique time slot)
import http from 'k6/http';
import { fail, group } from 'k6';
import { bookingThresholds, BASE_URL, randSleep } from '../lib/config.js';
import { authHeaders } from '../lib/auth.js';
import { checkSuccess, checkField } from '../lib/checks.js';
import { setup, teardown } from '../lib/setup.js';

export { setup, teardown };

export const options = {
  scenarios: {
    auth_booking: {
      executor: 'constant-vus',
      vus: 20,
      duration: '2m',
      gracefulStop: '30s',
      tags: { scenario: 'auth_booking' },
    },
  },
  thresholds: bookingThresholds,
};

export default function (data) {
  const { masterId, serviceIds, clientToken, masterToken, slotDate, slotBaseEpoch } = data;
  const serviceId = serviceIds[0]; // 60-min service

  // Each VU gets a unique slot: base + (__VU - 1) * 60 min
  const startsAt = new Date(slotBaseEpoch + (__VU - 1) * 60 * 60 * 1000).toISOString();

  // 1. Check available slots
  group('check_slots', () => {
    const res = http.get(
      `${BASE_URL}/api/v1/public/masters/${masterId}/slots?date=${slotDate}&serviceId=${serviceId}`,
      { tags: { scenario: 'auth_booking', endpoint: 'slots' } },
    );
    if (!checkSuccess(res, 'check slots')) {
      fail(`No slots available for VU ${__VU}: HTTP ${res.status}`);
    }
  });

  // 2. Create booking (client)
  let bookingId;
  group('create_booking', () => {
    const res = http.post(
      `${BASE_URL}/api/v1/app/bookings`,
      JSON.stringify({ masterId, serviceId, startsAt }),
      { headers: authHeaders(clientToken), tags: { scenario: 'auth_booking', endpoint: 'create_booking' } },
    );
    if (!checkSuccess(res, 'create booking')) {
      fail(`Booking creation failed for VU ${__VU}: HTTP ${res.status} — ${res.body}`);
    }
    bookingId = res.json('data.id');
  });

  // 3. Confirm (master)
  group('confirm_booking', () => {
    const res = http.post(
      `${BASE_URL}/api/v1/app/bookings/${bookingId}/confirm`, null,
      { headers: authHeaders(masterToken), tags: { scenario: 'auth_booking', endpoint: 'confirm' } },
    );
    checkSuccess(res, 'confirm booking');
    checkField(res, 'confirm booking', 'status', 'CONFIRMED');
  });

  // 4. Complete (master)
  group('complete_booking', () => {
    const res = http.post(
      `${BASE_URL}/api/v1/app/bookings/${bookingId}/complete`, null,
      { headers: authHeaders(masterToken), tags: { scenario: 'auth_booking', endpoint: 'complete' } },
    );
    checkSuccess(res, 'complete booking');
    checkField(res, 'complete booking', 'status', 'COMPLETED');
  });

  randSleep(2, 4);
}
