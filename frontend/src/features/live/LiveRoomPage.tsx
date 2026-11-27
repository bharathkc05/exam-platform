import { useQuery, useQueryClient } from '@tanstack/react-query';
import { ConnectionQuality, type RemoteVideoTrack } from 'livekit-client';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Link, useParams } from 'react-router';
import { PageHeading, WorkspaceShell } from '@/components/WorkspaceShell';
import { Alert, Button, INPUT, Spinner, Tag } from '@/components/ui';
import { useMe } from '@/features/auth/session';
import { subscribe } from '@/lib/ws/stomp';
import { formatDateTime } from '@/lib/time/serverClock';
import { LiveSidebar } from './LiveSidebar';
import { applyDelta, label, liveApi, sortTiles, unattended, type Alert as LiveAlert, type Delta, type Grid, type HandPush, type Message, type Staff, type Tile } from './model';
import { ActionBar } from './ProctorActions';
import { useStaffRoom, type Feed, type RoomStatus } from './useStaffRoom';

const BAND_TONE = { HIGH: 'red', MEDIUM: 'amber', LOW: 'neutral' } as const;
const QUALITY: Record<ConnectionQuality, { dot: string; text: string }> = {
  [ConnectionQuality.Excellent]: { dot: 'bg-emerald-400', text: 'excellent connection' },
  [ConnectionQuality.Good]: { dot: 'bg-emerald-400', text: 'good connection' },
  [ConnectionQuality.Poor]: { dot: 'bg-amber-400', text: 'poor connection' },
  [ConnectionQuality.Lost]: { dot: 'bg-red-500', text: 'connection lost' },
  [ConnectionQuality.Unknown]: { dot: 'bg-slate-400', text: 'connection unknown' },
};

