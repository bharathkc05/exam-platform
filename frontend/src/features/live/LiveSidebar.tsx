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
      <section className="rounded-md border border-slate-200 bg-white">
        <h2 className="border-b border-slate-200 px-4 py-2 text-sm font-semibold text-slate-900">
          Raised hands {hands.length ? <span className="ml-1 rounded-full bg-amber-500 px-2 text-xs text-white">{hands.length}</span> : null}
        </h2>
        <ul className="max-h-72 divide-y divide-slate-100 overflow-y-auto" aria-live="polite">
          {hands.map((h) => (
            <li key={h.id}>
              <button type="button" onClick={() => onOpen(h.attemptId)} className="block w-full px-4 py-2 text-left hover:bg-slate-50">
                <span className="block text-sm font-medium text-slate-900">{name(h.attemptId)}</span>
                <span className="block truncate text-xs text-slate-600">{h.body}</span>
                <span className="text-[11px] text-slate-400">{formatDateTime(h.at)}</span>
              </button>
            </li>
          ))}
          {hands.length === 0 ? <li className="px-4 py-3 text-sm text-slate-500">No raised hands.</li> : null}
        </ul>
      </section>
      <section className="rounded-md border border-slate-200 bg-white">
        <h2 className="border-b border-slate-200 px-4 py-2 text-sm font-semibold text-slate-900">Live alerts</h2>
        <ul className="max-h-96 divide-y divide-slate-100 overflow-y-auto" aria-live="polite">
          {alerts.map((a, i) => (
            <li key={`${a.attemptId}-${a.at}-${i}`}>
              <button type="button" onClick={() => onOpen(a.attemptId)} className="block w-full px-4 py-2 text-left hover:bg-slate-50">
                <span className="flex items-center gap-2 text-sm">
                  <span className={`h-2 w-2 shrink-0 rounded-full ${a.severity === 'CRITICAL' || a.severity === 'HIGH' ? 'bg-red-500' : a.type === 'AUTO_RESUMED' ? 'bg-sky-500' : 'bg-amber-400'}`} aria-hidden />
                  <span className="font-medium text-slate-900">{name(a.attemptId)}</span>
                </span>
                <span className="block text-xs text-slate-600">
                  {a.type === 'AUTO_RESUMED' ? 'Pause ran out; the test resumed by itself' : `${label(a.code ?? '')} · ${(a.severity ?? '').toLowerCase()}`}
                </span>
                <span className="text-[11px] text-slate-400">{formatDateTime(a.at)}</span>
              </button>
            </li>
          ))}
          {alerts.length === 0 ? <li className="px-4 py-3 text-sm text-slate-500">No alerts since you opened this page.</li> : null}
        </ul>
      </section>
    </aside>
  );
}
