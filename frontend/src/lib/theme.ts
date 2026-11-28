import { useSyncExternalStore } from 'react';

/**
 * Dark/light theme (design system, references 1-5). Dark is the default; the choice is a per-browser convenience kept
 * in localStorage, so every access is guarded (private windows and blocked storage must still render).
 */
export type Theme = 'dark' | 'light';

const STORAGE_KEY = 'ep-theme';
const listeners = new Set<() => void>();

function stored(): Theme {
  try {
    return window.localStorage.getItem(STORAGE_KEY) === 'light' ? 'light' : 'dark';
  } catch {
    return 'dark';
  }
}

let current: Theme = typeof window === 'undefined' ? 'dark' : stored();

function apply(theme: Theme) {
  document.documentElement.dataset.theme = theme;
}

/** Applies the remembered theme; called once before the first render. */
export function initTheme() {
  apply(current);
}

export function setTheme(theme: Theme) {
  current = theme;
  apply(theme);
  try {
    window.localStorage.setItem(STORAGE_KEY, theme);
  } catch {
    // Storage unavailable: the choice lasts for this page only.
  }
  listeners.forEach((listener) => listener());
}

export function useTheme(): [Theme, (theme: Theme) => void] {
  const theme = useSyncExternalStore(
    (listener) => {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    () => current,
  );
  return [theme, setTheme];
}
