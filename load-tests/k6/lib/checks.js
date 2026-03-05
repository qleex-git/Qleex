import { check } from 'k6';

export function checkSuccess(res, name) {
  return check(res, {
    [`${name}: status 2xx`]:   r => r.status >= 200 && r.status < 300,
    [`${name}: body.success`]: r => r.json('success') === true,
  });
}

export function checkStatus(res, name, expectedStatus) {
  return check(res, {
    [`${name}: status ${expectedStatus}`]: r => r.status === expectedStatus,
  });
}

export function checkField(res, name, field, expected) {
  return check(res, {
    [`${name}: ${field} === ${expected}`]: r => r.json(`data.${field}`) === expected,
  });
}
