import { Link } from 'react-router';
import { Alert, LinkButton, Spinner, Table, Tag } from '@/components/ui';
import { usePapers } from './api';
import { ExaminerShell, PageHeading } from '@/components/WorkspaceShell';

/** PRD PAP-1: the examiner's papers. Frozen papers are in use by a published exam and read-only. */
export function PapersPage() {
  const papers = usePapers();
  return (
    <ExaminerShell>
      <PageHeading title="Papers" actions={<LinkButton to="/author/papers/new">New paper</LinkButton>} />
      {papers.isPending ? <Spinner /> : null}
      {papers.isError ? <Alert>Could not load your papers.</Alert> : null}
      {papers.data?.length === 0 ? <Alert tone="info">No papers yet. A paper groups questions into sections for an exam.</Alert> : null}
      {papers.data && papers.data.length > 0 ? (
        <Table head={['Paper', 'Questions', 'Total marks', 'Status', 'Created']}>
          {papers.data.map((paper) => (
            <tr key={paper.id} className="hover:bg-slate-50">
              <td className="px-4 py-3 font-semibold">
                <Link to={`/author/papers/${paper.id}`} className="text-emerald-700 hover:underline">{paper.title}</Link>
              </td>
              <td className="px-4 py-3">{paper.itemCount}</td>
              <td className="px-4 py-3">{paper.totalMarks}</td>
              <td className="px-4 py-3">{paper.status === 'FROZEN' ? <Tag tone="neutral">frozen</Tag> : <Tag tone="amber">draft</Tag>}</td>
              <td className="px-4 py-3 text-slate-600">{new Date(paper.createdAt).toLocaleDateString()}</td>
            </tr>
          ))}
        </Table>
      ) : null}
    </ExaminerShell>
  );
}
