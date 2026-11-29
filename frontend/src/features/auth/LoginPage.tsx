import { useState, type FormEvent, type InputHTMLAttributes } from 'react';
import { Link, Navigate, useSearchParams } from 'react-router';
import { Alert, Button } from '@/components/ui';
import { EyeIcon, EyeOffIcon, GoogleLogo } from '@/components/ui/icons';
import { api, ApiError } from '@/lib/api/client';
import { AuthLayout } from './AuthLayout';
import { safeNext } from './redirect';
import { googleSignInUrl, useLogin, useMe, useProviders, useSignUp } from './session';

type Mode = 'signin' | 'signup';

/** Server password rule (PRD AUTH-1, PasswordPolicy): 12 to 128 characters. */
export const PASSWORD_MIN = 12;
const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

/** Messages for `/login?error=<code>` after a Google round trip (PRD AUTH-9). */
const GOOGLE_ERRORS: Record<string, string> = {
  google_disabled: 'Google sign-in is not set up on this server yet. Use your email and password.',
  google_cancelled: 'Google sign-in was cancelled.',
  google_expired: 'The Google sign-in took too long or was started in another tab. Please try again.',
  google_email_unverified: 'Google has not verified the email address of that account.',
  google_other_account: 'This account is already linked to a different Google account.',
  account_disabled: 'This account is deactivated. Contact your exam administrator.',
  google_failed: 'Google sign-in could not be completed. Please try again.',
  google_unreachable: 'Google could not be reached. Check your connection and try again.',
  rate_limited: 'Too many sign-in attempts. Wait a minute and try again.',
};

export function LoginPage() {
  return <AuthPage mode="signin" />;
}

export function SignUpPage() {
  return <AuthPage mode="signup" />;
}

/**
 * References Signin.png / Signup.png. PRD AUTH-1 (sign-in), AUTH-8 (sign-up as candidate), AUTH-9 (Google, the only
 * social provider).
 */
function AuthPage({ mode }: { mode: Mode }) {
  const me = useMe();
  const [params] = useSearchParams();
  const next = safeNext(params.get('next'));
  if (me.data) {
    // Back to the page that asked for the sign-in, e.g. a test's System Check link.
    return <Navigate to={next} replace />;
  }
  const query = params.get('next') ? `?next=${encodeURIComponent(next)}` : '';
  const googleError = params.get('error');
  return (
    <AuthLayout>
      <h1 className="text-[1.75rem] font-bold leading-[2.6rem] tracking-tight sm:text-[2rem]">
        {mode === 'signin' ? <>Welcome back!<br />Login to your account</> : <>Join us<br />Create an ExamPlatform account</>}
      </h1>
      <p className="mt-4 text-note text-fg">
        {mode === 'signin' ? 'It’s nice to see you again. Ready for your next test?' : 'Sign up as a candidate to take your tests'}
      </p>

      {googleError && GOOGLE_ERRORS[googleError] ? <div className="mt-6"><Alert>{GOOGLE_ERRORS[googleError]}</Alert></div> : null}

      {mode === 'signin' ? <SignInForm key="signin" /> : <SignUpForm key="signup" />}

      <GoogleButton next={next} />

      <p className="mt-16 text-center text-body text-fg">
        {mode === 'signin' ? 'Don’t have an account? ' : 'Already have an account? '}
        <Link to={mode === 'signin' ? `/signup${query}` : `/login${query}`} replace className="text-link hover:underline">
          {mode === 'signin' ? 'Sign up' : 'Log in'}
        </Link>
      </p>
    </AuthLayout>
  );
}

/** Shown only when the server has a Google client configured. A full-page navigation, not a popup or script. */
function GoogleButton({ next }: { next: string }) {
  const providers = useProviders();
  if (!providers.data?.google) {
    return null;
  }
  return (
    <>
      <div className="mb-6 mt-14 flex items-center gap-8 text-note text-fg-subtle" aria-hidden>
        <span className="h-px flex-1 bg-line-strong" />or<span className="h-px flex-1 bg-line-strong" />
      </div>
      <a href={googleSignInUrl(next)}
        className="flex h-[54px] w-full items-center justify-center gap-2.5 rounded-field border border-fg/70 text-body font-semibold
          text-fg transition-colors hover:bg-fg/5">
        <GoogleLogo size={22} />
        Continue with Google
      </a>
    </>
  );
}

