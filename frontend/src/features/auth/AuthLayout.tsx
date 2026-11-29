import type { ReactNode } from 'react';
import { Navigate, Outlet, useLocation } from 'react-router';
import { ThemeToggle } from '@/components/ui';

/**
 * Decorative backdrop of the sign-in screens (in place of the references' globe): softly blurred shapes (a circle, a
 * rounded square, an organic blob and a ring) drifting in slow loops. aria-hidden; still under prefers-reduced-motion.
 */
export function AmbientShapes() {
  return (
    <div aria-hidden className="pointer-events-none absolute inset-0 overflow-hidden">
      <span className="ambient-shape ambient-drift-1 left-[8%] top-[6%] h-[46%] w-[46%] rounded-full bg-[#2ec866] !opacity-35" />
      <span className="ambient-shape ambient-drift-2 right-[2%] top-[22%] h-[34%] w-[34%] rounded-[28%] bg-[#3a6df0] !opacity-40" />
      <span className="ambient-shape ambient-morph bottom-[-10%] left-[28%] h-[48%] w-[48%] bg-[#16a3a0] !opacity-35" />
      <span className="ambient-shape ambient-drift-3 bottom-[18%] right-[10%] h-[22%] w-[22%] rounded-full border-[26px] border-[#7c5cff] bg-transparent !opacity-35" />
      {/* Darkens towards the copy so the white text keeps its contrast whatever the shapes do. */}
      <span className="absolute inset-0 bg-[linear-gradient(180deg,rgb(14_14_16/0.35)_0%,rgb(14_14_16/0.2)_45%,rgb(14_14_16/0.85)_100%)]" />
    </div>
  );
}

function Logo() {
  return (
    <span className="flex items-center gap-1.5 text-[2rem] font-extrabold leading-none tracking-tight text-white" aria-label="ExamPlatform">
      <span aria-hidden>E</span>
      <span aria-hidden className="h-[30px] w-[22px] rounded-[2px] bg-accent" />
    </span>
  );
}

/**
 * References Signin.png / Signup.png: a wide dark brand panel (logo above, "Welcome to ExamPlatform" below) beside the
 * form. Below the lg breakpoint the panel becomes a short band above the form. The panel stays dark in both themes.
 */
export function AuthLayout({ children }: { children: ReactNode }) {
  const { pathname } = useLocation();
  return (
    <div className="flex min-h-screen flex-col bg-canvas text-fg lg:flex-row">
      <aside className="relative flex min-h-[200px] shrink-0 flex-col justify-between overflow-hidden bg-[#0e0e10] px-6 py-7 text-white
        sm:px-10 lg:min-h-screen lg:w-[60%] lg:px-[12%] lg:pb-[20vh] lg:pt-[21vh]">
        <AmbientShapes />
        <div className="relative"><Logo /></div>
        <div className="relative mt-8">
          <p className="text-section font-semibold text-white/75 lg:text-[1.75rem] lg:leading-9">Welcome to</p>
          <p className="mt-1 text-[2rem] font-bold leading-tight tracking-tight lg:mt-3 lg:text-display">ExamPlatform</p>
          <p className="mt-3 hidden text-body text-white/80 sm:block lg:mt-10">
            Fair, secure online tests for every candidate
          </p>
        </div>
      </aside>
      <main className="relative flex flex-1 flex-col">
        <div className="absolute right-4 top-4"><ThemeToggle /></div>
        <div className="flex flex-1 items-start justify-center px-5 pb-12 pt-16 sm:px-10 lg:items-center lg:pt-12">
          {/* Keyed by the path so only the form fades in; the panel on the left is never re-mounted. */}
          <div key={pathname} className="auth-pane w-full max-w-[506px]">{children}</div>
        </div>
      </main>
    </div>
  );
}

/**
 * Layout route for `/auth/*`: the brand panel and its drifting shapes stay mounted while the right-hand form switches
 * between sign-in and sign-up, so the animation continues instead of restarting.
 */
export function AuthRoute() {
  return (
    <AuthLayout>
      <Outlet />
    </AuthLayout>
  );
}

/** Old addresses (`/login`, `/signup`, also used by the server's Google redirects) keep their query string. */
export function LegacyAuthRedirect({ to }: { to: string }) {
  const { search } = useLocation();
  return <Navigate to={`${to}${search}`} replace />;
}
