import http from 'k6/http';
import { check, sleep } from 'k6';

// 写压测：300 VU 并发生成短链（随机 URL，命中限流/查重/落库全链路）
// 运行：k6 run k6/write-test.js
export const options = {
  scenarios: {
    write: {
      executor: 'constant-vus',
      vus: 300,
      duration: '30s',
    },
  },
  thresholds: {
    http_req_duration: ['p(95)<100', 'p(99)<300'],   // 写链路 SLO（含 MySQL 落库）
    http_req_failed: ['rate<0.05'],                   // 限流 429 允许部分出现
  },
};

export default function () {
  const url = `https://example.com/load/${__VU}-${__ITER}-${Date.now()}`;
  const payload = JSON.stringify({ originUrl: url });
  const res = http.post('http://localhost:8081/api/v1/shorten', payload, {
    headers: { 'Content-Type': 'application/json' },
  });
  check(res, {
    'created or limited': (r) => r.status === 200 || r.status === 429,
  });
  sleep(0.01);
}
