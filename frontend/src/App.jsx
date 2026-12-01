import { useCallback, useEffect, useState } from 'react';
import { api } from './api.js';

const TOKEN_KEY = 'finance_token';
const EMAIL_KEY = 'finance_email';

const money = (value) =>
  new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD' }).format(
    Number(value) || 0,
  );

export default function App() {
  const [email, setEmail] = useState(localStorage.getItem(EMAIL_KEY) || '');
  const [token, setToken] = useState(localStorage.getItem(TOKEN_KEY) || '');
  const [notice, setNotice] = useState(null);
  const [busy, setBusy] = useState(false);

  const flash = useCallback((type, message) => {
    setNotice({ type, message });
    window.setTimeout(() => setNotice(null), 4000);
  }, []);

  const logout = () => {
    api.logout();
    localStorage.removeItem(TOKEN_KEY);
    localStorage.removeItem(EMAIL_KEY);
    setToken('');
    setEmail('');
  };

  useEffect(() => {
    const onExpired = () => {
      localStorage.removeItem(TOKEN_KEY);
      localStorage.removeItem(EMAIL_KEY);
      setToken('');
      setEmail('');
      flash('error', 'Session expired — please sign in again');
    };
    window.addEventListener('finance:session-expired', onExpired);
    return () => window.removeEventListener('finance:session-expired', onExpired);
  }, [flash]);

  if (!token) {
    return (
      <Login
        onSuccess={(data) => {
          localStorage.setItem(TOKEN_KEY, data.token);
          localStorage.setItem(EMAIL_KEY, data.email);
          setToken(data.token);
          setEmail(data.email);
        }}
        onError={(message) => flash('error', message)}
        notice={notice}
      />
    );
  }

  return (
    <Dashboard
      email={email}
      busy={busy}
      setBusy={setBusy}
      flash={flash}
      notice={notice}
      onLogout={logout}
    />
  );
}

