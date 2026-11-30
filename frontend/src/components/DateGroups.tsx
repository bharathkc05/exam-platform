import { useState, type ReactNode } from 'react';
import { Collapsible } from '@/components/ui';

/**
 * Organises a list by calendar day (the viewer's time zone): today first and open, every other day as its own
 * collapsed section, newest first, so earlier items stay reachable without crowding the page. An optional last group
 * (e.g. "Archived") collects items taken out of the day view.
 */

export interface DayGroup<T> {
  key: string;
  label: string;
  items: T[];
}

/** `YYYY-MM-DD` in the viewer's time zone. */
export function dayKey(iso: string): string {
  const d = new Date(iso);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

export function dayLabel(key: string, todayKey: string, tomorrowKey: string, yesterdayKey: string): string {
  const [y, m, d] = key.split('-').map(Number);
  const date = new Date(y ?? 1970, (m ?? 1) - 1, d ?? 1);
  const pretty = date.toLocaleDateString([], { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' });
  if (key === todayKey) {
    return `Today · ${pretty}`;
  }
  if (key === tomorrowKey) {
    return `Tomorrow · ${pretty}`;
  }
  if (key === yesterdayKey) {
    return `Yesterday · ${pretty}`;
  }
  return pretty;
}

/** Groups items by day, newest day first; `now` is injectable for tests. */
export function groupByDay<T>(items: T[], dateOf: (item: T) => string, now = new Date()): DayGroup<T>[] {
  const shift = (days: number) => dayKey(new Date(now.getFullYear(), now.getMonth(), now.getDate() + days).toISOString());
  const today = dayKey(now.toISOString());
  const map = new Map<string, T[]>();
  for (const item of items) {
    const key = dayKey(dateOf(item));
    map.set(key, [...(map.get(key) ?? []), item]);
  }
  return [...map.entries()]
    .sort(([a], [b]) => (a < b ? 1 : a > b ? -1 : 0))
    .map(([key, list]) => ({ key, label: dayLabel(key, today, shift(1), shift(-1)), items: list }));
}

export function isTodayKey(key: string, now = new Date()): boolean {
  return key === dayKey(now.toISOString());
}

/**
 * One collapsible card per group; the groups in `openByDefault` start open. Each card shows the count and renders its
 * items with `render`.
 */
export function GroupedList<T>({ groups, render, openByDefault, empty }: {
  groups: DayGroup<T>[];
  render: (items: T[]) => ReactNode;
  openByDefault: (group: DayGroup<T>) => boolean;
  empty?: ReactNode;
}) {
  const [open, setOpen] = useState<Record<string, boolean>>({});
  if (groups.length === 0) {
    return <>{empty ?? null}</>;
  }
  return (
    <div className="space-y-3">
      {groups.map((group) => {
        const isOpen = open[group.key] ?? openByDefault(group);
        return (
          <Collapsible key={group.key} open={isOpen} onToggle={() => setOpen((o) => ({ ...o, [group.key]: !isOpen }))}
            title={<span className="text-body font-semibold text-fg">{group.label}</span>}
            after={<span className="rounded-full bg-raised px-2.5 py-0.5 text-caption text-fg-muted">{group.items.length}</span>}
            className="rounded-box border border-line bg-canvas"
            headerClassName="min-h-[56px] bg-surface px-[18px] py-3 text-fg">
            <div className="border-t border-line">{render(group.items)}</div>
          </Collapsible>
        );
      })}
    </div>
  );
}

/** A borderless table for inside a group card (the card draws the frame). */
export function GroupTable({ head, children }: { head: ReactNode[]; children: ReactNode }) {
  return (
    <div className="overflow-x-auto">
      <table className="min-w-full text-note">
        <thead className="table-head text-left">
          <tr className="border-b border-line">{head.map((h, i) => <th key={i} scope="col" className="px-[18px] py-3 font-normal">{h}</th>)}</tr>
        </thead>
        <tbody className="divide-y divide-line">{children}</tbody>
      </table>
    </div>
  );
}
