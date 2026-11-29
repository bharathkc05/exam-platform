import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api, ApiError } from '@/lib/api/client';
import type { Gender, Me } from '@/lib/api/types';

/** The signed-in user (cookie session, PRD AUTH-2). `null` when signed out. */
export function useMe() {
  return useQuery({
    queryKey: ['me'],
    queryFn: async (): Promise<Me | null> => {
      try {
        return await api<Me>('/api/me');
      } catch (error) {
        if (error instanceof ApiError && error.status === 401) {
          return null;
        }
        throw error;
      }
    },
    staleTime: 60_000,
  });
}

export function useLogin() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (credentials: { email: string; password: string }) =>
      api<undefined>('/api/auth/login', { method: 'POST', body: credentials }),
    onSuccess: () => client.invalidateQueries({ queryKey: ['me'] }),
  });
}

export function useLogout() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: () => api<undefined>('/api/auth/logout', { method: 'POST' }),
    onSuccess: () => client.setQueryData(['me'], null),
  });
}

/** PRD AUTH-8: creates a candidate account and signs it in. */
export function useSignUp() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (body: { fullName: string; email: string; password: string }) =>
      api<Me>('/api/auth/signup', { method: 'POST', body }),
    onSuccess: (me) => client.setQueryData(['me'], me),
  });
}

/** Which sign-in methods the server offers (Google only when it is configured, PRD AUTH-9). */
export function useProviders() {
  return useQuery({
    queryKey: ['auth', 'providers'],
    queryFn: () => api<{ password: boolean; google: boolean }>('/api/auth/providers'),
    staleTime: 5 * 60_000,
  });
}

export interface PersonalDetailsInput {
  gender: Gender | null;
  genderSelfDescribed: string | null;
  contactNumber: string | null;
  college: string | null;
}

/** PRD USR-6: the user's own gender, contact number and college. */
export function useUpdatePersonalDetails() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (body: PersonalDetailsInput) => api<Me>('/api/me/personal-details', { method: 'PUT', body }),
    onSuccess: (me) => client.setQueryData(['me'], me),
  });
}

/** Full-page navigation into Google's consent screen; the server redirects back into the app (PRD AUTH-9). */
export function googleSignInUrl(next: string): string {
  return next === '/' ? '/api/auth/google/start' : `/api/auth/google/start?next=${encodeURIComponent(next)}`;
}