/** Reference inputs: 46 px, grey hairline, placeholder as the visible label (a hidden label keeps it accessible). */
function TextInput({ label, error, ...props }: InputHTMLAttributes<HTMLInputElement> & { label: string; error?: string | null }) {
  const id = props.id ?? `f-${label.replace(/\W+/g, '-').toLowerCase()}`;
  return (
    <div>
      <label htmlFor={id} className="sr-only">{label}</label>
      <input id={id} placeholder={label} aria-invalid={Boolean(error)} aria-describedby={error ? `${id}-error` : undefined}
        {...props}
        className={`block h-[46px] w-full rounded-field border bg-field px-[15px] text-body text-fg placeholder:text-fg-muted
          focus:border-fg focus:outline-none ${error ? 'border-danger' : 'border-control'} ${props.className ?? ''}`} />
      {error ? <p id={`${id}-error`} role="alert" className="mt-1.5 text-caption text-danger">{error}</p> : null}
    </div>
  );
}

function PasswordInput({ value, onChange, autoComplete, error, hint }: {
  value: string;
  onChange: (value: string) => void;
  autoComplete: string;
  error?: string | null;
  hint?: string;
}) {
  const [shown, setShown] = useState(false);
  return (
    <div>
      <span className="relative block">
        <label htmlFor={`pw-${autoComplete}`} className="sr-only">Your password</label>
        <input id={`pw-${autoComplete}`} type={shown ? 'text' : 'password'} autoComplete={autoComplete} value={value}
          placeholder="Your password" maxLength={128} onChange={(e) => onChange(e.target.value)}
          aria-invalid={Boolean(error)} aria-describedby={`pw-${autoComplete}-note`}
          className={`block h-[46px] w-full rounded-field border bg-field pl-[15px] pr-12 text-body text-fg placeholder:text-fg-muted
            focus:border-fg focus:outline-none ${error ? 'border-danger' : 'border-control'}`} />
        <button type="button" onClick={() => setShown((s) => !s)} aria-label={shown ? 'Hide password' : 'Show password'}
          className="absolute right-1.5 top-1/2 inline-flex h-8 w-8 -translate-y-1/2 items-center justify-center rounded-field text-fg-muted hover:text-fg">
          {shown ? <EyeOffIcon size={18} /> : <EyeIcon size={18} />}
        </button>
      </span>
      <p id={`pw-${autoComplete}-note`} role={error ? 'alert' : undefined}
        className={`mt-1.5 text-caption ${error ? 'text-danger' : 'text-fg-subtle'} ${error || hint ? '' : 'sr-only'}`}>
        {error ?? hint ?? ''}
      </p>
    </div>
  );
}

/** The references' wide submit: disabled (muted) until the form is filled, then the platform green. */
const SUBMIT = 'h-[54px] w-full text-body';

type Errors = Partial<Record<'fullName' | 'email' | 'password', string>>;

function SignInForm() {
  const login = useLogin();
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [errors, setErrors] = useState<Errors>({});
  const [forgot, setForgot] = useState(false);

  const submit = (event: FormEvent) => {
    event.preventDefault();
    const found: Errors = {};
    if (!EMAIL.test(email.trim())) {
      found.email = 'Enter a valid email address.';
    }
    setErrors(found);
    if (Object.keys(found).length === 0) {
      login.mutate({ email: email.trim(), password });
    }
  };

  const error = login.error instanceof ApiError
    ? login.error.code === 'INVALID_CREDENTIALS' ? 'Email or password is incorrect.' : login.error.message
    : login.error ? 'Could not sign in. Check your connection.' : null;

  if (forgot) {
    return <ForgotPassword initialEmail={email} onBack={() => setForgot(false)} />;
  }
  return (
    <form onSubmit={submit} noValidate className="mt-10 space-y-[18px]">
      <TextInput label="Your email" type="email" autoComplete="username" value={email} maxLength={254}
        onChange={(e) => setEmail(e.target.value)} error={errors.email} />
      <PasswordInput value={password} onChange={setPassword} autoComplete="current-password" />
      {error ? <Alert>{error}</Alert> : null}
      <Button type="submit" size="lg" className={SUBMIT} disabled={login.isPending || !email || !password}>
        {login.isPending ? 'Logging in…' : 'Log In'}
      </Button>
      <div className="flex justify-end">
        <button type="button" onClick={() => setForgot(true)} className="text-body text-link hover:underline">Forgot password?</button>
      </div>
    </form>
  );
}

