import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { createBrowserRouter, Navigate, Outlet, RouterProvider } from 'react-router';
import { Page, Spinner } from '@/components/ui';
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

const router = createBrowserRouter([
  { path: '/login', element: <LoginPage /> },
  {
    element: <RequireSignIn />,
    children: [
      { path: '/', element: <MyExamsPage /> },
      { path: '/attempts/:attemptId/check', element: <SystemCheckPage /> },
      { path: '/attempts/:attemptId', element: <ExamPage /> },
      { path: '/results/:attemptId', element: <ResultPage /> },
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
