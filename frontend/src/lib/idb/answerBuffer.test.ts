import { IDBFactory } from 'fake-indexeddb';
import { AnswerBuffer } from './answerBuffer';

describe('AnswerBuffer (IndexedDB)', () => {
  it('SAV-2: keeps the latest change per item and tracks acknowledgment', async () => {
    const buffer = new AnswerBuffer(new IDBFactory());
    await buffer.put('a1', 'i1', 2, { kind: 'TRUE_FALSE', value: true });
    await buffer.put('a1', 'i1', 1, { kind: 'TRUE_FALSE', value: false }); // older: ignored
    await buffer.put('a2', 'i1', 9, { kind: 'TRUE_FALSE', value: false });

    let entries = await buffer.list('a1');
    expect(entries).toHaveLength(1);
    expect(entries[0]).toMatchObject({ clientSeq: 2, acked: false, payload: { value: true } });

    await buffer.markAcked('a1', 'i1', 1);
    expect((await buffer.list('a1'))[0]?.acked).toBe(false);
    await buffer.markAcked('a1', 'i1', 2);
    entries = await buffer.list('a1');
    expect(entries[0]?.acked).toBe(true);
  });

  it('SAV-6: clearing one attempt leaves other attempts untouched', async () => {
    const buffer = new AnswerBuffer(new IDBFactory());
    await buffer.put('a1', 'i1', 1, { kind: 'FILL_BLANK', blanks: ['x'] });
    await buffer.put('a2', 'i1', 1, { kind: 'FILL_BLANK', blanks: ['y'] });

    await buffer.clear('a1');

    expect(await buffer.list('a1')).toEqual([]);
    expect(await buffer.list('a2')).toHaveLength(1);
  });

  it('SAV-7: a rejected change is flagged so it is never re-sent', async () => {
    const buffer = new AnswerBuffer(new IDBFactory());
    await buffer.put('a1', 'i1', 3, { kind: 'CHOICE', optionIds: ['bad'] });
    await buffer.markRejected('a1', 'i1', 3);
    expect((await buffer.list('a1'))[0]?.rejected).toBe(true);
  });
});