/**
 * The platform sends no email yet, so a reset request is recorded for an administrator, who issues the reset link
 * (AccountService). The answer is the same whether or not the address has an account.
 */
function ForgotPassword({ initialEmail, onBack }: { initialEmail: string; onBack: () => void }) {
  const [email, setEmail] = useState(initialEmail);
  const [state, setState] = useState<'idle' | 'sending' | 'sent' | 'failed'>('idle');
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    setState('sending');
    try {
      await api<undefined>('/api/auth/password/reset-request', { method: 'POST', body: { email: email.trim() } });
      setState('sent');
    } catch {
      setState('failed');
    }
  };
  return (
    <form onSubmit={(e) => void submit(e)} noValidate className="mt-10 space-y-[18px]">
      <p className="text-note text-fg-muted">Enter your account email. Your administrator will send you a link to set a new password.</p>
      <TextInput label="Your email" type="email" autoComplete="username" value={email} maxLength={254}
        onChange={(e) => setEmail(e.target.value)} />
      {state === 'sent' ? <Alert tone="success">Request recorded. If the address has an account, your administrator will send you a reset link.</Alert> : null}
      {state === 'failed' ? <Alert>Could not send the request. Check your connection and try again.</Alert> : null}
      <Button type="submit" size="lg" className={SUBMIT} disabled={state === 'sending' || state === 'sent' || !EMAIL.test(email.trim())}>
        {state === 'sending' ? 'Sending…' : 'Request password reset'}
      </Button>
      <div className="flex justify-end">
        <button type="button" onClick={onBack} className="text-body text-link hover:underline">Back to log in</button>
      </div>
    </form>
  );
}

function SignUpForm() {
  const signUp = useSignUp();
  const [fullName, setFullName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [errors, setErrors] = useState<Errors>({});

  const submit = (event: FormEvent) => {
    event.preventDefault();
    const found: Errors = {};
    if (fullName.trim().length < 2) {
      found.fullName = 'Enter your full name.';
    }
    if (!EMAIL.test(email.trim())) {
      found.email = 'Enter a valid email address.';
    }
    if (password.length < PASSWORD_MIN) {
      found.password = `Use at least ${PASSWORD_MIN} characters.`;
    }
    setErrors(found);
    if (Object.keys(found).length === 0) {
      signUp.mutate({ fullName: fullName.trim(), email: email.trim(), password });
    }
  };

  const failure = signUp.error;
  const serverEmail = failure instanceof ApiError && failure.code === 'EMAIL_TAKEN' ? failure.message : null;
  const serverPassword = failure instanceof ApiError && failure.code === 'WEAK_PASSWORD' ? failure.message : null;
  const general = failure && !serverEmail && !serverPassword
    ? failure instanceof ApiError ? failure.message : 'Could not create the account. Check your connection.'
    : null;

  return (
    <form onSubmit={submit} noValidate className="mt-10 space-y-[18px]">
      <TextInput label="Full Name" autoComplete="name" value={fullName} maxLength={200}
        onChange={(e) => setFullName(e.target.value)} error={errors.fullName} />
      <TextInput label="Email" type="email" autoComplete="email" value={email} maxLength={254}
        onChange={(e) => setEmail(e.target.value)} error={errors.email ?? serverEmail} />
      <PasswordInput value={password} onChange={setPassword} autoComplete="new-password"
        error={errors.password ?? serverPassword} hint={`At least ${PASSWORD_MIN} characters. A passphrase works well.`} />
      {general ? <Alert>{general}</Alert> : null}
      <Button type="submit" size="lg" className={SUBMIT} disabled={signUp.isPending || !fullName || !email || !password}>
        {signUp.isPending ? 'Creating account…' : 'Sign up'}
      </Button>
    </form>
  );
}