/** PRD LIV-2/LIV-8: the proctor grid (low layers) with a focus view (high layers) on one candidate. */
export function LiveRoomPage() {
  const { examId = '' } = useParams();
  const client = useQueryClient();
  const me = useMe();
  const grid = useQuery({ queryKey: ['live', 'grid', examId], queryFn: () => liveApi.grid(examId), refetchInterval: 60_000 });
  const [focus, setFocus] = useState<string | null>(null);
  const [filter, setFilter] = useState('');

  useEffect(() => subscribe(`/topic/exams/${examId}/live`, (body) => {
    client.setQueryData<Grid>(['live', 'grid', examId], (g) => (g ? applyDelta(g, body as Delta) : g));
  }), [client, examId]);

  const hands = useQuery({ queryKey: ['live', 'hands', examId], queryFn: () => liveApi.hands(examId), refetchInterval: 60_000 });
  const [alerts, setAlerts] = useState<LiveAlert[]>([]);
  useEffect(() => subscribe(`/topic/exams/${examId}/hands`, (body) => {
    const push = body as HandPush;
    if (push.type === 'CLEARED') {
      client.setQueryData<Message[]>(['live', 'hands', examId], (list) => list?.filter((h) => h.id !== push.messageId));
    }
    void client.invalidateQueries({ queryKey: ['live', 'hands', examId] });
  }), [client, examId]);
  useEffect(() => subscribe(`/topic/exams/${examId}/alerts`, (body) => {
    const alert = body as LiveAlert;
    const mine = client.getQueryData<Grid>(['live', 'grid', examId])?.tiles.some((t) => t.attemptId === alert.attemptId);
    if (mine) {
      setAlerts((list) => [alert, ...list].slice(0, 50));
    }
  }), [client, examId]);

  const attemptKey = (grid.data?.tiles ?? []).map((t) => t.attemptId).filter(Boolean).join(',');
  const watched = useMemo(() => (attemptKey ? attemptKey.split(',') : []), [attemptKey]);
  const room = useStaffRoom(examId, watched, focus);

  if (grid.isPending) {
    return <WorkspaceShell><Spinner /></WorkspaceShell>;
  }
  if (!grid.data) {
    return <WorkspaceShell><Alert>This exam is not available for live monitoring.</Alert></WorkspaceShell>;
  }
  const g = grid.data;
  const q = filter.trim().toLowerCase();
  const tiles = sortTiles(g.tiles).filter((t) => !q || (t.name ?? '').toLowerCase().includes(q) || (t.externalId ?? '').toLowerCase().includes(q));
  const running = g.tiles.filter((t) => t.state === 'IN_PROGRESS' || t.state === 'PAUSED_BY_PROCTOR').length;
  const streaming = g.tiles.filter((t) => t.attemptId && room.feeds[t.attemptId]?.camera).length;
  const flagged = g.tiles.filter((t) => t.band !== 'LOW').length;
  const lonely = g.tiles.filter((t) => unattended(t, g.staff)).length;
  const focused = focus ? g.tiles.find((t) => t.attemptId === focus) ?? null : null;
  const isProctor = me.data?.role === 'PROCTOR';
  const myAttempts = new Set(g.tiles.map((t) => t.attemptId).filter(Boolean));
  const openHands = (hands.data ?? []).filter((h) => myAttempts.has(h.attemptId));
  const handOf = (attemptId: string | null) => openHands.find((h) => h.attemptId === attemptId) ?? null;

  return (
    <WorkspaceShell>
      <PageHeading crumb={<Link to="/live" className="hover:underline">Live monitoring</Link>} title={g.title}
        actions={<RoomBadge status={room.status} />} />
      <div className="mb-4 flex flex-wrap items-center gap-x-6 gap-y-2 text-sm text-slate-600">
        <span><strong className="text-slate-900">{running}</strong> in progress</span>
        <span><strong className="text-slate-900">{streaming}</strong> streaming</span>
        <span><strong className={flagged ? 'text-red-700' : 'text-slate-900'}>{flagged}</strong> flagged</span>
        {lonely > 0 ? <span className="font-medium text-amber-700">{lonely} unattended</span> : null}
        <span>Closes {formatDateTime(g.effectiveCloseAt)}</span>
        <input className={`${INPUT} ml-auto max-w-xs`} placeholder="Find a candidate" aria-label="Find a candidate"
          value={filter} onChange={(e) => setFilter(e.target.value)} />
      </div>
      {isProctor && g.tiles.length > g.recommendedPerProctor ? (
        <div className="mb-4"><Alert tone="warning">You are watching {g.tiles.length} candidates; up to {g.recommendedPerProctor} is recommended.</Alert></div>
      ) : null}
      {room.status === 'unavailable' ? <div className="mb-4"><Alert tone="warning">Live video is unavailable right now. States and flags still update.</Alert></div> : null}
      {g.tiles.length === 0 ? <Alert tone="info">No candidates are assigned to you in this exam.</Alert> : null}
      <div className="grid gap-6 xl:grid-cols-[1fr_18rem]">
        <ul className="grid content-start gap-4 sm:grid-cols-2 lg:grid-cols-3" aria-label="Candidates">
          {tiles.map((t) => (
            <li key={t.candidateId}>
              <CandidateTile tile={t} feed={t.attemptId ? room.feeds[t.attemptId] : undefined} staff={g.staff}
                handRaised={Boolean(handOf(t.attemptId))} onFocus={t.attemptId ? () => setFocus(t.attemptId) : undefined} />
            </li>
          ))}
        </ul>
        <LiveSidebar hands={openHands} alerts={alerts} tiles={g.tiles} onOpen={setFocus} />
      </div>
      {focused ? (
        <FocusView tile={focused} feed={focus ? room.feeds[focus] : undefined} staff={g.staff} onClose={() => setFocus(null)}
          hand={handOf(focused.attemptId)}
          onDismissHand={(id) => void liveApi.dismissHand(id).then(() => client.invalidateQueries({ queryKey: ['live', 'hands', examId] }))} />
      ) : null}
    </WorkspaceShell>
  );
}

function RoomBadge({ status }: { status: RoomStatus }) {
  const [tone, text] = status === 'connected' ? ['green', 'Video connected'] as const
    : status === 'unavailable' ? ['red', 'Video unavailable'] as const : ['amber', status === 'connecting' ? 'Connecting video…' : 'Reconnecting video…'] as const;
  return <span role="status" aria-live="polite"><Tag tone={tone}>{text}</Tag></span>;
}

