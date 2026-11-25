import { TelemetryQueue, type Batch } from './telemetryQueue';

function setup(fail = false) {
  let now = 1_000_000;
  const sent: Batch[] = [];
  let ids = 0;
  let failing = fail;
  const queue = new TelemetryQueue(async (batch) => {
    if (failing) {
      return false;
    }
    sent.push(structuredClone(batch));
    return true;
  }, { now: () => now, newId: () => `b${++ids}` });
  return {
    queue,
    sent,
    advance: (ms: number) => { now += ms; },
    setFailing: (value: boolean) => { failing = value; },
  };
}

describe('TelemetryQueue', () => {
  it('LCK-8: repeats of a code within 10 s merge into one flag with count and total duration', async () => {
    const { queue, sent, advance } = setup();
    queue.record('TAB_SWITCH', 2_500);
    advance(3_000);
    queue.record('TAB_SWITCH', 4_000);
    advance(3_000);
    await queue.flush();
    expect(sent).toHaveLength(0); // still inside the merge window

    advance(4_001);
    await queue.flush();
    expect(sent).toHaveLength(1);
    expect(sent[0]?.flags).toMatchObject([{ seq: 1, code: 'TAB_SWITCH', count: 2, durationMs: 6_500 }]);
  });

  it('LCK-8: HIGH and CRITICAL codes are sent immediately', async () => {
    const { queue, sent } = setup();
    queue.record('CLIPBOARD_ATTEMPT');
    queue.record('WATERMARK_TAMPERED');
    await vi.waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]?.flags.map((f) => f.code)).toEqual(['WATERMARK_TAMPERED']);
  });

  it('LCK-8: a failed batch is retried with the same batchId and seqs (stored once by the server)', async () => {
    const { queue, sent, advance, setFailing } = setup(true);
    queue.record('FULLSCREEN_EXIT', 1_000);
    advance(10_000);
    await queue.flush();
    expect(queue.pending()).toBe(1);

    setFailing(false);
    queue.record('WINDOW_BLUR', 2_100);
    advance(10_000);
    await queue.flush();

    expect(sent.map((b) => b.batchId)).toEqual(['b1', 'b2']);
    expect(sent[0]?.flags[0]).toMatchObject({ seq: 1, code: 'FULLSCREEN_EXIT' });
    expect(sent[1]?.flags[0]).toMatchObject({ seq: 2, code: 'WINDOW_BLUR' });
    expect(queue.pending()).toBe(0);
  });

  it('stop() sends open flags too', async () => {
    const { queue, sent } = setup();
    queue.record('TAB_SWITCH', 3_000);
    await queue.stop();
    expect(sent[0]?.flags[0]?.code).toBe('TAB_SWITCH');
  });
});
