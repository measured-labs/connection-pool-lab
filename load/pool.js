// 빠른 조회를 일정한 도착률(open model)로 보내고, 정한 때에 느린 조회 N건을 동시에 보낸다. 요청마다 정답 한 줄을 남긴다.
// 실행은 scripts/run.sh가 한다. 정답 줄의 꼴: docs/measurement.md 2절.
//
// 받는 값(모두 꼭 준다 — 기본값에 기대지 않는다):
//   BASE_URL          예: http://localhost:8091
//   RUN_ID            requestId 앞에 붙인다(실행마다 다르게)
//   RATE              빠른 조회의 초당 수
//   DURATION_SECONDS  빠른 조회를 보내는 시간(초)
//   MAX_VUS           빠른 조회의 VU 수(모두 미리 만든다 — 도착률 × 가장 긴 응답 시간보다 크게. 모자라면 dropped_iterations로 실행 실패)
//   SLOW_COUNT        느린 조회의 수(0이면 보내지 않는다 — 대조군)
//   SLOW_AT_SECONDS   느린 조회를 보내는 때(부하 시작부터 초)
//   FAST_TIMEOUT      빠른 조회의 요청 타임아웃(예: 20s). k6 기본 60s를 쓰지 않는다
//   SLOW_TIMEOUT      느린 조회의 요청 타임아웃(예: 60s)
//   ROWS              주문 표의 행 수(빠른 조회의 id를 1..ROWS에서 고른다)
//   SLOW_EMAIL        느린 조회의 조건 값
import http from 'k6/http';
import exec from 'k6/execution';

function required(name) {
  const v = __ENV[name];
  if (v === undefined || v === '') throw new Error(`${name} 가 없다`);
  return v;
}
function requiredInt(name, min) {
  const v = Number(required(name));
  if (!Number.isInteger(v) || v < min) throw new Error(`${name} 는 ${min} 이상의 정수여야 한다: ${__ENV[name]}`);
  return v;
}
function seconds(name) {
  const v = required(name);
  const m = /^([0-9]+)s$/.exec(v);
  if (!m) throw new Error(`${name} 는 <정수>s 꼴이어야 한다: ${v}`);
  return Number(m[1]);
}

const BASE_URL = required('BASE_URL');
const RUN_ID = required('RUN_ID');
const RATE = requiredInt('RATE', 1);
const DURATION_SECONDS = requiredInt('DURATION_SECONDS', 1);
const MAX_VUS = requiredInt('MAX_VUS', 1);
const SLOW_COUNT = requiredInt('SLOW_COUNT', 0);
const SLOW_AT_SECONDS = requiredInt('SLOW_AT_SECONDS', 0);
const FAST_TIMEOUT = required('FAST_TIMEOUT');
const SLOW_TIMEOUT = required('SLOW_TIMEOUT');
const ROWS = requiredInt('ROWS', 1);
const SLOW_EMAIL = required('SLOW_EMAIL');

// 끝나는 때(duration·startTime 뒤)에 아직 도는 요청이 타임아웃까지 정답 줄을 남길 수 있게 gracefulStop을 타임아웃보다 길게 둔다.
const scenarios = {
  fast: {
    executor: 'constant-arrival-rate',
    rate: RATE,
    timeUnit: '1s',
    duration: `${DURATION_SECONDS}s`,
    preAllocatedVUs: MAX_VUS,
    maxVUs: MAX_VUS,
    gracefulStop: `${seconds('FAST_TIMEOUT') + 5}s`,
    exec: 'fast',
  },
};
if (SLOW_COUNT > 0) {
  // VU마다 한 번 — 모든 VU가 startTime에 함께 시작한다(함께 나갔는지는 분석기의 slow.sentSpreadMs가 정답의 sentAtMs로 본다).
  scenarios.slow = {
    executor: 'per-vu-iterations',
    vus: SLOW_COUNT,
    iterations: 1,
    startTime: `${SLOW_AT_SECONDS}s`,
    maxDuration: `${seconds('SLOW_TIMEOUT') + 10}s`,
    gracefulStop: '5s',
    exec: 'slow',
  };
}

export const options = {
  scenarios,
  discardResponseBodies: true, // 응답 본문은 정답에 쓰지 않는다
  summaryTrendStats: ['min', 'med', 'p(95)', 'p(99)', 'max'],
};

// 정답 한 줄. elapsedMs = k6가 잰 요청 시간(blocked + connecting + tls_handshaking + sending + waiting + receiving, ms).
// 응답을 받지 못했으면(status 0 — 타임아웃 등) 그 값이 비어 있을 수 있어 보낸 때부터의 벽시계 차를 쓴다.
function answer(endpoint, requestId, sentAtMs, res) {
  const t = res.timings;
  let elapsedMs = t.blocked + t.connecting + t.tls_handshaking + t.sending + t.waiting + t.receiving;
  if (res.status === 0 || !(elapsedMs > 0)) elapsedMs = Date.now() - sentAtMs;
  console.log(JSON.stringify({
    type: 'answer', requestId, endpoint, sentAtMs, status: res.status, elapsedMs, errorCode: res.error_code || 0,
  }));
}

export function fast() {
  const n = exec.scenario.iterationInTest;
  const requestId = `${RUN_ID}-fast-${n}`;
  const id = ((n * 7919) % ROWS) + 1; // 1..ROWS에 고루 — 실행과 반복마다 같은 n은 같은 id
  const sentAtMs = Date.now();
  const res = http.get(`${BASE_URL}/orders/${id}`, { headers: { 'X-Request-Id': requestId }, timeout: FAST_TIMEOUT, tags: { endpoint: 'fast' } });
  answer('fast', requestId, sentAtMs, res);
}

export function slow() {
  const requestId = `${RUN_ID}-slow-${exec.scenario.iterationInTest}`;
  const sentAtMs = Date.now();
  const res = http.get(`${BASE_URL}/orders/count-by-email?email=${encodeURIComponent(SLOW_EMAIL)}`,
    { headers: { 'X-Request-Id': requestId }, timeout: SLOW_TIMEOUT, tags: { endpoint: 'slow' } });
  answer('slow', requestId, sentAtMs, res);
}
