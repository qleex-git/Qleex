import { sleep } from 'k6';

export const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
export const JSON_HEADERS = { 'Content-Type': 'application/json' };

export function randSleep(min = 1, max = 3) {
  sleep(Math.random() * (max - min) + min);
}

export const catalogThresholds = {
  'http_req_failed{scenario:catalog}':                                ['rate<0.01'],
  'http_req_duration{scenario:catalog,endpoint:masters_list}':        ['p(95)<300'],
  'http_req_duration{scenario:catalog,endpoint:master_profile}':      ['p(95)<400'],
  'http_req_duration{scenario:catalog,endpoint:slots}':               ['p(95)<500'],
};

export const bookingThresholds = {
  'http_req_failed{scenario:auth_booking}':   ['rate<0.02'],
  'http_req_duration{scenario:auth_booking}': ['p(95)<1000'],
  'checks{scenario:auth_booking}':            ['rate>0.98'],
};

export const concurrentThresholds = {
  'checks{scenario:concurrent}': ['rate>0.95'],
};

export const smokeThresholds = {
  http_req_failed:   ['rate<0.01'],
  http_req_duration: ['p(95)<800'],
};
