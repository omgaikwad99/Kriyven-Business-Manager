/**
 * Safe evaluator for the configuration formula grammar: numbers, field keys, + - * / and parentheses.
 * Never uses eval. Returns null when any referenced value is missing or on division by zero.
 */
type Token = { kind: 'num'; value: number } | { kind: 'id'; value: string } | { kind: 'op'; value: string };

export function tokenizeFormula(src: string): Token[] {
  const tokens: Token[] = [];
  let i = 0;
  while (i < src.length) {
    const c = src[i];
    if (/\s/.test(c)) {
      i++;
    } else if (/[0-9.]/.test(c)) {
      let j = i;
      while (j < src.length && /[0-9.]/.test(src[j])) j++;
      const n = Number(src.slice(i, j));
      if (Number.isNaN(n)) throw new Error(`Invalid number at ${i}`);
      tokens.push({ kind: 'num', value: n });
      i = j;
    } else if (/[a-zA-Z_]/.test(c)) {
      let j = i;
      while (j < src.length && /[a-zA-Z0-9_]/.test(src[j])) j++;
      tokens.push({ kind: 'id', value: src.slice(i, j) });
      i = j;
    } else if ('+-*/()'.includes(c)) {
      tokens.push({ kind: 'op', value: c });
      i++;
    } else {
      throw new Error(`Unexpected character '${c}'`);
    }
  }
  return tokens;
}

export function formulaFields(src: string): string[] {
  try {
    return [...new Set(tokenizeFormula(src).filter((t) => t.kind === 'id').map((t) => t.value))];
  } catch {
    return [];
  }
}

export function evaluateFormula(src: string, values: Record<string, unknown>): number | null {
  let tokens: Token[];
  try {
    tokens = tokenizeFormula(src);
  } catch {
    return null;
  }
  let pos = 0;
  const peek = () => tokens[pos];
  const isOp = (v: string) => peek()?.kind === 'op' && peek()?.value === v;

  function primary(): number | null {
    const t = tokens[pos++];
    if (!t) throw new Error('Unexpected end');
    if (t.kind === 'num') return t.value;
    if (t.kind === 'id') {
      const v = values[t.value];
      if (v === null || v === undefined || v === '') return null;
      const n = typeof v === 'number' ? v : Number(v);
      return Number.isFinite(n) ? n : null;
    }
    if (t.value === '(') {
      const v = expr();
      if (!isOp(')')) throw new Error('Missing )');
      pos++;
      return v;
    }
    if (t.value === '-') {
      const v = primary();
      return v === null ? null : -v;
    }
    if (t.value === '+') return primary();
    throw new Error(`Unexpected ${t.value}`);
  }
  function term(): number | null {
    let left = primary();
    while (isOp('*') || isOp('/')) {
      const op = tokens[pos++].value;
      const right = primary();
      if (left === null || right === null) left = null;
      else if (op === '*') left = left * right;
      else left = right === 0 ? null : left / right;
    }
    return left;
  }
  function expr(): number | null {
    let left = term();
    while (isOp('+') || isOp('-')) {
      const op = tokens[pos++].value;
      const right = term();
      left = left === null || right === null ? null : op === '+' ? left + right : left - right;
    }
    return left;
  }

  try {
    const result = expr();
    if (pos !== tokens.length) return null;
    return result === null ? null : Math.round(result * 10000) / 10000;
  } catch {
    return null;
  }
}
