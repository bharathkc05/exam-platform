import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router';
import { ChevronDownIcon } from '@/components/ui/icons';
import { useLogout, useMe } from '@/features/auth/session';

export function initials(name: string | undefined): string {
  const parts = (name ?? '').trim().split(/\s+/).filter(Boolean);
  const letters = parts.length > 1 ? `${parts[0]?.[0] ?? ''}${parts[parts.length - 1]?.[0] ?? ''}` : parts[0]?.slice(0, 1) ?? '?';
  return letters.toUpperCase();
}

/**
 * Reference Dashboard.png: the avatar with a chevron at the right of the top bar, opening the account menu (Profile,
 * Privacy for candidates, Sign out). Escape and an outside click close it; focus returns to the button.
 */
export function UserMenu({ onDark = false }: { onDark?: boolean }) {
  const me = useMe();
  const logout = useLogout();
  const [open, setOpen] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  const button = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    if (!open) {
      return;
    }
    const onPointer = (e: PointerEvent) => {
      if (!root.current?.contains(e.target as Node)) {
        setOpen(false);
      }
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        setOpen(false);
        button.current?.focus();
      }
    };
    document.addEventListener('pointerdown', onPointer);
    document.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('pointerdown', onPointer);
      document.removeEventListener('keydown', onKey);
    };
  }, [open]);

  if (!me.data) {
    return null;
  }
  const item = 'block w-full px-4 py-2.5 text-left text-note text-fg hover:bg-fg/5';
  return (
    <div ref={root} className="relative">
      <button ref={button} type="button" onClick={() => setOpen((o) => !o)} aria-expanded={open} aria-haspopup="menu"
        aria-label={`Account menu for ${me.data.fullName}`}
        className={`flex items-center gap-1.5 rounded-full p-0.5 ${onDark ? 'text-white' : 'text-fg'}`}>
        <span aria-hidden className="flex h-9 w-9 items-center justify-center rounded-full bg-[#e4e6eb] text-caption font-bold text-[#3a3d44]">
          {initials(me.data.fullName)}
        </span>
        <ChevronDownIcon size={16} className={`transition-transform ${open ? 'rotate-180' : ''}`} />
      </button>
      {open ? (
        <div role="menu" className="absolute right-0 top-12 z-50 w-64 overflow-hidden rounded-box border border-line bg-canvas py-1 shadow-2xl">
          <div className="border-b border-line px-4 py-3">
            <p className="truncate text-note font-semibold text-fg">{me.data.fullName}</p>
            <p className="truncate text-caption text-fg-subtle">{me.data.email}</p>
          </div>
          <Link role="menuitem" to="/me/profile" className={item} onClick={() => setOpen(false)}>Profile</Link>
          {me.data.role === 'STUDENT' ? (
            <Link role="menuitem" to="/me/privacy" className={item} onClick={() => setOpen(false)}>Privacy &amp; my data</Link>
          ) : null}
          <button role="menuitem" type="button" className={`${item} border-t border-line`} onClick={() => logout.mutate()}>
            Sign out
          </button>
        </div>
      ) : null}
    </div>
  );
}
