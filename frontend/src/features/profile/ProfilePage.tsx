import { useState, type FormEvent, type ReactNode } from 'react';
import { Link } from 'react-router';
import { Alert, Button, Field, INPUT, Spinner, ThemeToggle } from '@/components/ui';
import { UserMenu } from '@/components/UserMenu';
import { CheckCircleIcon } from '@/components/ui/icons';
import { useMe, useUpdatePersonalDetails, type PersonalDetailsInput } from '@/features/auth/session';
import { ApiError } from '@/lib/api/client';
import type { Gender, Me } from '@/lib/api/types';

const GENDERS: { value: Gender; label: string }[] = [
  { value: 'MALE', label: 'Male' },
  { value: 'FEMALE', label: 'Female' },
  { value: 'NON_BINARY', label: 'Non-binary' },
  { value: 'PREFER_NOT_TO_SAY', label: 'Prefer not to say' },
  { value: 'SELF_DESCRIBED', label: 'Prefer to self-describe' },
];

const ROLE_LABEL: Record<Me['role'], string> = {
  STUDENT: 'Candidate', EXAMINER: 'Examiner', PROCTOR: 'Proctor', ADMIN: 'Administrator',
};

/** The ten digits after +91, as the person types them (spaces and dashes dropped). */
export function localDigits(stored: string | null | undefined): string {
  return stored?.startsWith('+91') ? stored.slice(3) : stored ?? '';
}

/** PRD USR-6: an Indian mobile number, ten digits starting with 6-9. Empty is allowed. */
export function contactError(digits: string): string | null {
  if (digits === '') {
    return null;
  }
  if (!/^\d{10}$/.test(digits)) {
    return 'Enter the 10-digit mobile number.';
  }
  return /^[6-9]/.test(digits) ? null : 'Indian mobile numbers start with 6, 7, 8 or 9.';
}

interface Form {
  gender: Gender | '';
  genderSelfDescribed: string;
  contact: string;
  college: string;
}

function formOf(me: Me): Form {
  return {
    gender: me.gender ?? '',
    genderSelfDescribed: me.genderSelfDescribed ?? '',
    contact: localDigits(me.contactNumber),
    college: me.college ?? '',
  };
}

/**
 * PRD USR-6, in the layout of reference Dashboard.png: a dark top bar with the account menu, then titled sections of
 * soft cards. Every role sees its account and edits its own gender, contact number and college.
 */
export function ProfilePage() {
  const me = useMe();
  return (
    <div className="min-h-screen bg-canvas text-fg">
      <header className="flex h-[62px] items-center gap-6 bg-[#141416] px-4 text-white sm:px-12">
        <Link to="/" aria-label="ExamPlatform home" className="flex items-center gap-1 text-section font-bold tracking-tight text-white">
          ExamPlatform<span aria-hidden className="ml-0.5 h-4 w-2.5 rounded-[1px] bg-accent" />
        </Link>
        <span aria-hidden className="hidden h-5 w-px bg-white/30 sm:block" />
        <nav aria-label="Main" className="flex h-full items-stretch">
          <Link to="/" className="flex items-center border-b-[3px] border-transparent px-3 text-note text-white/70 hover:text-white sm:px-6">Home</Link>
          <span aria-current="page" className="flex items-center border-b-[3px] border-accent px-3 text-note font-semibold sm:px-6">Profile</span>
        </nav>
        <div className="ml-auto flex items-center gap-3 sm:gap-5">
          <ThemeToggle className="!text-white hover:!bg-white/10" />
          <UserMenu onDark />
        </div>
      </header>
      <main className="mx-auto w-full max-w-[1100px] px-4 pb-16 pt-10 sm:px-8 sm:pt-14">
        <h1 className="text-section font-semibold sm:text-[1.5rem]">Your profile</h1>
        <p className="mt-1.5 text-note text-fg">Your account, and the personal details you choose to share.</p>
        {me.isPending ? <div className="mt-8"><Spinner /></div> : null}
        {me.data ? (
          <div className="mt-10 space-y-12">
            <AccountCard me={me.data} />
            <PersonalDetailsCard me={me.data} />
          </div>
        ) : null}
      </main>
    </div>
  );
}

function Panel({ title, description, children }: { title: string; description?: string; children: ReactNode }) {
  return (
    <section>
      <h2 className="text-section font-semibold">{title}</h2>
      {description ? <p className="mt-1 text-note text-fg-muted">{description}</p> : null}
      <div className="mt-5 rounded-box bg-surface px-5 py-6 sm:px-8 sm:py-8">{children}</div>
    </section>
  );
}

function AccountCard({ me }: { me: Me }) {
  const methods = [me.hasPassword ? 'Email and password' : null, me.googleLinked ? 'Google' : null].filter(Boolean).join(' · ');
  return (
    <Panel title="Account" description="Managed by your organization. Ask your exam administrator to correct these.">
      <dl className="grid gap-x-6 gap-y-4 sm:grid-cols-2">
        <Item label="Full name" value={me.fullName} />
        <Item label="Email" value={me.email} />
        <Item label="Roll number / ID" value={me.externalId || 'Not set'} muted={!me.externalId} />
        <Item label="Role" value={ROLE_LABEL[me.role]} />
        <Item label="Sign-in methods" value={methods || 'Email and password'} />
      </dl>
    </Panel>
  );
}

