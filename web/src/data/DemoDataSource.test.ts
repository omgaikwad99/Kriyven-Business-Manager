import { describe, expect, it } from 'vitest';
import { DEMO_BUSINESS_NAME, DEMO_CONFIG, DEMO_SEED } from '../demo/demoBusiness';
import { DemoDataSource } from './DemoDataSource';

describe('interactive demo', () => {
  it('posts a concurrent receipt once and rejects a negative issue', async () => {
    const ds = new DemoDataSource(DEMO_CONFIG, DEMO_BUSINESS_NAME, DEMO_SEED);
    const [part] = await ds.listItems({ q: 'Inner tube' });
    const before = part.balance;
    const receive = () => ds.createMovement({ itemId: part.id, type: 'RECEIPT', quantity: 2 }, 'receipt');
    const [first, retry] = await Promise.all([receive(), receive()]);
    expect(first.movement.id).toBe(retry.movement.id);
    await expect(ds.createMovement({ itemId: part.id, type: 'ISSUE', quantity: -1 }, 'invalid')).rejects.toThrow();
    expect((await ds.getItem(part.id)).balance).toBe(before + 2);
    expect(await ds.listMovements(part.id)).toHaveLength(1);
  });

  it('issues materials once when two handover requests arrive together', async () => {
    const ds = new DemoDataSource(DEMO_CONFIG, DEMO_BUSINESS_NAME, DEMO_SEED);
    const [ready] = (await ds.listRecords('repair', { stage: 'ready' })).items;
    const [part] = await ds.listItems({ q: 'Inner tube' });
    const before = part.balance;
    const deliver = () => ds.transition('repair', ready.id, 'collected', '', { [part.id]: 1 });
    const results = await Promise.allSettled([deliver(), deliver()]);
    expect(results.filter(r => r.status === 'fulfilled')).toHaveLength(1);
    expect((await ds.getItem(part.id)).balance).toBe(before - 1);
    expect(await ds.listMovements(part.id)).toHaveLength(1);
  });

  it('dates a new record at the time of entry', async () => {
    const ds = new DemoDataSource(DEMO_CONFIG, DEMO_BUSINESS_NAME, DEMO_SEED);
    const start = Date.now();
    const rider = await ds.createRecord('rider', { name: 'Demo rider' });
    expect(Date.parse(rider.createdAt)).toBeGreaterThanOrEqual(start);
    expect(Date.parse(rider.createdAt)).toBeLessThanOrEqual(Date.now());
  });

  it('applies the configured unit precision before changing stock', async () => {
    const ds = new DemoDataSource(DEMO_CONFIG, DEMO_BUSINESS_NAME, DEMO_SEED);
    const [tube] = await ds.listItems({ q: 'Inner tube' });
    const [cable] = await ds.listItems({ q: 'Brake cable' });
    await expect(ds.createMovement({ itemId: tube.id, type: 'RECEIPT', quantity: 0.5 }, 'tube'))
      .rejects.toMatchObject({ code: 'VALIDATION_FAILED' });
    expect(await ds.listMovements(tube.id)).toHaveLength(0);
    const expected = cable.balance + 0.25;
    const receipt = await ds.createMovement({ itemId: cable.id, type: 'RECEIPT', quantity: 0.25 }, 'cable');
    expect(receipt.balance).toBe(expected);
  });
});
