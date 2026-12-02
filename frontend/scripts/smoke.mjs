#!/usr/bin/env node
/**
 * End-to-end smoke test for the finance app.
 * Exercises the exact API flow the React frontend uses.
 *
 * Usage:
 *   npm run smoke
 *   SMOKE_API_URL=http://localhost:8099/api/v1 npm run smoke
 */

const API = process.env.SMOKE_API_URL || 'http://localhost:8090/api/v1';
const EMAIL = process.env.SMOKE_EMAIL || 'admin@finance.com';
const PASSWORD = process.env.SMOKE_PASSWORD || 'SuperSecret123!';

let passed = 0;
let failed = 0;
let authToken = process.env.SMOKE_TOKEN || '';

function check(name, condition, detail = '') {
  if (condition) {
    passed += 1;
    console.log(`  PASS  ${name}`);
  } else {
    failed += 1;
    console.error(`  FAIL  ${name}${detail ? ` — ${detail}` : ''}`);
  }
}

async function call(path, { method = 'GET', body, expect, auth = true } = {}) {
  const headers = { 'Content-Type': 'application/json' };
  if (auth && authToken) {
    headers.Authorization = `Bearer ${authToken}`;
  }

  let res;
  try {
    res = await fetch(`${API}${path}`, {
      method,
      headers,
      body: body === undefined ? undefined : JSON.stringify(body),
      signal: AbortSignal.timeout(10000),
    });
  } catch (error) {
    throw new Error(`cannot reach ${API}${path}: ${error.message}`);
  }

  const text = await res.text();
  let data = null;
  try {
    data = text ? JSON.parse(text) : null;
  } catch {
    data = { raw: text };
  }

  if (expect !== undefined && res.status !== expect) {
    throw new Error(
      `${method} ${path} expected ${expect}, got ${res.status}: ${text}`,
    );
  }
  return { status: res.status, data };
}

async function main() {
  console.log(`Smoke test against ${API}\n`);

  console.log('Auth');
  const bad = await call('/auth/login', {
    method: 'POST',
    body: { email: EMAIL, password: 'wrong-password' },
  });
  check('wrong password is rejected', bad.status === 401, `status ${bad.status}`);

  const login = await call('/auth/login', {
    method: 'POST',
    body: { email: EMAIL, password: PASSWORD },
    expect: 200,
  });
  check('login returns a token', typeof login.data?.token === 'string' && login.data.token.length > 0);
  authToken = login.data?.token || '';

  if (process.env.SMOKE_EXPECT_AUTH === '1') {
    const denied = await call('/wallet', { auth: false });
    check('protected route rejects missing token', denied.status === 401, `status ${denied.status}`);
  }

  console.log('\nWallet');
  const init = await call('/wallet', {
    method: 'POST',
    body: { amount: 1000 },
    expect: 200,
  });
  check('wallet initialized to 1000', init.data?.balance === 1000);

  const wallet = await call('/wallet', { expect: 200 });
  check('wallet returns 1000', wallet.data?.balance === 1000);

  console.log('\nManual expense');
  const expense = await call('/transactions', {
    method: 'POST',
    body: { amount: 25.5, date: '2026-11-30', reason: 'Groceries' },
    expect: 200,
  });
  check('expense recorded', expense.data?.amount === 25.5 && expense.data?.reason === 'Groceries');

  const afterExpense = await call('/wallet', { expect: 200 });
  check('balance is 974.5 after expense', afterExpense.data?.balance === 974.5);

  console.log('\nGoogle Pay flow');
  const payment = await call('/payments', {
    method: 'POST',
    body: { amount: 75, recipient: 'Acme Corp', reason: 'Consulting' },
    expect: 200,
  });
  check(
    'payment initiated as pending',
    typeof payment.data?.id === 'string' && payment.data?.status === 'pending',
  );

  const webhookBody = {
    eventType: 'payment.captured',
    transactionId: 'smoke_gpay_tx_1',
    paymentId: payment.data.id,
    amount: 75,
    currency: 'USD',
    description: 'Consulting',
  };

  const webhook1 = await call('/webhooks/payments', {
    method: 'POST',
    body: webhookBody,
    expect: 200,
  });
  check('webhook accepted', webhook1.data?.received === true);

  const afterPayment = await call('/wallet', { expect: 200 });
  check('balance is 899.5 after payment', afterPayment.data?.balance === 899.5);

  const webhook2 = await call('/webhooks/payments', {
    method: 'POST',
    body: webhookBody,
    expect: 200,
  });
  check('duplicate webhook accepted idempotently', webhook2.data?.received === true);

  const afterDuplicate = await call('/wallet', { expect: 200 });
  check('duplicate webhook did not change balance', afterDuplicate.data?.balance === 899.5);

  const list = await call('/transactions', { expect: 200 });
  check('exactly 2 transactions recorded', Array.isArray(list.data) && list.data.length === 2, `got ${list.data?.length}`);

  console.log('\nGuards');
  // A real payment must be recorded even when it exceeds the tracked balance:
  // the phone can pay before the user has seeded their wallet.
  const overdraft = await call('/transactions', {
    method: 'POST',
    body: { amount: 999999, date: '2026-11-30', reason: 'Too much' },
    expect: 200,
  });
  check('overdraft is recorded instead of rejected', overdraft.data?.amount === 999999);

  const afterOverdraft = await call('/wallet', { expect: 200 });
  check(
    'balance is allowed to go negative',
    afterOverdraft.data?.balance === 899.5 - 999999,
    `got ${afterOverdraft.data?.balance}`,
  );

  const missing = await call('/does-not-exist');
  check('unknown route returns 404 JSON', missing.status === 404);

  console.log(`\n${passed} passed, ${failed} failed`);
  process.exit(failed === 0 ? 0 : 1);
}

main().catch((error) => {
  console.error(`\nSmoke test crashed: ${error.message}`);
  process.exit(1);
});
