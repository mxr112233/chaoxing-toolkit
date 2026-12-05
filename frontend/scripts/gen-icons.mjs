import { deflateSync } from 'node:zlib'
import { writeFileSync, mkdirSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const outDir = resolve(here, '../public/icons')
mkdirSync(outDir, { recursive: true })

const CRC_TABLE = (() => {
  const table = new Int32Array(256)
  for (let n = 0; n < 256; n += 1) {
    let c = n
    for (let k = 0; k < 8; k += 1) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1
    table[n] = c
  }
  return table
})()

function crc32(buf) {
  let c = 0xffffffff
  for (let i = 0; i < buf.length; i += 1) c = CRC_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8)
  return (c ^ 0xffffffff) >>> 0
}

function chunk(type, data) {
  const len = Buffer.alloc(4)
  len.writeUInt32BE(data.length, 0)
  const body = Buffer.concat([Buffer.from(type, 'ascii'), data])
  const crc = Buffer.alloc(4)
  crc.writeUInt32BE(crc32(body), 0)
  return Buffer.concat([len, body, crc])
}

function encodePng(size, pixel) {
  const raw = Buffer.alloc(size * (size * 4 + 1))
  let p = 0
  for (let y = 0; y < size; y += 1) {
    raw[p] = 0
    p += 1
    for (let x = 0; x < size; x += 1) {
      const [r, g, b, a] = pixel(x, y, size)
      raw[p] = r
      raw[p + 1] = g
      raw[p + 2] = b
      raw[p + 3] = a
      p += 4
    }
  }

  const ihdr = Buffer.alloc(13)
  ihdr.writeUInt32BE(size, 0)
  ihdr.writeUInt32BE(size, 4)
  ihdr[8] = 8
  ihdr[9] = 6
  ihdr[10] = 0
  ihdr[11] = 0
  ihdr[12] = 0

  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    chunk('IHDR', ihdr),
    chunk('IDAT', deflateSync(raw, { level: 9 })),
    chunk('IEND', Buffer.alloc(0)),
  ])
}

const INDIGO = [79, 70, 229]
const WHITE = [255, 255, 255]

function shade(base, factor) {
  return base.map((v) => Math.max(0, Math.min(255, Math.round(v * factor))))
}

// 圆角矩形覆盖判定：radius 相对边长
function insideRoundRect(x, y, size, radius) {
  const r = radius * size
  const cx = Math.min(Math.max(x, r), size - r)
  const cy = Math.min(Math.max(y, r), size - r)
  const dx = x - cx
  const dy = y - cy
  return dx * dx + dy * dy <= r * r
}

function makeIcon(size, { rounded, ringScale, bg, fg }) {
  const radius = rounded ? 0.22 : 0
  const ringOuter = 0.30 * ringScale
  const ringInner = 0.205 * ringScale
  const dot = 0.072 * ringScale

  return encodePng(size, (x, y) => {
    const nx = (x + 0.5) / size
    const ny = (y + 0.5) / size
    if (!insideRoundRect(x + 0.5, y + 0.5, size, radius)) return [0, 0, 0, 0]

    const dx = nx - 0.5
    const dy = ny - 0.5
    const dist = Math.sqrt(dx * dx + dy * dy)

    if (dist <= dot) return [...fg, 255]
    if (dist >= ringInner && dist <= ringOuter) return [...fg, 255]
    if (dist < ringOuter) {
      // 内圈轻微加深，做出层次
      return [...shade(bg, 0.94), 255]
    }
    return [...bg, 255]
  })
}

const targets = [
  { file: 'icon-192.png', size: 192, rounded: true, ringScale: 1, bg: INDIGO, fg: WHITE },
  { file: 'icon-512.png', size: 512, rounded: true, ringScale: 1, bg: INDIGO, fg: WHITE },
  { file: 'icon-maskable-512.png', size: 512, rounded: false, ringScale: 0.74, bg: INDIGO, fg: WHITE },
]

for (const { file, ...opts } of targets) {
  writeFileSync(resolve(outDir, file), makeIcon(opts.size, opts))
  console.log('wrote', file)
}
