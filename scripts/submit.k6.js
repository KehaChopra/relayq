import http from 'k6/http';
import { check } from 'k6';

export const options = {
  scenarios: {
    submit: {
      executor: 'constant-arrival-rate',
      rate: Number(__ENV.RATE), timeUnit: '1s', duration: __ENV.DURATION,
      preAllocatedVUs: 100, maxVUs: 300,
    },
  },
  summaryTrendStats: ['med', 'p(95)', 'p(99)'],
};

export default function () {
  const id = `${__VU}-${__ITER}`;
  const response = http.post(`${__ENV.API}/jobs`,
    JSON.stringify({ targetUrl: __ENV.TARGET, payload: { id } }),
    { headers: { 'Content-Type': 'application/json', 'X-Api-Key': __ENV.API_KEY, 'Idempotency-Key': id } });
  check(response, { created: (r) => r.status === 201 });
}
