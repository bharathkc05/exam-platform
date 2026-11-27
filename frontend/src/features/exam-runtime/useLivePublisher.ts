import { useEffect, useState } from 'react';
import { ApiError } from '@/lib/api/client';
import * as media from '@/lib/media/mediaStore';
import { createLiveKitRoom } from '@/lib/live/livekitRoom';
import { LivePublisher, type LiveStatus } from '@/lib/live/publisher';
import { attemptApi } from './attemptApi';

/**
 * PRD LIV-1/LIV-6: while a live-proctored attempt runs, its webcam and screen are streamed to the proctors. The
 * status is shown to the candidate (transparency, PRV-1); nothing here can block, pause or end the exam.
 */
export function useLivePublisher(attemptId: string, enabled: boolean): LiveStatus {
  const [status, setStatus] = useState<LiveStatus>('off');
  useEffect(() => {
    if (!enabled) {
      return undefined;
    }
    const publisher = new LivePublisher({
      token: () => attemptApi.liveToken(attemptId),
      streams: () => ({ camera: media.camera(), screen: media.screenShare() }),
      createRoom: createLiveKitRoom,
      onStatus: setStatus,
      isPermanent: (e) => e instanceof ApiError && [403, 404, 409].includes(e.status),
    });
    publisher.start();
    return () => void publisher.stop();
  }, [attemptId, enabled]);
  return enabled ? status : 'off';
}
