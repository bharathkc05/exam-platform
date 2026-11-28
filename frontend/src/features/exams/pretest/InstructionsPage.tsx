import { useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { OnboardingLayout } from '@/components/onboarding/OnboardingLayout';
import { Alert, Button, Collapsible, Spinner } from '@/components/ui';
import { instructionItems, PRE_TEST_STEPS, usePreTest } from './usePreTest';
import { PreTestCentered } from './PreTestCentered';

/** The platform's standard rules, shown before the exam's own instructions (PRD SYS-5, ATT-2). */
const STANDARD_RULES = [
  'This is a timed test. Please make sure you are not interrupted during the test, as the timer cannot be paused once started.',
  'Please ensure you have a stable internet connection.',
];

/**
 * Step 1 of the pre-test flow (reference 1, PRD SYS-5): numbered instructions and the test format, a collapsible
 * table of the candidate's sections with their question counts. No question content is shown before Start.
 */
export function InstructionsPage() {
  const { attemptId = '' } = useParams();
  const navigate = useNavigate();
  const preTest = usePreTest(attemptId);
  const [sectionsOpen, setSectionsOpen] = useState(true);

  if (preTest.status === 'loading') {
    return <PreTestCentered><Spinner /></PreTestCentered>;
  }
  if (preTest.status === 'error') {
    return <PreTestCentered><Alert>{preTest.message}</Alert></PreTestCentered>;
  }

  const { exam, config, timing } = preTest;
  const rules = [...STANDARD_RULES, ...instructionItems(config.instructions)];

  return (
    <OnboardingLayout
      examTitle={exam.title}
      timing={timing}
      step={PRE_TEST_STEPS.indexOf('instructions') + 1}
      totalSteps={PRE_TEST_STEPS.length}
      links={<Link to="/me/privacy" className="text-link underline">Privacy &amp; my data</Link>}
      actions={<Button size="lg" onClick={() => navigate(`/attempts/${attemptId}/details`)}>Continue</Button>}>
      <h2 className="text-title font-bold">Instructions</h2>
      <ol className="mt-[22px] list-decimal space-y-[7px] pl-[26px] text-fg-muted marker:text-fg-muted">
        {rules.map((rule, i) => <li key={i} className="pl-1">{rule}</li>)}
      </ol>

      <h2 className="mt-[38px] text-title font-bold">Test Format</h2>
      <Collapsible
        className="mt-4 rounded-box border border-line"
        headerClassName="bg-surface px-[18px] py-[21px] text-body text-fg"
        title="Section Details"
        open={sectionsOpen}
        onToggle={() => setSectionsOpen((open) => !open)}>
        {config.sections.length === 0 ? (
          <p className="border-t border-line bg-canvas px-[18px] py-4 text-fg-muted">
            The section list appears here once your question paper is ready, shortly before the test opens.
          </p>
        ) : (
          <table className="w-full border-t border-line bg-canvas text-body">
            <thead className="table-head text-left">
              <tr>
                <th scope="col" className="w-[18%] px-[18px] py-3 font-normal">No.</th>
                <th scope="col" className="w-[50%] px-[18px] py-3 font-normal">Section</th>
                <th scope="col" className="w-[32%] px-[18px] py-3 font-normal">Questions</th>
              </tr>
            </thead>
            <tbody>
              {config.sections.map((section, i) => (
                <tr key={section.ordinal} className="border-t border-line">
                  <td className="px-[18px] py-[13px] text-fg">{i + 1}</td>
                  <td className="px-[18px] py-[13px] text-fg">{section.title}</td>
                  <td className="px-[18px] py-[13px] text-fg">{section.questions}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </Collapsible>
    </OnboardingLayout>
  );
}
