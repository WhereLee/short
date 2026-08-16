import http from 'k6/http';
import { check, sleep } from 'k6';
import { SharedArray } from 'k6/data';

// 读压测：1000 VU 请求预置短码（codes.csv 由 DataSeeder 预置数据导出，见 README）
// 运行：k6 run k6/read-test.js
const codes = new SharedArray('codes', function () {
  try {
    return open('../k6/codes.csv').trim().split('\n').filter(l => l.length > 0);
  } catch (e) {
    // fallback：seed 数据的前几条短码（DataSeeder 生成）
    return ['seedCodePlaceholder1', 'seedCodePlaceholder2'];
  }
});

export const options = {
  scenarios: {
    read: {
      executor: 'constant-vus',
      vus: 1000,
      duration: '60s',
    },
  },
  thresholds: {
    http_req_duration: ['p(95)<50', 'p(99)<200'],   // 读链路 SLO
    http_req_failed: ['rate<0.001'],
  },
};

export default function () {
  const code = codes[Math.floor(Math.random() * codes.length)];
  const res = http.get(`http://localhost:8081/${code}`, { redirects: 0 });
  check(res, {
    'is 302 or 404': (r) => r.status === 302 || r.status === 404,
  });
  sleep(0.01);
}
