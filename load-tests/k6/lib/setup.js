import http from 'k6/http';
import { fail } from 'k6';
import { BASE_URL, JSON_HEADERS } from './config.js';
import { getAccessToken } from './auth.js';

export function setup() {
  // 1. Reset
  const resetRes = http.post(`${BASE_URL}/api/test/reset`, null,
    { tags: { endpoint: 'test_reset' } });
  if (resetRes.status !== 200) fail(`DB reset failed: HTTP ${resetRes.status}`);

  // 2. Seed — returns stable IDs
  const seedRes = http.post(`${BASE_URL}/api/test/seed`, null,
    { tags: { endpoint: 'test_seed' } });
  if (seedRes.status !== 200) fail(`DB seed failed: HTTP ${seedRes.status}`);
  const seed = seedRes.json('data');
  // seed: { masterId, masterUserId, serviceIds: [UUID, UUID], clientPhone, masterPhone }

  // 3. Tokens
  const masterToken = getAccessToken(seed.masterPhone);
  const clientToken = getAccessToken(seed.clientPhone);

  // Slot date: tomorrow (guaranteed to be in the master's schedule)
  const tomorrow = new Date();
  tomorrow.setDate(tomorrow.getDate() + 1);
  const slotDate = tomorrow.toISOString().slice(0, 10); // YYYY-MM-DD
  // Base slot time: 09:00 Moscow (06:00 UTC), step 60 min
  const slotBaseEpoch = new Date(`${slotDate}T06:00:00Z`).getTime();

  return {
    masterId:      seed.masterId,
    serviceIds:    seed.serviceIds,   // [uuid_60min, uuid_120min]
    clientToken,
    masterToken,
    slotDate,
    slotBaseEpoch,                    // auth-booking: VU shifts by __VU*60min
  };
}

export function teardown(_data) {
  // Leave data in place for easier post-run debugging
}