function TrackVideo({ track, label: aria, className, videoRef }: {
  track?: RemoteVideoTrack; label: string; className: string; videoRef?: (el: HTMLVideoElement | null) => void;
}) {
  const ref = useRef<HTMLVideoElement | null>(null);
  const setRef = useCallback((el: HTMLVideoElement | null) => {
    ref.current = el;
    videoRef?.(el);
  }, [videoRef]);
  useEffect(() => {
    const el = ref.current;
    if (!track || !el) {
      return undefined;
    }
    track.attach(el);
    return () => {
      track.detach(el);
    };
  }, [track]);
  if (!track) {
    return null;
  }
  return <video ref={setRef} className={className} autoPlay muted playsInline aria-label={aria} />;
}

function StateTag({ state }: { state: string }) {
  const tone = state === 'IN_PROGRESS' ? 'green' : state === 'PAUSED_BY_PROCTOR' || state === 'TERMINATED' ? 'amber' : 'neutral';
  return <Tag tone={tone}>{state === 'PAUSED_BY_PROCTOR' ? 'paused' : label(state)}</Tag>;
}

function ago(iso: string | null): string {
  if (!iso) {
    return '';
  }
  const minutes = Math.max(0, Math.round((Date.now() - new Date(iso).getTime()) / 60_000));
  return minutes < 1 ? 'just now' : `${minutes} min ago`;
}

function Placeholder({ tile, feed }: { tile: Tile; feed?: Feed }) {
  const text = !tile.attemptId ? 'Not started'
    : tile.state !== 'IN_PROGRESS' && tile.state !== 'PAUSED_BY_PROCTOR' ? label(tile.state)
      : tile.connected === false ? 'Not connected' : feed ? 'No camera' : 'Waiting for video…';
  return <span className="text-sm text-slate-400">{text}</span>;
}

function CandidateTile({ tile, feed, staff, handRaised, onFocus }: {
  tile: Tile; feed?: Feed; staff: Staff[]; handRaised: boolean; onFocus?: () => void;
}) {
  const quality = QUALITY[feed?.quality ?? ConnectionQuality.Unknown];
  const alone = unattended(tile, staff);
  const name = tile.name ?? 'Candidate';
  return (
    <button type="button" onClick={onFocus} disabled={!onFocus} aria-label={`${name}: ${label(tile.state)}, ${tile.band.toLowerCase()} risk. Open focus view`}
      className={`block w-full overflow-hidden rounded-md border bg-white text-left shadow-sm transition hover:shadow-md disabled:cursor-default
        ${tile.band === 'HIGH' ? 'border-red-400' : alone ? 'border-amber-400' : 'border-slate-200'}`}>
      <div className="relative flex aspect-video items-center justify-center bg-slate-900">
        {feed?.camera ? <TrackVideo track={feed.camera} label={`${name} webcam`} className="h-full w-full object-cover" /> : <Placeholder tile={tile} feed={feed} />}
        {feed?.screen ? (
          <div className="absolute bottom-2 right-2 w-1/3 overflow-hidden rounded border border-slate-600 bg-black">
            <TrackVideo track={feed.screen} label={`${name} screen`} className="aspect-video w-full object-contain" />
          </div>
        ) : null}
        <span className="absolute left-2 top-2 flex gap-1">
          <StateTag state={tile.state} />
          {handRaised ? <span className="rounded bg-amber-500 px-1.5 text-xs font-semibold text-white">Hand raised</span> : null}
        </span>
        <span className="absolute right-2 top-2 flex items-center gap-1 rounded bg-black/60 px-1.5 py-0.5 text-[11px] text-white" title={quality.text}>
          <span className={`h-2 w-2 rounded-full ${quality.dot}`} aria-hidden /><span className="sr-only">{quality.text}</span>
          {tile.attemptId && tile.connected && !tile.screen ? 'no screen' : null}
        </span>
      </div>
      <div className="space-y-1 px-3 py-2">
        <div className="flex items-center justify-between gap-2">
          <span className="truncate font-semibold text-slate-900">{name}</span>
          <Tag tone={BAND_TONE[tile.band]}>{tile.band.toLowerCase()}</Tag>
        </div>
        <p className="truncate text-xs text-slate-500">
          {tile.externalId ?? '—'}
          {tile.lastFlagCode ? <> · <span className="text-slate-700">{label(tile.lastFlagCode)}</span> {ago(tile.lastFlagAt)}</> : null}
        </p>
        {alone ? <p className="text-xs font-medium text-amber-700">Unattended: no assigned proctor is online</p> : null}
      </div>
    </button>
  );
}

