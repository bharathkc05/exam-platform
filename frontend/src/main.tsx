import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { createBrowserRouter, Navigate, Outlet, RouterProvider } from 'react-router';
import type { Role } from '@/lib/api/types';
import { Alert, Page, Spinner } from '@/components/ui';
import { BankPage } from '@/features/authoring/BankPage';
import { BanksPage } from '@/features/authoring/BanksPage';
import { PaperEditorPage } from '@/features/authoring/PaperEditorPage';
import { PapersPage } from '@/features/authoring/PapersPage';
import { QuestionEditorPage } from '@/features/authoring/QuestionEditorPage';
import { LoginPage } from '@/features/auth/LoginPage';
import { useMe } from '@/features/auth/session';
import { ExamPage } from '@/features/exam-runtime/ExamPage';
import { MyExamsPage } from '@/features/exams/MyExamsPage';
import { ResultPage } from '@/features/results/ResultPage';
import { SystemCheckPage } from '@/features/system-check/SystemCheckPage';
import './index.css';

const queryClient = new QueryClient({
  defaultOptions: { queries: { retry: 1, refetchOnWindowFocus: false } },
});

function RequireSignIn() {
  const me = useMe();
  if (me.isPending) {
    return (
      <Page>
        <Spinner />
      </Page>
    );
  }
  return me.data ? <Outlet /> : <Navigate to="/login" replace />;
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
    default:
      return (
        <Page>
          <Alert tone="info">The admin and reviewer workspace is part of the next release. Use the API for now.</Alert>
        </Page>
      );
  }
}

const router = createBrowserRouter([
  { path: '/login', element: <LoginPage /> },
  {
    element: <RequireSignIn />,
    children: [
      { path: '/', element: <Home /> },
      {
        element: <RequireRole roles={['STUDENT']} />,
        children: [
          { path: '/attempts/:attemptId/check', element: <SystemCheckPage /> },
          { path: '/attempts/:attemptId', element: <ExamPage /> },
          { path: '/results/:attemptId', element: <ResultPage /> },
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
        ],
      },
    ],
  },
]);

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
