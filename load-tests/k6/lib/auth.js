import http from 'k6/http';
import { fail } from 'k6';
import { BASE_URL, JSON_HEADERS } from './config.js';

export function getAccessToken(phone) {
  const res = http.post(
    `${BASE_URL}/api/test/tokens`,
    JSON.stringify({ phone }),
    { headers: JSON_HEADERS, tags: { endpoint: 'test_tokens' } },
  );
  if (res.status !== 200) {
    fail(`getAccessToken(${phone}) failed: HTTP ${res.status} — ${res.body}`);
  }
  return res.json('data.accessToken');
}

export function authHeaders(token) {
  return { ...JSON_HEADERS, Authorization: `Bearer ${token}` };
}
