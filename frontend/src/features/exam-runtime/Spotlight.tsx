import { useState, type ReactNode } from 'react';

/**
 * Cursor spotlight for MCQ and true/false items (PRD SPT-1..4): content is masked except a circle around the pointer.
 * The mask is visual only, so clicks still reach the whole option row (SPT-3). It is a UX deterrent, not a security
 * control (SPT-4), and the caller disables it for accessibility mode (SPT-2).
 */
export function Spotlight({ enabled, radius, children }: { enabled: boolean; radius: number; children: ReactNode }) {
  const [pointer, setPointer] = useState<{ x: number; y: number } | null>(null);
  if (!enabled) {
    return <>{children}</>;
  }
  const mask = pointer
    ? `radial-gradient(circle ${radius}px at ${pointer.x}px ${pointer.y}px, #000 98%, transparent 100%)`
    : 'linear-gradient(transparent, transparent)';
  return (
    <div
      className="relative h-full"
      onPointerMove={(e) => {
        const box = e.currentTarget.getBoundingClientRect();
        setPointer({ x: e.clientX - box.left, y: e.clientY - box.top });
      }}
      onPointerLeave={() => setPointer(null)}
    >
      <div style={{ maskImage: mask, WebkitMaskImage: mask }} className="h-full" data-testid="spotlight-mask">
        {children}
      </div>
      {pointer ? null : (
        <p className="pointer-events-none absolute inset-0 flex items-center justify-center text-body text-fg-subtle">
          Move the pointer over the question to read it
        </p>
      )}
    </div>
  );
}