function Login({ onSuccess, onError, notice }) {
  const [email, setEmail] = useState('admin@finance.com');
  const [password, setPassword] = useState('');
  const [submitting, setSubmitting] = useState(false);

  const submit = async (event) => {
    event.preventDefault();
    setSubmitting(true);
    try {
      const data = await api.login(email.trim(), password);
      onSuccess(data);
    } catch (error) {
      onError(error.message);
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <main className="center">
      <form className="card auth" onSubmit={submit}>
        <h1>Finance</h1>
        <p className="muted">Sign in to continue</p>
        {notice && <Notice notice={notice} />}
        <label>
          Email
          <input
            type="email"
            value={email}
            onChange={(e) => setEmail(e.target.value)}
            autoComplete="username"
            required
          />
        </label>
        <label>
          Password
          <input
            type="password"
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            autoComplete="current-password"
            required
          />
        </label>
        <button type="submit" disabled={submitting}>
          {submitting ? 'Signing in…' : 'Sign in'}
        </button>
      </form>
    </main>
  );
}

function Dashboard({ email, busy, setBusy, flash, notice, onLogout }) {
  const [balance, setBalance] = useState(null);
  const [transactions, setTransactions] = useState([]);
  const [loaded, setLoaded] = useState(false);

  const refresh = useCallback(async () => {
    try {
      const [wallet, txs] = await Promise.all([
        api.getWallet(),
        api.listTransactions(),
      ]);
      setBalance(wallet.balance);
      setTransactions(Array.isArray(txs) ? txs : []);
    } catch (error) {
      flash('error', error.message);
    } finally {
      setLoaded(true);
    }
  }, [flash]);

  useEffect(() => {
    refresh();
  }, [refresh]);

  const run = async (action, successMessage) => {
    setBusy(true);
    try {
      await action();
      await refresh();
      if (successMessage) flash('success', successMessage);
      return true;
    } catch (error) {
      flash('error', error.message);
      return false;
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="shell">
      <header className="topbar">
        <div>
          <strong>Finance</strong>
          <span className="muted"> · {email}</span>
        </div>
        <button className="ghost" onClick={onLogout}>
          Sign out
        </button>
      </header>

      {notice && <Notice notice={notice} />}

      <main className="grid">
        <section className="card balance-card">
          <p className="muted">Current balance</p>
          <p className="balance">{loaded ? money(balance) : '—'}</p>
          <SetBalance busy={busy} run={run} />
        </section>

        <section className="card">
          <h2>Add expense</h2>
          <ExpenseForm busy={busy} run={run} />
        </section>

        <section className="card">
          <h2>Google Pay</h2>
          <GPayFlow busy={busy} run={run} />
        </section>

        <section className="card wide">
          <h2>Transactions</h2>
          {transactions.length === 0 ? (
            <p className="muted">
              {loaded ? 'No transactions yet.' : 'Loading…'}
            </p>
          ) : (
            <table>
              <thead>
                <tr>
                  <th>Date</th>
                  <th>Reason</th>
                  <th className="right">Amount</th>
                </tr>
              </thead>
              <tbody>
                {transactions.map((tx) => (
                  <tr key={tx.id}>
                    <td>{formatDate(tx.date)}</td>
                    <td>{tx.reason}</td>
                    <td className="right">−{money(tx.amount)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </section>
      </main>
    </div>
  );
}

function SetBalance({ busy, run }) {
  const [amount, setAmount] = useState('');

  const submit = async (event) => {
    event.preventDefault();
    const value = Number(amount);
    if (!Number.isFinite(value) || value < 0) return;
    const ok = await run(() => api.setWallet(value), 'Balance updated');
    if (ok) setAmount('');
  };

  return (
    <form className="row" onSubmit={submit}>
      <input
        type="number"
        step="0.01"
        min="0"
        placeholder="Set total money"
        value={amount}
        onChange={(e) => setAmount(e.target.value)}
        required
      />
      <button type="submit" disabled={busy}>
        Set
      </button>
    </form>
  );
}

function ExpenseForm({ busy, run }) {
  const [amount, setAmount] = useState('');
  const [date, setDate] = useState(new Date().toISOString().slice(0, 10));
  const [reason, setReason] = useState('');

  const submit = async (event) => {
    event.preventDefault();
    const ok = await run(
      () =>
        api.addTransaction({
          amount: Number(amount),
          date,
          reason: reason.trim(),
        }),
      'Expense recorded',
    );
    if (ok) {
      setAmount('');
      setReason('');
    }
  };

  return (
    <form className="stack" onSubmit={submit}>
      <label>
        Amount
        <input
          type="number"
          step="0.01"
          min="0.01"
          value={amount}
          onChange={(e) => setAmount(e.target.value)}
          required
        />
      </label>
      <label>
        Date
        <input
          type="date"
          value={date}
          onChange={(e) => setDate(e.target.value)}
          required
        />
      </label>
      <label>
        Reason
        <input
          value={reason}
          onChange={(e) => setReason(e.target.value)}
          placeholder="e.g. Groceries"
          required
        />
      </label>
      <button type="submit" disabled={busy}>
        Add expense
      </button>
    </form>
  );
}

function GPayFlow({ busy, run }) {
  const [amount, setAmount] = useState('');
  const [recipient, setRecipient] = useState('');
  const [purpose, setPurpose] = useState('');
  const [confirming, setConfirming] = useState(null);

  const review = (event) => {
    event.preventDefault();
    setConfirming({
      amount: Number(amount),
      recipient: recipient.trim(),
      reason: purpose.trim(),
    });
  };

  const pay = async () => {
    const draft = confirming;
    setConfirming(null);
    await run(async () => {
      const payment = await api.initiatePayment(draft);
      await api.confirmPayment({
        paymentId: payment.id,
        amount: draft.amount,
        description: draft.reason,
      });
    }, `Paid ${money(draft.amount)} to ${draft.recipient}`);
    setAmount('');
    setRecipient('');
    setPurpose('');
  };

  return (
    <>
      <form className="stack" onSubmit={review}>
        <label>
          Amount
          <input
            type="number"
            step="0.01"
            min="0.01"
            value={amount}
            onChange={(e) => setAmount(e.target.value)}
            required
          />
        </label>
        <label>
          Pay to
          <input
            value={recipient}
            onChange={(e) => setRecipient(e.target.value)}
            placeholder="Recipient"
            required
          />
        </label>
        <label>
          Purpose
          <input
            value={purpose}
            onChange={(e) => setPurpose(e.target.value)}
            placeholder="What is this payment for?"
            required
          />
        </label>
        <button type="submit" className="gpay" disabled={busy}>
          Pay with Google Pay
        </button>
      </form>

      {confirming && (
        <div className="overlay" role="dialog" aria-modal="true">
          <div className="card dialog">
            <h2>Confirm Google Pay</h2>
            <p>
              Pay <strong>{money(confirming.amount)}</strong> to{' '}
              <strong>{confirming.recipient}</strong>
            </p>
            <p className="muted">Purpose: {confirming.reason}</p>
            <div className="row right">
              <button className="ghost" onClick={() => setConfirming(null)}>
                No
              </button>
              <button onClick={pay} disabled={busy}>
                Yes, pay
              </button>
            </div>
          </div>
        </div>
      )}
    </>
  );
}

function Notice({ notice }) {
  return <div className={`notice ${notice.type}`}>{notice.message}</div>;
}

function formatDate(value) {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : date.toLocaleDateString();
}
