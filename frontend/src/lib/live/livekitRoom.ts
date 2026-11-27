import { DisconnectReason, Room, RoomEvent, Track, VideoPreset, type TrackPublishOptions } from 'livekit-client';
import type { Feed, PublisherRoom } from './publisher';

/**
 * PRD LIV-1 layers. Camera: high ~480p/15 fps, low ~160p/5 fps. Screen: high ~1080p/5 fps, low ≤720p/~1 fps. The
 * published track is a clone constrained to the high layer, so the System Check stream itself is never altered.
 */
const FEEDS: Record<Feed, { constraints: MediaTrackConstraints; options: TrackPublishOptions }> = {
  camera: {
    constraints: { height: { max: 480 }, frameRate: { max: 15 } },
    options: {
      source: Track.Source.Camera,
      simulcast: true,
      videoEncoding: { maxBitrate: 450_000, maxFramerate: 15 },
      videoSimulcastLayers: [new VideoPreset(284, 160, 90_000, 5)],
    },
  },
  screen: {
    constraints: { height: { max: 1080 }, frameRate: { max: 5 } },
    options: {
      source: Track.Source.ScreenShare,
      simulcast: true,
      screenShareEncoding: { maxBitrate: 1_200_000, maxFramerate: 5 },
      screenShareSimulcastLayers: [new VideoPreset(1280, 720, 150_000, 1)],
    },
  },
};

export function createLiveKitRoom(): PublisherRoom {
  // No audio is published (LIV-2: audio off by default); dynacast pauses layers nobody watches.
  const room = new Room({ adaptiveStream: false, dynacast: true, disconnectOnPageLeave: true });
  const clones: Partial<Record<Feed, MediaStreamTrack>> = {};
  return {
    connect: (url, token) => room.connect(url, token, { autoSubscribe: false }),
    disconnect: async () => {
      await room.disconnect();
      Object.values(clones).forEach((t) => t?.stop());
    },
    publish: async (feed, track) => {
      const clone = track.clone();
      try {
        await clone.applyConstraints(FEEDS[feed].constraints);
      } catch {
        // Constraints are an optimization; the SFU layers still cap what proctors receive.
      }
      clones[feed] = clone;
      await room.localParticipant.publishTrack(clone, FEEDS[feed].options);
    },
    unpublish: async (feed) => {
      const clone = clones[feed];
      clones[feed] = undefined;
      if (clone) {
        await room.localParticipant.unpublishTrack(clone, true);
        clone.stop();
      }
    },
    onDisconnected: (listener) => {
      room.on(RoomEvent.Disconnected, (reason?: DisconnectReason) => listener(reason === DisconnectReason.CLIENT_INITIATED));
    },
  };
}
