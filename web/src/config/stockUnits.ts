const divisors: Record<string, Record<string, number>> = {
  ream: { sheet: 500 },
  kg: { g: 1000, mg: 1_000_000 },
  g: { mg: 1000 },
  l: { ml: 1000 },
};

export function stockUnits(unit: string): string[] {
  return Object.keys(divisors[unit] ?? {});
}

export function stockDecimals(unit: string, configured = 2): number {
  const largestDivisor = Math.max(1, ...Object.values(divisors[unit] ?? {}));
  return Math.max(configured, Math.ceil(Math.log10(largestDivisor)));
}

export function stockQuantity(input: string, unit: string, enteredUnit: string): number {
  if (!input.trim()) return NaN;
  const value = Number(input);
  if (!enteredUnit || enteredUnit === unit) return value;
  const divisor = divisors[unit]?.[enteredUnit];
  if (!divisor) return NaN;
  if (enteredUnit === 'sheet') return Number.isInteger(value) ? value / divisor : NaN;
  // Shift the decimal point so that 1.001 g is exactly 0.001001 kg in the JSON request.
  const [mantissa, exponent = '0'] = input.trim().toLowerCase().split('e');
  return Number(`${mantissa}e${Number(exponent) - Math.log10(divisor)}`);
}
