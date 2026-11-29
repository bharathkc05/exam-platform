import { formatDateTime } from '@/lib/time/serverClock';
import { label, type Alert, type Message, type Tile } from './model';

/** Raised hands (LIV-5) and live alerts (LIV-2, LIV-4) for the candidates on this proctor's grid. */
export function LiveSidebar({ hands, alerts, tiles, onOpen }: {
  hands: Message[];
  alerts: Alert[];
  tiles: Tile[];
  onOpen: (attemptId: string) => void;
}) {
  const name = (attemptId: string) => tiles.find((t) => t.attemptId === attemptId)?.name ?? 'Candidate';
  return (
    <aside className="space-y-4" aria-label="Hands and alerts">
      <section className="rounded-md border border-line bg-surface">
        <h2 className="border-b border-line px-4 py-2 text-sm font-semibold text-fg">
          Raised hands {hands.length ? <span className="ml-1 rounded-full bg-warning px-2 text-xs font-semibold text-[#0b0c0e]">{hands.length}</span> : null}
        </h2>
        <ul className="max-h-72 divide-y divide-line overflow-y-auto" aria-live="polite">
          {hands.map((h) => (
            <li key={h.id}>
              <button type="button" onClick={() => onOpen(h.attemptId)} className="block w-full px-4 py-2 text-left hover:bg-fg/5">
                <span className="block text-sm font-medium text-fg">{name(h.attemptId)}</span>
                <span className="block truncate text-xs text-fg-muted">{h.body}</span>
                <span className="text-[11px] text-fg-subtle">{formatDateTime(h.at)}</span>
              </button>
            </li>
          ))}
          {hands.length === 0 ? <li className="px-4 py-3 text-sm text-fg-subtle">No raised hands.</li> : null}
        </ul>
      </section>
      <section className="rounded-md border border-line bg-surface">
        <h2 className="border-b border-line px-4 py-2 text-sm font-semibold text-fg">Live alerts</h2>
        <ul className="max-h-96 divide-y divide-line overflow-y-auto" aria-live="polite">
          {alerts.map((a, i) => (
            <li key={`${a.attemptId}-${a.at}-${i}`}>
              <button type="button" onClick={() => onOpen(a.attemptId)} className="block w-full px-4 py-2 text-left hover:bg-fg/5">
                <span className="flex items-center gap-2 text-sm">
                  <span className={`h-2 w-2 shrink-0 rounded-full ${a.severity === 'CRITICAL' || a.severity === 'HIGH' ? 'bg-danger' : a.type === 'AUTO_RESUMED' ? 'bg-info' : 'bg-warning'}`} aria-hidden />
                  <span className="font-medium text-fg">{name(a.attemptId)}</span>
                </span>
                <span className="block text-xs text-fg-muted">
                  {a.type === 'AUTO_RESUMED' ? 'Pause ran out; the test resumed by itself' : `${label(a.code ?? '')} · ${(a.severity ?? '').toLowerCase()}`}
                </span>
                <span className="text-[11px] text-fg-subtle">{formatDateTime(a.at)}</span>
              </button>
            </li>
          ))}
          {alerts.length === 0 ? <li className="px-4 py-3 text-sm text-fg-subtle">No alerts since you opened this page.</li> : null}
        </ul>
      </section>
    </aside>
  );
}
