import type { ReactNode } from 'react';
import { Brand, StepDots, ThemeToggle } from '@/components/ui';
import { ClockIcon } from '@/components/ui/icons';

/**
 * The pre-test frame of references 1-3 (instructions, details, permissions). Measured at 1920 x 1200: 45 px side
 * margin, a 610 px left column (brand, exam title, timing box, help links) and a 1046 px glass card starting 92 px
 * to its right, 78 px from the top; under the card a footer row with the step dots and the actions, 52 px below it.
 */
export function OnboardingLayout({ examTitle, timing, links, step, totalSteps, actions, children }: {
  examTitle: string;
  timing?: { durationMinutes: number; window: string } | null;
  /** Help links under "Powered by" (reference: Platform Help, Execution Environment, FAQ). */
  links?: ReactNode;
  step: number;
  totalSteps: number;
  actions: ReactNode;
  children: ReactNode;
}) {
  return (
    <div className="backdrop-app min-h-screen text-fg">
      {/* On desktop the frame is exactly one screen tall, like the references: only the card's content scrolls. */}
      <div className="relative mx-auto grid min-h-screen max-w-[1920px] grid-cols-1 gap-x-[92px] gap-y-10 px-6 pb-[59px] pt-[78px]
        lg:h-screen lg:min-h-[640px] lg:grid-cols-[minmax(0,610px)_minmax(0,1046px)] lg:grid-rows-[minmax(0,1fr)_auto] lg:gap-y-[52px] lg:px-[45px]">
        <div className="absolute right-6 top-[22px] lg:right-[127px]">
          <ThemeToggle />
        </div>

        <aside className="flex flex-col pt-[20px]" aria-label="Test">
          <Brand size="lg" />
          <h1 className="mt-[44px] text-display font-bold">{examTitle}</h1>
          {timing ? (
            <div className="glass-panel mt-10 rounded-box px-[19px] py-[18px] lg:mt-auto">
              <p className="flex items-center gap-1.5 font-semibold text-fg">
                <ClockIcon size={16} />
                Test duration: {timing.durationMinutes} minutes
              </p>
              <p className="mt-1 text-fg-muted">{timing.window}</p>
            </div>
          ) : null}
        </aside>

        <main className="glass-card flex min-h-[480px] flex-col px-6 py-10 lg:min-h-0 lg:overflow-y-auto lg:px-[54px] lg:py-[56px]">
          {children}
        </main>

        <footer className="space-y-1.5 text-fg-muted lg:col-start-1 lg:row-start-2 lg:self-center">
          <p>Powered by <span className="font-bold text-fg">ExamPlatform</span></p>
          {links ? <nav className="flex flex-wrap gap-x-[18px] gap-y-1" aria-label="Help">{links}</nav> : null}
        </footer>

        <div className="flex items-center justify-between gap-4 lg:col-start-2 lg:row-start-2">
          <StepDots total={totalSteps} current={step} />
          <div className="flex items-center gap-[18px]">{actions}</div>
        </div>
      </div>
    </div>
  );
}
