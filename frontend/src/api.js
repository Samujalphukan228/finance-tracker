const BASE = import.meta.env.VITE_API_URL || 'http://localhost:8090/api/v1';
const TOKEN_KEY = 'finance_token';

function readToken() {
  try {
    return localStorage.getItem(TOKEN_KEY) || '';
  } catch {
    return '';
  }
}

// The backend expects `Authorization: Bearer <token>` when FINANCE_API_TOKEN is
// configured. The token comes from the login response and survives page reloads.
let authToken = readToken();

export function setAuthToken(token) {
  authToken = token || '';
  try {
    if (authToken) localStorage.setItem(TOKEN_KEY, authToken);
    else localStorage.removeItem(TOKEN_KEY);
  } catch {
    // Private mode / storage disabled: keep the in-memory token only.
  }
}

async function request(path, options = {}) {
  const headers = {
    'Content-Type': 'application/json',
    ...(options.headers || {}),
  };
  if (authToken) {
    headers.Authorization = `Bearer ${authToken}`;
  }

  let res;
  try {
    res = await fetch(`${BASE}${path}`, {
      ...options,
      headers,
      signal: AbortSignal.timeout(10000),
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

  if (res.status === 401 && authToken && path !== '/auth/login') {
    setAuthToken('');
    window.dispatchEvent(new CustomEvent('finance:session-expired'));
    throw new Error('Session expired — please sign in again');
  }
  if (!res.ok) {
    throw new Error(data.error || `HTTP ${res.status}`);
  }
  return data;
}

export const api = {
  login: async (email, password) => {
    const data = await request('/auth/login', {
      method: 'POST',
      body: JSON.stringify({ email, password }),
    });
    setAuthToken(data.token);
    return data;
  },

  logout: () => setAuthToken(''),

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