/** Focus view: high layers of webcam and screen for one candidate (LIV-2). Escape closes it. */
function FocusView({ tile, feed, staff, onClose, hand, onDismissHand }: {
  tile: Tile; feed?: Feed; staff: Staff[]; onClose: () => void; hand: Message | null; onDismissHand: (id: string) => void;
}) {
  const [webcam, setWebcam] = useState<HTMLVideoElement | null>(null);
  const [screen, setScreen] = useState<HTMLVideoElement | null>(null);
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        onClose();
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);
  const name = tile.name ?? 'Candidate';
  const proctors = staff.filter((s) => tile.proctorIds.includes(s.userId));
  return (
    <div className="fixed inset-0 z-50 flex flex-col bg-slate-950/95 p-4 text-white" role="dialog" aria-modal="true" aria-label={`Focus view: ${name}`}>
      <div className="mb-3 flex flex-wrap items-center gap-3">
        <h2 className="text-lg font-semibold">{name}</h2>
        <span className="text-sm text-slate-400">{tile.externalId}</span>
        <StateTag state={tile.state} />
        <Tag tone={BAND_TONE[tile.band]}>{tile.band.toLowerCase()} risk{tile.score !== null ? ` · ${tile.score}` : ''}</Tag>
        {tile.lastFlagCode ? <span className="text-sm text-slate-300">Last flag: {label(tile.lastFlagCode)} {ago(tile.lastFlagAt)}</span> : null}
        <span className="ml-auto" />
        <Button variant="secondary" onClick={onClose}>Back to grid</Button>
      </div>
      <div className="grid min-h-0 flex-1 gap-4 lg:grid-cols-[2fr_1fr]">
        <section className="flex min-h-0 items-center justify-center rounded bg-black" aria-label="Screen">
          {feed?.screen ? <TrackVideo track={feed.screen} label={`${name} screen`} className="max-h-full w-full object-contain" videoRef={setScreen} />
            : <span className="text-slate-500">No screen feed</span>}
        </section>
        <div className="flex min-h-0 flex-col gap-4">
          <section className="flex aspect-video items-center justify-center rounded bg-black" aria-label="Webcam">
            {feed?.camera ? <TrackVideo track={feed.camera} label={`${name} webcam`} className="h-full w-full object-cover" videoRef={setWebcam} />
              : <span className="text-slate-500">No webcam feed</span>}
          </section>
          <dl className="space-y-2 rounded bg-slate-900 p-4 text-sm">
            <div className="flex justify-between"><dt className="text-slate-400">Connection</dt><dd>{QUALITY[feed?.quality ?? ConnectionQuality.Unknown].text}</dd></div>
            <div className="flex justify-between"><dt className="text-slate-400">Webcam / screen</dt><dd>{tile.camera ? 'on' : 'off'} / {tile.screen ? 'on' : 'off'}</dd></div>
            <div className="flex justify-between"><dt className="text-slate-400">Proctors</dt>
              <dd className="text-right">{proctors.map((p) => `${p.name ?? 'Proctor'}${p.online ? '' : ' (offline)'}`).join(', ') || '—'}</dd></div>
          </dl>
          <ActionBar tile={tile} videos={{ webcam, screen }} hand={hand ? { id: hand.id, body: hand.body } : null}
            onDismissHand={() => hand && onDismissHand(hand.id)} />
          <p className="text-xs text-slate-400">Live video is not recorded (PRD LIV-7); Capture now stores still frames as evidence.</p>
        </div>
      </div>
    </div>
  );
}
