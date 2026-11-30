import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from '@/lib/api/client';
import type {
  Bank,
  Page,
  Paper,
  PaperInput,
  PaperValidation,
  Preview,
  Question,
  QuestionInput,
  QuestionStatus,
  QuestionSummary,
  QuestionType,
} from './model';

/** Authoring endpoints (ARCHITECTURE §6.2 assessment) as TanStack Query hooks. */

export interface QuestionFilter {
  status?: QuestionStatus;
  type?: QuestionType;
  tag?: string;
  q?: string;
  currentOnly?: boolean;
}

function query(params: Record<string, string | number | boolean | undefined>): string {
  const entries = Object.entries(params).filter(([, v]) => v !== undefined && v !== '');
  return entries.length ? `?${new URLSearchParams(entries.map(([k, v]) => [k, String(v)])).toString()}` : '';
}

export const authoringApi = {
  banks: () => api<Bank[]>('/api/banks'),
  bank: (id: string) => api<Bank>(`/api/banks/${id}`),
  createBank: (body: { name: string; description: string | null }) => api<Bank>('/api/banks', { method: 'POST', body }),
  questions: (bankId: string, filter: QuestionFilter, cursor?: string) =>
    api<Page<QuestionSummary>>(`/api/banks/${bankId}/questions${query({ ...filter, cursor, limit: 50 })}`),
  question: (id: string) => api<Question>(`/api/questions/${id}`),
  versions: (lineageId: string) => api<Question[]>(`/api/questions/lineage/${lineageId}`),
  createQuestion: (bankId: string, input: QuestionInput) =>
    api<Question>(`/api/banks/${bankId}/questions`, { method: 'POST', body: input }),
  updateQuestion: (id: string, input: QuestionInput) => api<Question>(`/api/questions/${id}`, { method: 'PUT', body: input }),
  publish: (id: string) => api<Question>(`/api/questions/${id}/publish`, { method: 'POST' }),
  archive: (id: string) => api<Question>(`/api/questions/${id}/archive`, { method: 'POST' }),
  newDraft: (lineageId: string) => api<Question>(`/api/questions/lineage/${lineageId}/drafts`, { method: 'POST' }),
  preview: (id: string, seed: number) => api<Preview>(`/api/questions/${id}/preview?seed=${seed}`),
  exportBank: (id: string) => api<unknown>(`/api/banks/${id}/export`),
  importBank: (id: string, document: unknown, publish: boolean) =>
    api<{ imported: number; published: boolean; questionIds: string[] }>(`/api/banks/${id}/import?publish=${publish}`,
      { method: 'POST', body: document }),
  archiveBank: (id: string) => api<Bank>(`/api/banks/${id}/archive`, { method: 'POST' }),
  restoreBank: (id: string) => api<Bank>(`/api/banks/${id}/restore`, { method: 'POST' }),
  deleteBank: (id: string) => api<undefined>(`/api/banks/${id}`, { method: 'DELETE' }),
  papers: () => api<Paper[]>('/api/papers'),
  archivePaper: (id: string) => api<Paper>(`/api/papers/${id}/archive`, { method: 'POST' }),
  restorePaper: (id: string) => api<Paper>(`/api/papers/${id}/restore`, { method: 'POST' }),
  deletePaper: (id: string) => api<undefined>(`/api/papers/${id}`, { method: 'DELETE' }),
  paper: (id: string) => api<Paper>(`/api/papers/${id}`),
  createPaper: (input: PaperInput) => api<Paper>('/api/papers', { method: 'POST', body: input }),
  updatePaper: (id: string, input: PaperInput) => api<Paper>(`/api/papers/${id}`, { method: 'PUT', body: input }),
  validatePaper: (id: string) => api<PaperValidation>(`/api/papers/${id}/validate`, { method: 'POST' }),
};

export function useBanks() {
  return useQuery({ queryKey: ['banks'], queryFn: authoringApi.banks });
}

export function useBank(id: string | undefined) {
  return useQuery({ queryKey: ['banks', id], queryFn: () => authoringApi.bank(id ?? ''), enabled: Boolean(id) });
}

export function useQuestion(id: string | undefined) {
  return useQuery({ queryKey: ['questions', id], queryFn: () => authoringApi.question(id ?? ''), enabled: Boolean(id) });
}

export function useCreateBank() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: authoringApi.createBank,
    onSuccess: () => client.invalidateQueries({ queryKey: ['banks'] }),
  });
}

export function usePapers() {
  return useQuery({ queryKey: ['papers'], queryFn: authoringApi.papers });
}

/** Saves JSON as a file download (bank export). */
export function downloadJson(filename: string, data: unknown): void {
  const url = URL.createObjectURL(new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' }));
  const link = document.createElement('a');
  link.href = url;
  link.download = filename;
  link.click();
  URL.revokeObjectURL(url);
}
