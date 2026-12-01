const BASE = import.meta.env.VITE_API_URL || 'http://localhost:8090/api/v1';

async function request(path, options = {}) {
  let res;
  try {
    res = await fetch(`${BASE}${path}`, {
      headers: { 'Content-Type': 'application/json' },
      signal: AbortSignal.timeout(10000),
      ...options,
    });
  } catch {
    throw new Error('Cannot reach backend');
  }

  const text = await res.text();
  let data = {};
  try {
    data = text ? JSON.parse(text) : {};
  } catch {
    data = { raw: text };
  }

  if (!res.ok) {
    throw new Error(data.error || `HTTP ${res.status}`);
  }
  return data;
}

export const api = {
  login: (email, password) =>
    request('/auth/login', {
      method: 'POST',
      body: JSON.stringify({ email, password }),
    }),

  getWallet: () => request('/wallet'),

  setWallet: (amount) =>
    request('/wallet', {
      method: 'POST',
      body: JSON.stringify({ amount }),
    }),

  listTransactions: () => request('/transactions'),

  addTransaction: ({ amount, date, reason }) =>
    request('/transactions', {
      method: 'POST',
      body: JSON.stringify({ amount, date, reason }),
    }),

  initiatePayment: ({ amount, recipient, reason }) =>
    request('/payments', {
      method: 'POST',
      body: JSON.stringify({ amount, recipient, reason }),
    }),

  // Demo GPay confirmation: in production this comes from Google Pay's webhook.
  confirmPayment: ({ paymentId, amount, description }) =>
    request('/webhooks/payments', {
      method: 'POST',
      body: JSON.stringify({
        eventType: 'payment.captured',
        transactionId: `demo_${paymentId}`,
        paymentId,
        amount,
        description,
      }),
    }),
};
