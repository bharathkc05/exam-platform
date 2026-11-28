import { useMutation, useQuery } from '@tanstack/react-query';
import { useState, type ReactNode } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { OnboardingLayout } from '@/components/onboarding/OnboardingLayout';
import { Alert, Button, CheckboxPanel, Spinner } from '@/components/ui';
import { useMe } from '@/features/auth/session';
import { api, ApiError } from '@/lib/api/client';
import type { MyExam, SystemCheckConfig } from '@/lib/api/types';
import { formatWindowTime } from '@/lib/time/format';

const STEP = 2;
const TOTAL_STEPS = 3;

/**
 * Step 2 of the pre-test flow (reference 2, PRD SYS-4): the candidate's registered details, read-only, and a versioned
 * honesty declaration that must be ticked to continue. Nothing here is editable; corrections go through the exam owner.
 */
export function CandidateDetailsPage() {
  const { attemptId = '' } = useParams();
  const navigate = useNavigate();
  const me = useMe();
  const exams = useQuery({ queryKey: ['me', 'exams'], queryFn: () => api<MyExam[]>('/api/me/exams') });
  const config = useQuery({
    queryKey: ['system-check', attemptId],
    queryFn: () => api<SystemCheckConfig>(`/api/attempts/${attemptId}/system-check/config`),
  });
  const [agreed, setAgreed] = useState(false);
  const declare = useMutation({
    mutationFn: (version: string) =>
      api(`/api/attempts/${attemptId}/declaration`, { method: 'POST', body: { version } }),
    onSuccess: () => navigate(`/attempts/${attemptId}/check`),
  });

  const exam = exams.data?.find((e) => e.attemptId === attemptId);
  const cfg = config.data;

  if (me.isPending || exams.isPending || config.isPending) {
    return <Centered><Spinner /></Centered>;
  }
  if (!me.data || !exam || !cfg) {
    const notFound = config.error instanceof ApiError && config.error.code === 'NOT_FOUND';
    return (
      <Centered>
        <Alert>{notFound || (exams.data && !exam) ? 'This test is not available to you.' : 'Could not load your details. Reload the page to try again.'}</Alert>
      </Centered>
    );
  }

  const user = me.data;
  const declaration = cfg.declaration;
  const timing = {
    durationMinutes: exam.effectiveDurationMinutes,
    window: `You may log in any time between ${formatWindowTime(exam.entryOpensAt)} and ${formatWindowTime(exam.entryClosesAt)}`,
  };

  return (
    <OnboardingLayout
      examTitle={exam.title}
      timing={timing}
      step={STEP}
      totalSteps={TOTAL_STEPS}
      links={<Link to="/me/privacy" className="text-link underline">Privacy &amp; my data</Link>}
      actions={<>
        <Button variant="secondary" size="lg" onClick={() => navigate(`/attempts/${attemptId}/instructions`)}>Back</Button>
        <Button size="lg" disabled={!agreed || declare.isPending} onClick={() => declare.mutate(declaration.version)}>
          {declare.isPending ? 'Saving…' : 'Continue'}
        </Button>
      </>}>
      <h2 className="text-title font-bold">Your details</h2>
      <p className="mt-2 max-w-[610px] text-fg-muted">
        These are the details registered for this test. If anything is wrong, contact {cfg.examOwnerContact} before
        you start.
      </p>

      <dl className="mt-8 max-w-[610px] space-y-[27px]">
        <ReadOnlyField label="Full Name" value={user.fullName} />
        <ReadOnlyField label="Email Address" value={user.email} />
        {user.externalId ? <ReadOnlyField label="Roll Number" value={user.externalId} /> : null}
      </dl>

      <div className="mt-[27px] max-w-[610px]">
        <CheckboxPanel checked={agreed} onChange={setAgreed} disabled={declare.isPending}>
          {declaration.text}
          <span className="ml-1 text-danger" aria-hidden>*</span>
          <span className="sr-only"> (required)</span>
        </CheckboxPanel>
        {declare.error ? (
          <div className="mt-4">
            <Alert>{declarationError(declare.error)}</Alert>
          </div>
        ) : null}
      </div>
    </OnboardingLayout>
  );
}

/** A registered value shown where reference 2 has an input: same box and rhythm, but plain text the user can copy. */
function ReadOnlyField({ label, value }: { label: string; value: string }) {
  return (
    <div>
      <dt className="mb-2.5 text-fg-muted">{label}</dt>
      <dd className="flex min-h-11 items-center break-all rounded-field border border-line-strong bg-field px-[15px] py-2.5 text-fg">
        {value}
      </dd>
    </div>
  );
}

function Centered({ children }: { children: ReactNode }) {
  return <div className="backdrop-app flex min-h-screen items-center justify-center p-6 text-fg">{children}</div>;
}

function declarationError(error: Error): string {
  if (error instanceof ApiError) {
    switch (error.code) {
      case 'DECLARATION_VERSION_MISMATCH':
        return 'The declaration was updated. Reload the page to read the new wording.';
      case 'CHECK_WINDOW_CLOSED':
        return 'The system check for this test is not open right now.';
      default:
        return error.message;
    }
  }
  return 'Could not save your declaration. Check your connection and try again.';
}
