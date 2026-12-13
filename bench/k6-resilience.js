// Lab S25 paso 1: 2 minutos de carga contra el gateway (catálogo, pedido y checkout) mientras se
// inyectan 30 s de latencia en la pasarela. Mide el tiempo hasta el fallo del checkout; cualquier
// 429 hace fallar la ejecución (umbral sobre la métrica rate_limited).
//
// bash bench/run-resilience.sh prepara los fixtures y lanza este script dentro de la red de compose.
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://gateway:8080';
const PRODUCT_ID = __ENV.PRODUCT_ID;
const ORDER_ID = __ENV.ORDER_ID;
const ORDER_TOKEN = __ENV.ORDER_TOKEN;
const CHECKOUT_TOKENS = (__ENV.CHECKOUT_TOKENS || '').split(',').filter(Boolean);
// Lab S26 paso 8: el incidente dura 5 minutos (DURATION=5m); por defecto, los 2 minutos del S25.
const DURATION = __ENV.DURATION || '2m';
const TERMINAL = ['PAID', 'REJECTED', 'CANCELLED', 'REFUNDED'];

const rateLimited = new Rate('rate_limited');
const checkoutFailure = new Trend('checkout_failure_seconds');
const checkoutOutcome = new Counter('checkout_outcome');

export const options = {
  scenarios: {
    catalog: {
      executor: 'constant-vus',
      vus: Number(__ENV.CATALOG_VUS || 10),
      duration: DURATION,
      exec: 'catalog',
    },
    orders: {
      executor: 'constant-vus',
      vus: Number(__ENV.ORDER_VUS || 2),
      duration: DURATION,
      exec: 'orders',
    },
    checkout: {
      executor: 'constant-vus',
      vus: Math.max(1, CHECKOUT_TOKENS.length),
      duration: DURATION,
      exec: 'checkout',
    },
  },
  thresholds: {
    // Un solo 429 invalida la medición: el ritmo del runner debe quedar por debajo del límite.
    rate_limited: ['rate==0'],
  },
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  if (!PRODUCT_ID || !ORDER_ID || !ORDER_TOKEN || CHECKOUT_TOKENS.length === 0) {
    throw new Error('Faltan PRODUCT_ID, ORDER_ID, ORDER_TOKEN o CHECKOUT_TOKENS');
  }
}

function auth(token) {
  return { Authorization: `Bearer ${token}` };
}

export function catalog() {
  const res = http.get(`${BASE_URL}/api/products?page=0&size=20`, {
    tags: { name: 'catalog' },
  });
  rateLimited.add(res.status === 429);
  check(res, { 'catalog 200': (r) => r.status === 200 });
  sleep(1);
}

export function orders() {
  const res = http.get(`${BASE_URL}/api/orders/${ORDER_ID}`, {
    headers: auth(ORDER_TOKEN),
    tags: { name: 'order' },
  });
  rateLimited.add(res.status === 429);
  check(res, { 'order 200': (r) => r.status === 200 });
  sleep(3);
}

export function checkout() {
  const token = CHECKOUT_TOKENS[(__VU - 1) % CHECKOUT_TOKENS.length];
  const started = Date.now();
  const created = http.post(
    `${BASE_URL}/api/orders`,
    JSON.stringify({ lines: [{ productId: PRODUCT_ID, quantity: 1 }] }),
    {
      headers: { ...auth(token), 'Content-Type': 'application/json' },
      tags: { name: 'checkout' },
    },
  );
  if (created.status === 429) {
    rateLimited.add(true);
    sleep(6);
    return;
  }
  rateLimited.add(false);
  if (created.status !== 202) {
    recordFailure(started, `http-${created.status}`);
    sleep(6);
    return;
  }

  const id = JSON.parse(created.body).id;
  let status = 'PENDING';
  const deadline = Date.now() + 45_000;
  while (Date.now() < deadline && !TERMINAL.includes(status)) {
    // Cada 2 s: el sondeo comparte el cupo de 60/min por sujeto con el POST (sin 429 en la medición).
    sleep(2);
    const detail = http.get(`${BASE_URL}/api/orders/${id}`, {
      headers: auth(token),
      tags: { name: 'checkout-poll' },
    });
    if (detail.status === 429) {
      rateLimited.add(true);
      break;
    }
    rateLimited.add(false);
    if (detail.status === 200) {
      status = JSON.parse(detail.body).status;
    }
  }

  if (status === 'REJECTED' || status === 'CANCELLED') {
    recordFailure(started, status);
  } else {
    checkoutOutcome.add(1, { outcome: status });
  }
  sleep(5);
}

function recordFailure(started, outcome) {
  checkoutFailure.add((Date.now() - started) / 1000);
  checkoutOutcome.add(1, { outcome });
}
