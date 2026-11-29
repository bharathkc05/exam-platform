import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { createBrowserRouter, Navigate, Outlet, RouterProvider, useLocation } from 'react-router';
import type { Role } from '@/lib/api/types';
import { Page } from '@/components/AppShell';
import { Spinner } from '@/components/ui';
import { AuditPage } from '@/features/admin/AuditPage';
import { CohortDetailPage, CohortsPage } from '@/features/admin/CohortsPage';
import { PrivacyRequestsPage } from '@/features/admin/PrivacyRequestsPage';
import { UsersPage } from '@/features/admin/UsersPage';
import { PrivacyPage } from '@/features/privacy/PrivacyPage';
import { BankPage } from '@/features/authoring/BankPage';
import { BanksPage } from '@/features/authoring/BanksPage';
import { PaperEditorPage } from '@/features/authoring/PaperEditorPage';
import { PapersPage } from '@/features/authoring/PapersPage';
import { QuestionEditorPage } from '@/features/authoring/QuestionEditorPage';
import { AuthRoute, LegacyAuthRedirect } from '@/features/auth/AuthLayout';
import { LoginPage, SignUpPage } from '@/features/auth/LoginPage';
import { ProfilePage } from '@/features/profile/ProfilePage';
import { AUTH_LOGIN, AUTH_SIGNUP, loginUrl } from '@/features/auth/redirect';
import { useMe } from '@/features/auth/session';
import { ExamPage } from '@/features/exam-runtime/ExamPage';
import { CandidateDetailsPage } from '@/features/exams/details/CandidateDetailsPage';
import { MyExamsPage } from '@/features/exams/MyExamsPage';
import { InstructionsPage } from '@/features/exams/pretest/InstructionsPage';
import { ExamDetailPage } from '@/features/exams/manage/ExamDetailPage';
import { ExamFormPage } from '@/features/exams/manage/ExamFormPage';
import { ExamsListPage } from '@/features/exams/manage/ExamsListPage';
import { CaseDetailPage } from '@/features/review/CaseDetailPage';
import { ReviewQueuePage } from '@/features/review/ReviewQueuePage';
import { LiveExamsPage } from '@/features/live/LiveExamsPage';
import { LiveRoomPage } from '@/features/live/LiveRoomPage';
import { ResultPage } from '@/features/results/ResultPage';
import { SystemCheckPage } from '@/features/system-check/SystemCheckPage';
import '@fontsource-variable/manrope';
import { initTheme } from '@/lib/theme';
import './index.css';

const queryClient = new QueryClient({
  defaultOptions: { queries: { retry: 1, refetchOnWindowFocus: false } },
});

function RequireSignIn() {
  const me = useMe();
  const location = useLocation();
  if (me.isPending) {
    return (
      <Page bare>
        <Spinner />
      </Page>
    );
  }
  return me.data ? <Outlet /> : <Navigate to={loginUrl(location.pathname, location.search)} replace />;
}

/** UI-side role routing; the server enforces roles on every endpoint (PRD AUTH-4). */
function RequireRole({ roles }: { roles: Role[] }) {
  const me = useMe();
  return me.data && roles.includes(me.data.role) ? <Outlet /> : <Navigate to="/" replace />;
}

/** Each role lands in its own workspace. */
function Home() {
  const me = useMe();
  switch (me.data?.role) {
    case 'STUDENT':
      return <MyExamsPage />;
    case 'EXAMINER':
      return <Navigate to="/author/banks" replace />;
    case 'ADMIN':
      return <Navigate to="/admin/users" replace />;
    default:
      return <Navigate to="/live" replace />;
  }
}

const router = createBrowserRouter([
  {
    path: '/auth',
    element: <AuthRoute />,
    children: [
      { index: true, element: <Navigate to={AUTH_LOGIN} replace /> },
      { path: 'login', element: <LoginPage /> },
      { path: 'signup', element: <SignUpPage /> },
    ],
  },
  { path: '/login', element: <LegacyAuthRedirect to={AUTH_LOGIN} /> },
  { path: '/signup', element: <LegacyAuthRedirect to={AUTH_SIGNUP} /> },
  {
    element: <RequireSignIn />,
    children: [
      { path: '/', element: <Home /> },
      { path: '/me/profile', element: <ProfilePage /> },
      {
        element: <RequireRole roles={['STUDENT']} />,
        children: [
          { path: '/attempts/:attemptId/instructions', element: <InstructionsPage /> },
          { path: '/attempts/:attemptId/details', element: <CandidateDetailsPage /> },
          { path: '/attempts/:attemptId/check', element: <SystemCheckPage /> },
          { path: '/attempts/:attemptId', element: <ExamPage /> },
          { path: '/results/:attemptId', element: <ResultPage /> },
          { path: '/me/privacy', element: <PrivacyPage /> },
        ],
      },
      {
        element: <RequireRole roles={['EXAMINER']} />,
        children: [
          { path: '/author/banks', element: <BanksPage /> },
          { path: '/author/banks/:bankId', element: <BankPage /> },
          { path: '/author/questions/new', element: <QuestionEditorPage /> },
          { path: '/author/questions/:questionId', element: <QuestionEditorPage /> },
          { path: '/author/papers', element: <PapersPage /> },
          { path: '/author/papers/new', element: <PaperEditorPage /> },
          { path: '/author/papers/:paperId', element: <PaperEditorPage /> },
          { path: '/author/exams', element: <ExamsListPage /> },
          { path: '/author/exams/new', element: <ExamFormPage /> },
          { path: '/author/exams/:examId', element: <ExamDetailPage /> },
          { path: '/author/exams/:examId/edit', element: <ExamFormPage /> },
        ],
      },
      {
        element: <RequireRole roles={['PROCTOR', 'EXAMINER', 'ADMIN']} />,
        children: [
          { path: '/review', element: <ReviewQueuePage /> },
          { path: '/review/cases/:caseId', element: <CaseDetailPage /> },
        ],
      },
      {
        element: <RequireRole roles={['PROCTOR', 'ADMIN']} />,
        children: [
          { path: '/live', element: <LiveExamsPage /> },
          { path: '/live/exams/:examId', element: <LiveRoomPage /> },
        ],
      },
      {
        element: <RequireRole roles={['ADMIN']} />,
        children: [
          { path: '/admin/users', element: <UsersPage /> },
          { path: '/admin/cohorts', element: <CohortsPage /> },
          { path: '/admin/cohorts/:cohortId', element: <CohortDetailPage /> },
          { path: '/admin/audit', element: <AuditPage /> },
          { path: '/admin/privacy', element: <PrivacyRequestsPage /> },
        ],
      },
    ],
  },
]);

initTheme();
const root = document.getElementById('root');
if (root) {
  createRoot(root).render(
    <StrictMode>
      <QueryClientProvider client={queryClient}>
        <RouterProvider router={router} />
      </QueryClientProvider>
    </StrictMode>,
  );
}
