/**
 * Media streams acquired in the System Check live here for the whole page session, so the exam reuses them
 * without new permission prompts (PRD SYS-2). A full reload loses them and requires a short re-check.
 */

interface Streams {
  camera: MediaStream | null;
  screen: MediaStream | null;
}

const streams: Streams = { camera: null, screen: null };

export function setCamera(stream: MediaStream | null): void {
  if (streams.camera && streams.camera !== stream) {
    stop(streams.camera);
  }
  streams.camera = stream;
}

export function setScreen(stream: MediaStream | null): void {
  if (streams.screen && streams.screen !== stream) {
    stop(streams.screen);
  }
  streams.screen = stream;
}

export function camera(): MediaStream | null {
  return live(streams.camera);
}

export function screenShare(): MediaStream | null {
  return live(streams.screen);
}

/** PRD ATT-9: media tracks stop after submission. */
export function stopAll(): void {
  setCamera(null);
  setScreen(null);
}

function live(stream: MediaStream | null): MediaStream | null {
  return stream && stream.getTracks().some((track) => track.readyState === 'live') ? stream : null;
}

function stop(stream: MediaStream): void {
  stream.getTracks().forEach((track) => track.stop());
}