function Item({ label, value, muted = false }: { label: string; value: string; muted?: boolean }) {
  return (
    <div className="min-w-0">
      <dt className="text-caption text-fg-subtle">{label}</dt>
      <dd className={`mt-0.5 break-words text-body ${muted ? 'text-fg-subtle' : 'text-fg'}`}>{value}</dd>
    </div>
  );
}

function PersonalDetailsCard({ me }: { me: Me }) {
  const update = useUpdatePersonalDetails();
  const [form, setForm] = useState<Form>(() => formOf(me));
  const [errors, setErrors] = useState<Partial<Record<keyof Form, string>>>({});
  const [saved, setSaved] = useState(false);
  const initial = formOf(me);
  const dirty = JSON.stringify(form) !== JSON.stringify(initial);

  const set = <K extends keyof Form>(key: K, value: Form[K]) => {
    setSaved(false);
    setForm((f) => ({ ...f, [key]: value }));
  };

  const submit = (event: FormEvent) => {
    event.preventDefault();
    const found: Partial<Record<keyof Form, string>> = {};
    const contact = contactError(form.contact);
    if (contact) {
      found.contact = contact;
    }
    if (form.gender === 'SELF_DESCRIBED' && !form.genderSelfDescribed.trim()) {
      found.genderSelfDescribed = 'Describe your gender, or pick another option.';
    }
    if (form.college.trim() && form.college.trim().length < 2) {
      found.college = 'Enter the full name of your college.';
    }
    setErrors(found);
    if (Object.keys(found).length > 0) {
      return;
    }
    const body: PersonalDetailsInput = {
      gender: form.gender || null,
      genderSelfDescribed: form.gender === 'SELF_DESCRIBED' ? form.genderSelfDescribed.trim() : null,
      contactNumber: form.contact ? `+91${form.contact}` : null,
      college: form.college.trim() || null,
    };
    update.mutate(body, {
      onSuccess: (next) => {
        setForm(formOf(next));
        setSaved(true);
      },
    });
  };

  const serverError = update.error instanceof ApiError ? update.error.message
    : update.error ? 'Could not save. Check your connection and try again.' : null;

  return (
    <Panel title="Personal details" description="Optional. Only you and the administrators of your organization can see these.">
      <form onSubmit={submit} noValidate className="space-y-5">
        <div className="grid gap-5 sm:grid-cols-2">
          <Field label="Gender">
            <select value={form.gender} onChange={(e) => set('gender', e.target.value as Gender | '')} className={INPUT}>
              <option value="">Not specified</option>
              {GENDERS.map((g) => <option key={g.value} value={g.value}>{g.label}</option>)}
            </select>
          </Field>
          {form.gender === 'SELF_DESCRIBED' ? (
            <Field label="Your gender" error={errors.genderSelfDescribed} required>
              <input value={form.genderSelfDescribed} maxLength={50} onChange={(e) => set('genderSelfDescribed', e.target.value)}
                aria-invalid={Boolean(errors.genderSelfDescribed)}
                className={`${INPUT} ${errors.genderSelfDescribed ? 'border-danger' : ''}`} />
            </Field>
          ) : null}
        </div>
        <Field label="Contact number" error={errors.contact} hint="Indian mobile number, 10 digits.">
          <span className={`flex h-11 overflow-hidden rounded-field border bg-field focus-within:border-fg
            ${errors.contact ? 'border-danger' : 'border-control'}`}>
            <span className="flex items-center border-r border-line px-3 text-body text-fg-muted" aria-hidden>+91</span>
            <input type="tel" inputMode="numeric" autoComplete="tel-national" placeholder="98765 43210"
              value={form.contact} aria-invalid={Boolean(errors.contact)}
              onChange={(e) => set('contact', e.target.value.replace(/\D/g, '').slice(0, 10))}
              className="min-w-0 flex-1 bg-transparent px-[15px] text-body text-fg focus:outline-none" />
          </span>
        </Field>
        <Field label="College" error={errors.college} hint="Your college or university, as you'd like it shown.">
          <input value={form.college} maxLength={150} autoComplete="organization" onChange={(e) => set('college', e.target.value)}
            aria-invalid={Boolean(errors.college)} className={`${INPUT} ${errors.college ? 'border-danger' : ''}`} />
        </Field>
        {serverError ? <Alert>{serverError}</Alert> : null}
        <div className="flex flex-wrap items-center gap-4">
          <Button type="submit" size="md" disabled={!dirty || update.isPending}>
            {update.isPending ? 'Saving…' : 'Save changes'}
          </Button>
          {dirty && !update.isPending ? (
            <button type="button" className="text-note text-fg-muted hover:text-fg hover:underline"
              onClick={() => { setForm(initial); setErrors({}); update.reset(); }}>
              Discard
            </button>
          ) : null}
          <span role="status" aria-live="polite" className="flex items-center gap-1.5 text-note text-accent-text">
            {saved && !dirty ? <><CheckCircleIcon size={18} />Saved</> : null}
          </span>
        </div>
      </form>
    </Panel>
  );
}
