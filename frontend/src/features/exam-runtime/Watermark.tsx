import { useEffect, useMemo, useRef, useState } from 'react';
import { useTheme } from '@/lib/theme';

/**
 * Diagonal, repeating, low-opacity watermark over every exam screen (PRD WMK-1..3): candidate name, external ID,
 * server time (HH:MM, refreshed every 60 s) and the server-observed IP. It shifts every 60 s, ignores the pointer,
 * and a tamper check (mutation observer + periodic computed-style check) reports removal or hiding. A determined
 * user can still defeat it; it is a deterrent (PRD §12).
 */

const OPACITY = 0.1;
const TAMPER_COOLDOWN_MS = 30_000;

function escapeXml(text: string): string {
  return text.replace(/[<>&'"]/g, (c) => ({ '<': '&lt;', '>': '&gt;', '&': '&amp;', "'": '&apos;', '"': '&quot;' })[c] ?? c);
}

/**
 * One tile of the pattern as SVG: the text is not a DOM node, so it cannot simply be edited away. The fill follows the
 * theme (light text on the dark canvas, dark text on the light one); at 10 % opacity the wrong one is invisible.
 */
export function watermarkSvg(lines: string[], fill: string): string {
  const text = lines.map((line, i) => `<tspan x="0" dy="${i === 0 ? 0 : 18}">${escapeXml(line)}</tspan>`).join('');
  return `<svg xmlns="http://www.w3.org/2000/svg" width="340" height="220">`
    + `<text transform="translate(30 150) rotate(-30)" font-family="sans-serif" font-size="14" fill="${fill}">${text}</text></svg>`;
}

/**
 * The tile as a blob: URL. The CSP allows images from 'self', blob: and the file host only; a data: URL (used before)
 * was blocked, so the watermark never showed in a real browser.
 */
function useTileUrl(svg: string): string {
  const url = useMemo(() => URL.createObjectURL(new Blob([svg], { type: 'image/svg+xml' })), [svg]);
  useEffect(() => () => URL.revokeObjectURL(url), [url]);
  return url;
}

/** WMK-3: whether the layer is gone, hidden, transparent or emptied. */
export function isTampered(layer: HTMLElement | null): boolean {
  if (!layer || !layer.isConnected) {
    return true;
  }
  const style = getComputedStyle(layer);
  return style.display === 'none'
    || style.visibility === 'hidden'
    || Number(style.opacity) < OPACITY / 2
    || style.backgroundImage === 'none'
    || style.backgroundImage === '';
}

function hhmm(epochMs: number): string {
  const d = new Date(epochMs);
  return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`;
}

export function Watermark({ name, externalId, ip, offsetMs, onTamper }: {
  name: string | null;
  externalId: string | null;
  ip: string | null;
  offsetMs: number;
  onTamper: () => void;
}) {
  const layer = useRef<HTMLDivElement>(null);
  const [tick, setTick] = useState(0);
  const [generation, setGeneration] = useState(0);
  const lastReport = useRef(0);

  useEffect(() => {
    const id = setInterval(() => setTick((t) => t + 1), 60_000);
    return () => clearInterval(id);
  }, []);

  useEffect(() => {
    const report = () => {
      if (Date.now() - lastReport.current > TAMPER_COOLDOWN_MS) {
        lastReport.current = Date.now();
        onTamper();
      }
      setGeneration((g) => g + 1); // re-render the layer
    };
    const check = () => {
      if (isTampered(layer.current)) {
        report();
      }
    };
    const observer = new MutationObserver(check);
    observer.observe(document.body, { childList: true, subtree: true, attributes: true, attributeFilter: ['style', 'class', 'hidden'] });
    const poll = setInterval(check, 5_000);
    return () => {
      observer.disconnect();
      clearInterval(poll);
    };
  }, [onTamper]);

  const [theme] = useTheme();
  const serverNow = Date.now() + offsetMs;
  const lines = [name ?? '', externalId ?? '', `${hhmm(serverNow)}  ${ip ?? ''}`].filter(Boolean);
  const tile = useTileUrl(watermarkSvg(lines, theme === 'dark' ? '#fafafa' : '#0f172a'));
  const shift = (tick * 47) % 170; // WMK-2: the pattern moves every minute
  return (
    <div
      key={generation}
      ref={layer}
      aria-hidden
      data-testid="watermark"
      className="pointer-events-none fixed inset-0 z-30 select-none"
      style={{ opacity: OPACITY, backgroundImage: `url("${tile}")`, backgroundPosition: `${shift}px ${shift}px` }}
    />
  );
}
