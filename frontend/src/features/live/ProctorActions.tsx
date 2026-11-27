import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Alert, Button, Field, INPUT, Modal } from '@/components/ui';
import { ApiError } from '@/lib/api/client';
import { formatDateTime } from '@/lib/time/serverClock';
import { grabFrame, label, liveApi, uploadToStorage, type Tile } from './model';

/** PRD LIV-3 proctor actions. Each dialog keeps one Idempotency-Key, so a double click or retry acts once (AD-8). */
export type Action = 'warn' | 'message' | 'note' | 'pause' | 'resume' | 'extend' | 'terminate';

const ACTIONS: Record<Action, { title: string; field: string; confirm: string; danger?: boolean; hint?: string }> = {
  warn: { title: 'Warn candidate', field: 'Warning shown to the candidate', confirm: 'Send warning',
    hint: 'The candidate must acknowledge it. It is recorded as a PROCTOR_WARNING flag.' },
  message: { title: 'Message candidate', field: 'Message', confirm: 'Send message', hint: 'Not recorded as a flag.' },
  note: { title: 'Add note', field: 'Note for the review case', confirm: 'Add note', hint: 'Visible to reviewers only.' },
  pause: { title: 'Pause test', field: 'Reason', confirm: 'Pause',
    hint: 'Content is hidden and the timer freezes. It resumes by itself after the exam’s maximum pause.' },
  resume: { title: 'Resume test', field: 'Reason', confirm: 'Resume', hint: 'The paused time is added to the deadline.' },
  extend: { title: 'Extend time', field: 'Reason', confirm: 'Extend' },
  terminate: { title: 'Terminate attempt', field: 'Reason (required, kept in the audit trail)', confirm: 'Terminate attempt', danger: true,
    hint: 'The attempt ends now and a review case opens. This cannot be undone.' },
};

const MAX_TEXT: Record<Action, number> = { warn: 500, message: 500, note: 4_000, pause: 1_000, resume: 1_000, extend: 1_000, terminate: 1_000 };

