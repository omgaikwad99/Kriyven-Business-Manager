import { describe, expect, it } from 'vitest';
import { DEMO_BUSINESS_NAME, DEMO_CONFIG, DEMO_SEED } from '../demo/demoBusiness';
import { DemoDataSource } from './DemoDataSource';

describe('interactive demo', () => {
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
