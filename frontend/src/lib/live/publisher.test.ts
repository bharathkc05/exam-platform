import { ApiError } from '@/lib/api/client';
import { BACKOFF_MS, LivePublisher, type Feed, type JoinToken, type LiveStatus, type PublisherRoom } from './publisher';

function track(id: string, readyState: MediaStreamTrackState = 'live'): MediaStreamTrack {
  return { id, readyState } as MediaStreamTrack;
}

function stream(...tracks: MediaStreamTrack[]): MediaStream {
  return { getVideoTracks: () => tracks } as unknown as MediaStream;
}

class FakeRoom implements PublisherRoom {
  published = new Map<Feed, string>();
  log: string[] = [];
  disconnectListener: ((clientInitiated: boolean) => void) | null = null;
  constructor(private readonly failConnect = false) {}
  connect = vi.fn(async () => {
    if (this.failConnect) {
      throw new Error('sfu down');
    }
  });
  disconnect = vi.fn(async () => undefined);
  publish = vi.fn(async (feed: Feed, t: MediaStreamTrack) => {
    this.published.set(feed, t.id);
    this.log.push(`publish ${feed} ${t.id}`);
  });
  unpublish = vi.fn(async (feed: Feed) => {
    this.published.delete(feed);
    this.log.push(`unpublish ${feed}`);
  });
  onDisconnected(listener: (clientInitiated: boolean) => void) {
    this.disconnectListener = listener;
  }
}

const TOKEN: JoinToken = { url: 'wss://live.test', token: 't', room: 'exam-1', identity: 'c:a', expiresAt: '' };

describe('LivePublisher', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  it('LIV-1: publishes webcam and screen after joining, and re-publishes a screen that was shared again', async () => {
    const room = new FakeRoom();
    let screen = stream(track('s1'));
    const statuses: LiveStatus[] = [];
    const publisher = new LivePublisher({
      token: async () => TOKEN, createRoom: () => room, onStatus: (s) => statuses.push(s),
      streams: () => ({ camera: stream(track('c1')), screen }),
    });
    publisher.start();
    await vi.advanceTimersByTimeAsync(0);

    expect(room.connect).toHaveBeenCalledWith('wss://live.test', 't');
    expect(room.log).toEqual(['publish camera c1', 'publish screen s1']);
    expect(statuses.at(-1)).toBe('live');

    screen = stream(track('s2'));
    await vi.advanceTimersByTimeAsync(2_000);
    expect(room.log.slice(2)).toEqual(['unpublish screen', 'publish screen s2']);

    screen = stream(track('s2', 'ended'));
    await vi.advanceTimersByTimeAsync(2_000);
    expect(room.published.has('screen')).toBe(false);
    await publisher.stop();
    expect(room.disconnect).toHaveBeenCalled();
  });

  it('LIV-6: a lost SFU connection is retried with backoff and a fresh token; the exam is never touched', async () => {
    const first = new FakeRoom();
    const failing = new FakeRoom(true);
    const third = new FakeRoom();
    const rooms = [first, failing, third];
    const token = vi.fn(async () => TOKEN);
    const statuses: LiveStatus[] = [];
    let next = 0;
    const publisher = new LivePublisher({
      token, createRoom: () => rooms[next++] ?? third, onStatus: (s) => statuses.push(s),
      streams: () => ({ camera: stream(track('c1')), screen: null }),
    });
    publisher.start();
    await vi.advanceTimersByTimeAsync(0);
    first.disconnectListener?.(false);
    expect(statuses.at(-1)).toBe('reconnecting');

    const [firstDelay = 0, secondDelay = 0] = BACKOFF_MS;
    await vi.advanceTimersByTimeAsync(firstDelay);
    expect(failing.connect).toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(secondDelay);
    expect(third.log).toEqual(['publish camera c1']);
    expect(token).toHaveBeenCalledTimes(3);
    expect(statuses.at(-1)).toBe('live');
    await publisher.stop();
  });

  it('LIV-1: stops for good once the attempt is no longer running', async () => {
    const createRoom = vi.fn(() => new FakeRoom());
    const statuses: LiveStatus[] = [];
    const publisher = new LivePublisher({
      token: async () => { throw new ApiError(409, 'ATTEMPT_NOT_IN_PROGRESS', 'ended'); },
      createRoom, onStatus: (s) => statuses.push(s),
      streams: () => ({ camera: null, screen: null }),
      isPermanent: (e) => e instanceof ApiError && e.status === 409,
    });
    publisher.start();
    await vi.advanceTimersByTimeAsync(60_000);
    expect(createRoom).not.toHaveBeenCalled();
    expect(statuses.at(-1)).toBe('off');
  });
});
