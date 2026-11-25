import { detectBrowser, kbps, median } from './checks';

const CHROME = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36';

describe('system check helpers', () => {
  it('NFR-9 / §5.6 step 1: accepts recent desktop Chrome and Edge only', () => {
    expect(detectBrowser(CHROME, 140)).toMatchObject({ ok: true, name: 'Chrome', major: 142 });
    expect(detectBrowser(`${CHROME} Edg/142.0.0.0`, 140)).toMatchObject({ ok: true, name: 'Edge' });
    expect(detectBrowser(CHROME, 150)).toMatchObject({ ok: false, reason: 'Update Chrome to version 150 or later.' });
    expect(detectBrowser('Mozilla/5.0 (Linux; Android 14) Chrome/142.0 Mobile Safari/537.36', 140).ok).toBe(false);
    expect(detectBrowser('Mozilla/5.0 (Windows NT 10.0; rv:133.0) Gecko/20100101 Firefox/133.0', 140).ok).toBe(false);
  });

  it('§5.6 step 2: throughput and median RTT', () => {
    expect(kbps(262_144, 1_000)).toBe(2097);
    expect(kbps(1, 0)).toBe(0);
    expect(median([30, 10, 20])).toBe(20);
    expect(median([10, 20, 30, 40])).toBe(25);
    expect(median([])).toBe(0);
  });
});
