import { useCallback, useEffect, useRef, useState } from 'react';
import {
  DisconnectReason,
  Room,
  RoomEvent,
  Track,
  VideoQuality,
  type ConnectionQuality,
  type RemoteParticipant,
  type RemoteVideoTrack,
} from 'livekit-client';
import { ApiError } from '@/lib/api/client';
import { BACKOFF_MS } from '@/lib/live/publisher';
import { liveApi } from './model';

export interface Feed {
  camera?: RemoteVideoTrack;
  screen?: RemoteVideoTrack;
  quality: ConnectionQuality;
}

export type RoomStatus = 'connecting' | 'connected' | 'reconnecting' | 'unavailable';

/**
 * The proctor's hidden, subscribe-only view of the exam room (PRD LIV-2). Only the given attempts are subscribed;
 * the grid gets the low simulcast layer and the focused candidate the high one. LiveKit resumes short outages itself;
 * after a real disconnect this reconnects with backoff and a fresh token (LIV-6).
 */
export function useStaffRoom(examId: string, watched: string[], focus: string | null) {
  const [status, setStatus] = useState<RoomStatus>('connecting');
  const [feeds, setFeeds] = useState<Record<string, Feed>>({});
  const roomRef = useRef<Room | null>(null);
  const watchedRef = useRef(new Set(watched));
  const focusRef = useRef(focus);

  const reconcile = useCallback(() => {
    const room = roomRef.current;
    if (!room) {
      return;
    }
    const next: Record<string, Feed> = {};
    room.remoteParticipants.forEach((p: RemoteParticipant) => {
      const attemptId = p.identity.startsWith('c:') ? p.identity.slice(2) : null;
      const wanted = attemptId !== null && watchedRef.current.has(attemptId);
      const feed: Feed = { quality: p.connectionQuality };
      p.trackPublications.forEach((pub) => {
        if (pub.source !== Track.Source.Camera && pub.source !== Track.Source.ScreenShare) {
          return;
        }
        if (pub.isSubscribed !== wanted) {
          pub.setSubscribed(wanted);
        }
        if (wanted) {
          pub.setVideoQuality(focusRef.current === attemptId ? VideoQuality.HIGH : VideoQuality.LOW);
          const track = pub.videoTrack as RemoteVideoTrack | undefined;
          if (track) {
            feed[pub.source === Track.Source.Camera ? 'camera' : 'screen'] = track;
          }
        }
      });
      if (attemptId && wanted) {
        next[attemptId] = feed;
      }
    });
    setFeeds(next);
  }, []);

  useEffect(() => {
    watchedRef.current = new Set(watched);
    focusRef.current = focus;
    reconcile();
  }, [watched, focus, reconcile]);

  useEffect(() => {
    let stopped = false;
    let failures = 0;
    let retryTimer: ReturnType<typeof setTimeout> | undefined;

    const connect = async () => {
      if (stopped) {
        return;
      }
      setStatus(failures === 0 ? 'connecting' : 'reconnecting');
      const room = new Room({ adaptiveStream: false, dynacast: false, disconnectOnPageLeave: true });
      const events = [RoomEvent.ParticipantConnected, RoomEvent.ParticipantDisconnected, RoomEvent.TrackPublished,
        RoomEvent.TrackUnpublished, RoomEvent.TrackSubscribed, RoomEvent.TrackUnsubscribed,
        RoomEvent.ConnectionQualityChanged] as const;
      events.forEach((e) => room.on(e, reconcile));
      room.on(RoomEvent.Reconnecting, () => setStatus('reconnecting'));
      room.on(RoomEvent.Reconnected, () => setStatus('connected'));
      room.on(RoomEvent.Disconnected, (reason?: DisconnectReason) => {
        if (stopped || reason === DisconnectReason.CLIENT_INITIATED || roomRef.current !== room) {
          return;
        }
        roomRef.current = null;
        setFeeds({});
        retry();
      });
      try {
        const token = await liveApi.token(examId);
        await room.connect(token.url, token.token, { autoSubscribe: false });
        if (stopped) {
          await room.disconnect();
          return;
        }
        roomRef.current = room;
        failures = 0;
        setStatus('connected');
        reconcile();
      } catch (e) {
        await room.disconnect().catch(() => undefined);
        if (e instanceof ApiError && [403, 404, 503].includes(e.status)) {
          setStatus('unavailable');
          return;
        }
        retry();
      }
    };
    const retry = () => {
      if (stopped) {
        return;
      }
      setStatus('reconnecting');
      retryTimer = setTimeout(() => void connect(), BACKOFF_MS[Math.min(failures, BACKOFF_MS.length - 1)]);
      failures += 1;
    };

    void connect();
    return () => {
      stopped = true;
      clearTimeout(retryTimer);
      const room = roomRef.current;
      roomRef.current = null;
      void room?.disconnect();
    };
  }, [examId, reconcile]);

  return { status, feeds };
}
