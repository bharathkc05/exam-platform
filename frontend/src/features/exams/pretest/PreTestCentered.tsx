import type { ReactNode } from 'react';

/** Loading and error states of the pre-test pages, on the same backdrop. */
export function PreTestCentered({ children }: { children: ReactNode }) {
  return <div className="backdrop-app flex min-h-screen items-center justify-center p-6 text-fg">{children}</div>;
}
