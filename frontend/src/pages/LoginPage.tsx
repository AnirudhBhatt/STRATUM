import { useState, type FormEvent } from 'react';
import { Link, Navigate, useLocation, useNavigate } from 'react-router';
import { motion } from 'motion/react';
import { useAuth } from '@/lib/auth';
import { ApiError } from '@/lib/api';
import { Button, Input } from '@/components/ui';

export function LoginPage() {
  const { status, login } = useAuth();
  const navigate = useNavigate();
  const location = useLocation();
  const from = (location.state as { from?: string } | null)?.from ?? '/overview';
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);

  if (status === 'authenticated') return <Navigate to={from} replace />;

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    setError(null);
    setSubmitting(true);
    try {
      await login(email.trim(), password);
      navigate(from, { replace: true });
    } catch (e) {
      if (e instanceof ApiError) {
        setError(e.code === 'INVALID_CREDENTIALS' ? 'Email or password is incorrect.' : e.message);
      } else {
        setError('Sign-in failed. Try again.');
      }
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="grid min-h-full place-items-center px-4 py-16">
      <motion.div
        initial={{ opacity: 0, y: 8 }}
        animate={{ opacity: 1, y: 0 }}
        transition={{ duration: 0.32, ease: [0.22, 1, 0.36, 1] }}
        className="w-full max-w-sm"
      >
        <div className="mb-10 text-center">
          <Link to="/" className="text-micro text-tertiary transition-colors hover:text-secondary">
            STRATUM
          </Link>
          <h1 className="mt-3 text-title text-primary">Sign in</h1>
          <p className="mt-2 text-body text-secondary">Complex infrastructure. Effortless experience.</p>
        </div>
        <form onSubmit={submit} noValidate className="flex flex-col gap-4 rounded-overlay border border-border bg-surface p-6 shadow-raised">
          <Input label="Email" type="email" autoComplete="username" required value={email} onChange={(e) => setEmail(e.target.value)} autoFocus />
          <Input label="Password" type="password" autoComplete="current-password" required value={password} onChange={(e) => setPassword(e.target.value)} />
          {error && (
            <p role="alert" className="text-callout text-danger">
              {error}
            </p>
          )}
          <Button type="submit" variant="primary" loading={submitting} disabled={!email || !password} className="mt-2 w-full">
            Sign in
          </Button>
        </form>
        <p className="mt-6 text-center text-caption text-tertiary">
          The dev profile seeds one demo user per role (admin, ops, analyst, viewer @stratum.local) with the password from <code>STRATUM_DEMO_PASSWORD</code>.
        </p>
      </motion.div>
    </div>
  );
}
