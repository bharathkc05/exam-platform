// One simulated candidate (PRD F1, SAV-1, ATT-4, NFR-2). Every acknowledged save is remembered so the run can prove
// that no acknowledged answer was lost (NFR-3, P1 acceptance 14).
import { check, sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';
import { setInterval, clearInterval } from 'k6/timers';
import { WebSocket } from 'k6/websockets';
import { BASE, CHROME, ORIGIN, cookieHeader, get, goodCheck, json, login, post, put, refresh, withRetry } from './client.js';

export const lostAckedSaves = new Counter('lost_acked_saves');
export const saveErrors = new Counter('save_errors');
export const startErrors = new Counter('start_errors');
export const proctorPush = new Trend('proctor_push_ms', true);
export const proctorPushSamples = new Counter('proctor_push_samples');
export const heartbeatAcks = new Counter('heartbeat_acks');
export const reconnects = new Counter('ws_reconnects');

/** Candidates arrive over the pre-exam window instead of all in the same second. */
const LOGIN_SPREAD_MS = Number(__ENV.LOGIN_SPREAD_SECONDS || 300) * 1000;
/** Like the browser (SESSION_REFRESH_MS): renew the 15-minute access token every 10 minutes and re-handshake. */
const SESSION_REFRESH_MS = 10 * 60_000;

/** Signs in, finds the attempt and passes the System Check. @returns attemptId or null */
export function prepare(student, examId) {
  sleep((Math.random() * LOGIN_SPREAD_MS) / 1000);
  const res = login(student.email, student.password);
  if (!check(res, { 'login ok': (r) => r.status === 200 })) {
    return null;
  }
  const exams = json(get('/api/me/exams', { name: '/api/me/exams' })) || [];
  const mine = exams.find((e) => e.examId === examId);
  if (!mine || !mine.attemptId) {
    return null;
  }
  const checked = withRetry(() => post(`/api/attempts/${mine.attemptId}/system-check`, goodCheck(), { name: 'system-check' }));
  check(checked, { 'system check passed': (r) => r.status === 200 && json(r) && json(r).passed === true });
  return mine.attemptId;
}

/** PRD F1: Start, then the first section. @returns the section items or null */
export function start(attemptId) {
  const started = post(`/api/attempts/${attemptId}/start`, {}, { name: 'start' });
  if (!check(started, { 'start ok': (r) => r.status === 200 })) {
    startErrors.add(1);
    return null;
  }
  const section = get(`/api/attempts/${attemptId}/sections/1`, { name: 'section' });
  check(section, { 'section ok': (r) => r.status === 200 });
  const body = json(section);
  return body ? body.items : null;
}

function payloadFor(item, seq) {
  if (item.type === 'TRUE_FALSE') {
    return { kind: 'TRUE_FALSE', value: seq % 2 === 0 };
  }
  const options = item.options || [];
  return { kind: 'CHOICE', optionIds: options.length ? [options[seq % options.length].id] : [] };
}

/** One autosave; remembers the acknowledged clientSeq per item. */
export function save(attemptId, item, seq, acked) {
  const res = put(`/api/attempts/${attemptId}/answers/${encodeURIComponent(item.itemKey)}`,
    { clientSeq: seq, payload: payloadFor(item, seq) }, { name: 'save' });
  if (res.status === 200) {
    const ack = json(res);
    if (ack && ack.ackedSeq >= (acked[item.itemKey] || 0)) {
      acked[item.itemKey] = ack.ackedSeq;
    }
  } else {
    saveErrors.add(1, { status: String(res.status) });
  }
  return res;
}

/** NFR-3: every acknowledged save is on the server with at least the acknowledged clientSeq. */
export function verify(attemptId, acked) {
  const state = json(get(`/api/attempts/${attemptId}/state`, { name: 'state' }));
  if (!state) {
    lostAckedSaves.add(Object.keys(acked).length);
    return;
  }
  const server = {};
  (state.answers || []).forEach((a) => { server[a.itemKey] = a.clientSeq; });
  Object.keys(acked).forEach((key) => {
    if (!(server[key] >= acked[key])) {
      lostAckedSaves.add(1);
    }
  });
}

function frame(command, headers, body) {
  const lines = [command];
  Object.keys(headers).forEach((k) => lines.push(`${k}:${headers[k]}`));
  return `${lines.join('\n')}\n\n${body || ''}\u0000`;
}

/**
 * Keeps a STOMP session like the browser: heartbeat every 15 s (ATT-4) and attempt-event pushes. Saves every
 * SAVE_EVERY_MS until endAt, then calls onDone(acked) once. The work runs on k6's event loop, so the caller must
 * not use the result synchronously. Proctor pushes (TIME_UPDATED) are timed from the server's event time
 * (NFR-2 ≤ 2 s).
 */
export function steadyState(attemptId, items, endAt, saveEveryMs, onDone) {
  const acked = {};
  let seq = 0;
  let beat = 0;
  let socket = null;
  let connected = false;
  let done = false;
  const wsUrl = `${BASE.replace(/^http/, 'ws')}/ws`;
  const timers = [];
  // A failed frame or request must never end the candidate early (that would skip the final check).
  const safe = (fn) => () => {
    try {
      fn();
    } catch (e) {
      // the next tick retries
    }
  };
  const stop = () => {
    if (done) {
      return;
    }
    done = true;
    timers.forEach((t) => clearInterval(t));
    try {
      if (socket) {
        socket.close();
      }
    } catch (e) {
      // already closed
    }
    onDone(acked);
  };
  const open = () => {
    connected = false;
    const ws = new WebSocket(wsUrl, null, { headers: { Cookie: cookieHeader(), Origin: ORIGIN, 'User-Agent': CHROME } });
    socket = ws;
    ws.onopen = () => ws.send(frame('CONNECT', { 'accept-version': '1.2', host: 'exam.localhost', 'heart-beat': '0,0' }));
    ws.onerror = () => {};
    ws.onmessage = (event) => onFrame(String(event.data), ws);
  };
  // Like the browser's STOMP client: reconnect after an unexpected close.
  timers.push(setInterval(safe(() => {
    if (!done && socket && socket.readyState === 3) {
      reconnects.add(1);
      open();
    }
  }), 2_000));
  // Like keepSessionFresh(): renew the session, then re-handshake so the socket carries the new token.
  timers.push(setInterval(safe(() => {
    if (refresh().status === 204 && socket) {
      const old = socket;
      open();
      old.close();
    }
  }), SESSION_REFRESH_MS));
  timers.push(setInterval(safe(() => {
    if (socket && connected && socket.readyState === 1) {
      beat += 1;
      socket.send(frame('SEND', { destination: `/app/attempts/${attemptId}/heartbeat`, 'content-type': 'application/json' },
        JSON.stringify({ clientInstanceId: `k6-${__VU}`, seq: beat, clientTime: Date.now(), fullscreen: true, visible: true, isExtended: false })));
    }
  }), 15_000));

  const onFrame = (data, ws) => {
    if (data.startsWith('CONNECTED')) {
      ws.send(frame('SUBSCRIBE', { id: 'events', destination: '/user/queue/attempt-events' }));
      ws.send(frame('SUBSCRIBE', { id: 'acks', destination: '/user/queue/heartbeat-ack' }));
      if (socket === ws) {
        connected = true;
      }
    } else if (data.startsWith('MESSAGE')) {
      const body = data.slice(data.indexOf('\n\n') + 2).replace(/\u0000$/, '');
      if (data.includes('destination:/user/queue/heartbeat-ack')) {
        heartbeatAcks.add(1);
      } else {
        try {
          const push = JSON.parse(body);
          if (push.type === 'TIME_UPDATED' && push.at) {
            proctorPush.add(Date.now() - Date.parse(push.at));
            proctorPushSamples.add(1);
          }
        } catch (e) {
          // not JSON
        }
      }
    }
  };
  refresh();
  open();

  timers.push(setInterval(safe(() => {
    if (Date.now() >= endAt) {
      stop();
      return;
    }
    seq += 1;
    if (save(attemptId, items[seq % items.length], seq, acked).status === 401) {
      refresh();
    }
  }), saveEveryMs));

  // A safety stop in case the socket never opened.
  timers.push(setInterval(() => { if (Date.now() >= endAt + 30_000) { stop(); } }, 5_000));
}

export function sleepUntil(epochMs) {
  const wait = (epochMs - Date.now()) / 1000;
  if (wait > 0) {
    sleep(wait);
  }
}