export function ActionDialog({ action, tile, onClose, onDone }: {
  action: Action; tile: Tile; onClose: () => void; onDone: (text: string) => void;
}) {
  const spec = ACTIONS[action];
  const [text, setText] = useState('');
  const [minutes, setMinutes] = useState(10);
  const [key] = useState(() => crypto.randomUUID());
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const attemptId = tile.attemptId ?? '';
  const run = async () => {
    setBusy(true);
    setError(null);
    const value = text.trim();
    try {
      switch (action) {
        case 'warn': await liveApi.warn(attemptId, value, key); break;
        case 'message': await liveApi.message(attemptId, value, key); break;
        case 'note': await liveApi.note(attemptId, value, key); break;
        case 'pause': await liveApi.pause(attemptId, value, key); break;
        case 'resume': await liveApi.resume(attemptId, value, key); break;
        case 'extend': await liveApi.extend(attemptId, minutes, value, key); break;
        case 'terminate': await liveApi.terminate(attemptId, value, key); break;
      }
      onDone(value);
      onClose();
    } catch (e) {
      // LIV-3: a concurrent conflicting action answers 409 with the current state.
      setError(e instanceof ApiError
        ? (e.currentState ? `${e.message} (now ${label(e.currentState)})` : e.message)
        : 'The action failed. Try again.');
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal title={`${spec.title}: ${tile.name ?? 'candidate'}`} onClose={onClose}
      actions={<>
        <Button variant="secondary" onClick={onClose}>Cancel</Button>
        <Button variant={spec.danger ? 'danger' : 'primary'} disabled={busy || !text.trim()} onClick={() => void run()}>{spec.confirm}</Button>
      </>}>
      <div className="space-y-4">
        {action === 'extend' ? (
          <Field label="Minutes to add">
            <input type="number" min={1} max={240} className={INPUT} value={minutes} onChange={(e) => setMinutes(Number(e.target.value))} />
          </Field>
        ) : null}
        <Field label={spec.field} hint={spec.hint}>
          <textarea className={INPUT} rows={3} maxLength={MAX_TEXT[action]} value={text} onChange={(e) => setText(e.target.value)} />
        </Field>
        {error ? <Alert>{error}</Alert> : null}
      </div>
    </Modal>
  );
}

/** The focus-view action bar (LIV-3) with Capture now (LIV-7) and the attempt's evidence list. */
export function ActionBar({ tile, videos, hand, onDismissHand }: {
  tile: Tile;
  videos: { webcam: HTMLVideoElement | null; screen: HTMLVideoElement | null };
  hand: { id: string; body: string } | null;
  onDismissHand: () => void;
}) {
  const client = useQueryClient();
  const [open, setOpen] = useState<Action | null>(null);
  const [notice, setNotice] = useState<{ tone: 'success' | 'error'; text: string } | null>(null);
  const [capturing, setCapturing] = useState(false);
  const attemptId = tile.attemptId ?? '';
  const evidence = useQuery({ queryKey: ['live', 'evidence', attemptId], queryFn: () => liveApi.evidence(attemptId), enabled: Boolean(attemptId) });
  const running = tile.state === 'IN_PROGRESS';
  const paused = tile.state === 'PAUSED_BY_PROCTOR';
  const active = running || paused;

  const capture = async () => {
    setCapturing(true);
    setNotice(null);
    try {
      const frames = (await Promise.all((['webcam', 'screen'] as const).map(async (feed) => {
        const video = videos[feed];
        const blob = video ? await grabFrame(video) : null;
        return blob ? { feed, blob } : null;
      }))).filter((f): f is { feed: 'webcam' | 'screen'; blob: Blob } => f !== null);
      if (frames.length === 0) {
        setNotice({ tone: 'error', text: 'No video to capture yet.' });
        return;
      }
      const uploads = await liveApi.capture(attemptId, frames.map((f) => f.feed));
      await Promise.all(uploads.map((u) => {
        const frame = frames.find((f) => f.feed === u.feed);
        return frame ? uploadToStorage(u, frame.blob) : Promise.resolve();
      }));
      await liveApi.register(attemptId, uploads.map((u) => u.key));
      await client.invalidateQueries({ queryKey: ['live', 'evidence', attemptId] });
      setNotice({ tone: 'success', text: `Captured ${frames.map((f) => f.feed).join(' and ')}.` });
    } catch (e) {
      setNotice({ tone: 'error', text: e instanceof ApiError ? e.message : 'Capture failed. Try again.' });
    } finally {
      setCapturing(false);
    }
  };

  const view = async (id: string) => {
    try {
      const { url } = await liveApi.evidenceUrl(id);
      window.open(url, '_blank', 'noopener,noreferrer');
    } catch (e) {
      setNotice({ tone: 'error', text: e instanceof ApiError ? e.message : 'Could not open the image.' });
    }
  };

  return (
    <div className="space-y-3">
      {hand ? (
        <div className="rounded border border-amber-400 bg-amber-950/40 p-3 text-sm">
          <p className="font-semibold text-amber-200">Hand raised</p>
          <p className="mb-2 whitespace-pre-wrap text-amber-50">{hand.body}</p>
          <div className="flex gap-2">
            <Button onClick={() => setOpen('message')}>Reply</Button>
            <Button variant="secondary" onClick={onDismissHand}>Dismiss</Button>
          </div>
        </div>
      ) : null}
      <div className="flex flex-wrap gap-2" role="toolbar" aria-label="Proctor actions">
        <Button variant="secondary" disabled={!running} onClick={() => setOpen('warn')}>Warn</Button>
        <Button variant="secondary" disabled={!active} onClick={() => setOpen('message')}>Message</Button>
        {paused
          ? <Button variant="secondary" onClick={() => setOpen('resume')}>Resume</Button>
          : <Button variant="secondary" disabled={!running} onClick={() => setOpen('pause')}>Pause</Button>}
        <Button variant="secondary" disabled={!active} onClick={() => setOpen('extend')}>Extend time</Button>
        <Button variant="secondary" disabled={!tile.attemptId} onClick={() => setOpen('note')}>Add note</Button>
        <Button variant="secondary" disabled={!active || capturing} onClick={() => void capture()}>{capturing ? 'Capturing…' : 'Capture now'}</Button>
        <Button variant="danger" disabled={!active} onClick={() => setOpen('terminate')}>Terminate</Button>
      </div>
      {notice ? <Alert tone={notice.tone}>{notice.text}</Alert> : null}
      <div className="rounded bg-slate-900 p-3 text-sm">
        <p className="mb-2 font-semibold text-slate-200">Evidence ({evidence.data?.length ?? 0})</p>
        <ul className="max-h-32 space-y-1 overflow-y-auto">
          {(evidence.data ?? []).map((e) => (
            <li key={e.id} className="flex items-center justify-between gap-2 text-slate-300">
              <span>{e.feed} · {formatDateTime(e.uploadedAt)}</span>
              <button type="button" className="text-emerald-400 hover:underline" onClick={() => void view(e.id)}>View</button>
            </li>
          ))}
          {evidence.data?.length === 0 ? <li className="text-slate-500">None yet.</li> : null}
        </ul>
      </div>
      {open ? (
        <ActionDialog action={open} tile={tile} onClose={() => setOpen(null)}
          onDone={() => setNotice({ tone: 'success', text: `${ACTIONS[open].title} done.` })} />
      ) : null}
    </div>
  );
}
