import { render, screen, waitFor } from '@testing-library/react';
import type { Item } from '@/lib/api/types';
import { QuestionView } from './QuestionView';
import { isTampered, Watermark, watermarkSvg } from './Watermark';

describe('Watermark', () => {
  beforeEach(() => {
    // jsdom has no object URLs; the browser returns blob:<origin>/<uuid>.
    URL.createObjectURL = vi.fn(() => `blob:https://exam.localhost/${Math.random()}`);
    URL.revokeObjectURL = vi.fn();
  });

  it('WMK-1: the tile carries name, external ID, server time and IP, escaped', () => {
    const tile = watermarkSvg(['Asha Rao', 'CS-042', '09:15  10.0.0.7', '<b>&'], '#fafafa');
    expect(tile).toContain('Asha Rao');
    expect(tile).toContain('CS-042');
    expect(tile).toContain('10.0.0.7');
    expect(tile).toContain('&lt;b&gt;&amp;');
    expect(tile).toContain('fill="#fafafa"');
  });

  it('WMK-1: the layer uses a blob: URL, which the CSP allows (a data: URL is blocked)', () => {
    render(<Watermark name="Asha" externalId="CS-042" ip="10.0.0.7" offsetMs={0} onTamper={vi.fn()} />);
    expect(screen.getByTestId('watermark').style.backgroundImage).toMatch(/^url\("blob:/);
  });

  it('WMK-2/3: the layer ignores the pointer, and hiding it is reported as tampering', async () => {
    const onTamper = vi.fn();
    render(<Watermark name="Asha" externalId="CS-042" ip="10.0.0.7" offsetMs={0} onTamper={onTamper} />);
    const layer = screen.getByTestId('watermark');
    expect(layer.className).toContain('pointer-events-none');
    expect(isTampered(layer)).toBe(false);

    layer.style.display = 'none';

    await waitFor(() => expect(onTamper).toHaveBeenCalledTimes(1)); // once: reports are rate-limited
    await waitFor(() => expect(isTampered(screen.getByTestId('watermark'))).toBe(false)); // rendered again
  });

  it('WMK-3: a detached or transparent layer counts as tampered', () => {
    const div = document.createElement('div');
    expect(isTampered(div)).toBe(true);
    expect(isTampered(null)).toBe(true);
  });
});

describe('Spotlight scope', () => {
  const base: Item = { itemKey: 'k', type: 'MCQ_SINGLE', stem: 'Q', options: [{ id: 'a1', text: 'A' }], blankCount: 0, marks: 1, negativeMarks: 0 };

  it('SPT-1: MCQ and true/false are masked when the spotlight is on', () => {
    render(<QuestionView item={base} number={1} payload={undefined} readOnly={false} onAnswer={vi.fn()} spotlight={{ enabled: true, radius: 120 }} />);
    expect(screen.getByTestId('spotlight-mask')).toBeTruthy();
  });

  it('SPT-1/SPT-2: other types, or a disabled spotlight (accessibility mode), are never masked', () => {
    const { rerender } = render(<QuestionView item={{ ...base, type: 'FILL_BLANK', options: [], blankCount: 1 }} number={1}
      payload={undefined} readOnly={false} onAnswer={vi.fn()} spotlight={{ enabled: true, radius: 120 }} />);
    expect(screen.queryByTestId('spotlight-mask')).toBeNull();
    rerender(<QuestionView item={base} number={1} payload={undefined} readOnly={false} onAnswer={vi.fn()} spotlight={{ enabled: false, radius: 120 }} />);
    expect(screen.queryByTestId('spotlight-mask')).toBeNull();
  });
});
