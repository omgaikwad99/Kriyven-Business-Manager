// Generates the PWA PNG icons (no external dependencies). Run: node scripts/generate-icons.mjs
import { deflateSync } from 'node:zlib';
import { writeFileSync, mkdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const outDir = join(dirname(fileURLToPath(import.meta.url)), '..', 'public', 'icons');
mkdirSync(outDir, { recursive: true });

const CRC_TABLE = Array.from({ length: 256 }, (_, n) => {
  let c = n;
  for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
  return c >>> 0;
});
function crc32(buf) {
  let c = 0xffffffff;
  for (const b of buf) c = CRC_TABLE[(c ^ b) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}
function chunk(type, data) {
  const len = Buffer.alloc(4);
  len.writeUInt32BE(data.length);
  const body = Buffer.concat([Buffer.from(type, 'ascii'), data]);
  const crc = Buffer.alloc(4);
  crc.writeUInt32BE(crc32(body));
  return Buffer.concat([len, body, crc]);
}
function png(size, pixel) {
  const raw = Buffer.alloc((size * 4 + 1) * size);
  for (let y = 0; y < size; y++) {
    raw[y * (size * 4 + 1)] = 0;
    for (let x = 0; x < size; x++) {
      const [r, g, b, a] = pixel(x + 0.5, y + 0.5, size);
      const o = y * (size * 4 + 1) + 1 + x * 4;
      raw[o] = r; raw[o + 1] = g; raw[o + 2] = b; raw[o + 3] = a;
    }
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(size, 0);
  ihdr.writeUInt32BE(size, 4);
  ihdr[8] = 8; ihdr[9] = 6; ihdr[10] = 0; ihdr[11] = 0; ihdr[12] = 0;
  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    chunk('IHDR', ihdr),
    chunk('IDAT', deflateSync(raw)),
    chunk('IEND', Buffer.alloc(0)),
  ]);
}

function distToSegment(px, py, ax, ay, bx, by) {
  const dx = bx - ax, dy = by - ay;
  const t = Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / (dx * dx + dy * dy)));
  return Math.hypot(px - (ax + t * dx), py - (ay + t * dy));
}

const BG = [67, 56, 202, 255];
const FG = [255, 255, 255, 255];
const ACCENT = [251, 191, 36, 255];

// Draws a stylised "K" with an accent dot. `inset` shrinks the glyph (maskable safe zone).
function icon({ rounded, inset }) {
  return (x, y, size) => {
    const u = x / size, v = y / size;
    if (rounded) {
      const r = 0.2, cx = Math.min(Math.max(u, r), 1 - r), cy = Math.min(Math.max(v, r), 1 - r);
      if (Math.hypot(u - cx, v - cy) > r) return [0, 0, 0, 0];
    }
    const s = (n) => 0.5 + (n - 0.5) * inset;
    const w = 0.065 * inset;
    if (Math.hypot(u - s(0.72), v - s(0.28)) < 0.07 * inset) return ACCENT;
    const d = Math.min(
      distToSegment(u, v, s(0.33), s(0.24), s(0.33), s(0.76)),
      distToSegment(u, v, s(0.36), s(0.52), s(0.62), s(0.26)),
      distToSegment(u, v, s(0.42), s(0.47), s(0.68), s(0.76)),
    );
    return d < w ? FG : BG;
  };
}

writeFileSync(join(outDir, 'icon-192.png'), png(192, icon({ rounded: true, inset: 1 })));
writeFileSync(join(outDir, 'icon-512.png'), png(512, icon({ rounded: true, inset: 1 })));
writeFileSync(join(outDir, 'icon-maskable-512.png'), png(512, icon({ rounded: false, inset: 0.7 })));
writeFileSync(join(outDir, 'apple-touch-icon.png'), png(180, icon({ rounded: false, inset: 0.85 })));
console.log('Icons written to', outDir);
