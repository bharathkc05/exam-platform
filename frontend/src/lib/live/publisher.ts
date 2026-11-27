/**
 * Candidate side of live proctoring (PRD LIV-1, LIV-6): publishes the webcam and screen streams acquired in the System
 * Check to the exam room on the SFU. Streaming is best-effort: failures never block or pause the exam, the client
 * reconnects with backoff and a fresh token, and swapped tracks (e.g. a re-shared screen) are re-published.
 */

export interface JoinToken {
  url: string;
  token: string;
  room: string;
  identity: string;
  expiresAt: string;
}

export type Feed = 'camera' | 'screen';

/** The SFU operations the publisher needs; {@link createLiveKitRoom} adapts livekit-client to it. */
export interface PublisherRoom {
  connect(url: string, token: string): Promise<void>;
  disconnect(): Promise<void>;
  publish(feed: Feed, track: MediaStreamTrack): Promise<void>;
  unpublish(feed: Feed): Promise<void>;
  /** Called when the SFU connection is lost for good (after LiveKit's own resume attempts). */
  onDisconnected(listener: (clientInitiated: boolean) => void): void;
}

export type LiveStatus = 'connecting' | 'live' | 'reconnecting' | 'off';

export interface PublisherDeps {
  token: () => Promise<JoinToken>;
  streams: () => { camera: MediaStream | null; screen: MediaStream | null };
  createRoom: () => PublisherRoom;
  onStatus?: (status: LiveStatus) => void;
  /** Errors after which retrying is pointless (attempt ended, exam not live). */
  isPermanent?: (error: unknown) => boolean;
  syncIntervalMs?: number;
}

/** LIV-6 reconnect delays; the last one repeats. */
export const BACKOFF_MS = [1_000, 2_000, 4_000, 8_000, 15_000, 30_000];

export class LivePublisher {
  private room: PublisherRoom | null = null;
  private published: Partial<Record<Feed, string>> = {};
  private syncTimer: ReturnType<typeof setInterval> | null = null;
  private retryTimer: ReturnType<typeof setTimeout> | null = null;
  private failures = 0;
  private stopped = false;
  private syncing = false;

  constructor(private readonly deps: PublisherDeps) {}

  start(): void {
    this.stopped = false;
    void this.connect();
    this.syncTimer = setInterval(() => void this.sync(), this.deps.syncIntervalMs ?? 2_000);
  }

  async stop(): Promise<void> {
    this.stopped = true;
    if (this.syncTimer) {
      clearInterval(this.syncTimer);
    }
    if (this.retryTimer) {
      clearTimeout(this.retryTimer);
    }
    const room = this.room;
    this.room = null;
    this.published = {};
    this.deps.onStatus?.('off');
    await room?.disconnect();
  }

  private async connect(): Promise<void> {
    if (this.stopped) {
      return;
    }
    this.deps.onStatus?.(this.failures === 0 ? 'connecting' : 'reconnecting');
    let room: PublisherRoom | null = null;
    try {
      const token = await this.deps.token();
      room = this.deps.createRoom();
      const thisRoom = room;
      room.onDisconnected((clientInitiated) => {
        if (!clientInitiated && this.room === thisRoom) {
          this.room = null;
          this.retry();
        }
      });
      await room.connect(token.url, token.token);
      if (this.stopped) {
        await room.disconnect();
        return;
      }
      this.room = room;
      this.published = {};
      this.failures = 0;
      this.deps.onStatus?.('live');
      await this.sync();
    } catch (error) {
      await room?.disconnect().catch(() => undefined);
      if (this.deps.isPermanent?.(error)) {
        await this.stop();
        return;
      }
      this.retry();
    }
  }

  private retry(): void {
    if (this.stopped) {
      return;
    }
    this.deps.onStatus?.('reconnecting');
    const delay = BACKOFF_MS[Math.min(this.failures, BACKOFF_MS.length - 1)];
    this.failures += 1;
    this.retryTimer = setTimeout(() => void this.connect(), delay);
  }

  /** Publishes the current live tracks; replaces a feed whose source track changed. */
  async sync(): Promise<void> {
    const room = this.room;
    if (!room || this.syncing) {
      return;
    }
    this.syncing = true;
    try {
      const streams = this.deps.streams();
      for (const feed of ['camera', 'screen'] as const) {
        const track = liveVideoTrack(feed === 'camera' ? streams.camera : streams.screen);
        if (this.published[feed] === track?.id) {
          continue;
        }
        if (this.published[feed]) {
          await room.unpublish(feed);
          this.published[feed] = undefined;
        }
        if (track) {
          await room.publish(feed, track);
          this.published[feed] = track.id;
        }
      }
    } catch {
      // The failed feed is not recorded as published, so the next sync retries it.
    } finally {
      this.syncing = false;
    }
  }
}

function liveVideoTrack(stream: MediaStream | null): MediaStreamTrack | undefined {
  return stream?.getVideoTracks().find((t) => t.readyState === 'live');
}
