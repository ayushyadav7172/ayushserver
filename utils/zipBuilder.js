'use strict';

const fs = require('fs');
const path = require('path');
const zlib = require('zlib');

// Precomputed standard IEEE 802.3 CRC-32 table
const CRC_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) {
      c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1);
    }
    table[n] = c >>> 0;
  }
  return table;
})();

function crc32(buf) {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i++) {
    c = CRC_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  }
  return (c ^ 0xffffffff) >>> 0;
}

function dosDateTime(date = new Date()) {
  const year = Math.max(1980, date.getFullYear());
  const dosTime =
    ((date.getHours() & 0x1f) << 11) |
    ((date.getMinutes() & 0x3f) << 5) |
    ((date.getSeconds() >> 1) & 0x1f);
  const dosDate =
    (((year - 1980) & 0x7f) << 9) |
    (((date.getMonth() + 1) & 0x0f) << 5) |
    (date.getDate() & 0x1f);
  return { dosTime, dosDate };
}

/**
 * Builds a valid ZIP buffer in memory from [{ name: string, data: Buffer, mtime?: Date }].
 * Uses DEFLATE compression (method 8) via Node's built-in zlib.
 */
function buildZipBuffer(entries = []) {
  const localParts = [];
  const centralParts = [];
  const seenNames = new Map();
  let offset = 0;
  let entryCount = 0;

  for (const item of entries) {
    if (!item || !item.data) continue;
    const rawBuf = Buffer.isBuffer(item.data) ? item.data : Buffer.from(item.data);

    let cleanName = String(item.name || 'file.bin')
      .replace(/\\/g, '/')
      .replace(/^\/+/, '')
      .replace(/\.\.\//g, '');
    if (!cleanName) cleanName = 'file.bin';

    const count = seenNames.get(cleanName) || 0;
    seenNames.set(cleanName, count + 1);
    if (count > 0) {
      const ext = path.posix.extname(cleanName);
      const base = ext ? cleanName.slice(0, -ext.length) : cleanName;
      cleanName = `${base}_${count + 1}${ext}`;
    }

    const nameBuf = Buffer.from(cleanName, 'utf8');
    const crc = crc32(rawBuf);
    const compressed = zlib.deflateRawSync(rawBuf);
    const { dosTime, dosDate } = dosDateTime(item.mtime instanceof Date ? item.mtime : new Date());

    // Local file header (30 bytes + name)
    const localHeader = Buffer.alloc(30);
    localHeader.writeUInt32LE(0x04034b50, 0);
    localHeader.writeUInt16LE(20, 4);      // version needed
    localHeader.writeUInt16LE(0x0800, 6);  // UTF-8 filename flag
    localHeader.writeUInt16LE(8, 8);       // compression: deflate
    localHeader.writeUInt16LE(dosTime, 10);
    localHeader.writeUInt16LE(dosDate, 12);
    localHeader.writeUInt32LE(crc, 14);
    localHeader.writeUInt32LE(compressed.length, 18);
    localHeader.writeUInt32LE(rawBuf.length, 22);
    localHeader.writeUInt16LE(nameBuf.length, 26);
    localHeader.writeUInt16LE(0, 28);      // extra len

    localParts.push(localHeader, nameBuf, compressed);

    // Central directory header (46 bytes + name)
    const centralHeader = Buffer.alloc(46);
    centralHeader.writeUInt32LE(0x02014b50, 0);
    centralHeader.writeUInt16LE(20, 4);     // version made by
    centralHeader.writeUInt16LE(20, 6);     // version needed
    centralHeader.writeUInt16LE(0x0800, 8); // UTF-8 filename flag
    centralHeader.writeUInt16LE(8, 10);     // compression: deflate
    centralHeader.writeUInt16LE(dosTime, 12);
    centralHeader.writeUInt16LE(dosDate, 14);
    centralHeader.writeUInt32LE(crc, 16);
    centralHeader.writeUInt32LE(compressed.length, 20);
    centralHeader.writeUInt32LE(rawBuf.length, 24);
    centralHeader.writeUInt16LE(nameBuf.length, 28);
    centralHeader.writeUInt16LE(0, 30);     // extra len
    centralHeader.writeUInt16LE(0, 32);     // comment len
    centralHeader.writeUInt16LE(0, 34);     // disk start
    centralHeader.writeUInt16LE(0, 36);     // internal attrs
    centralHeader.writeUInt32LE(0, 38);     // external attrs
    centralHeader.writeUInt32LE(offset, 42);

    centralParts.push(centralHeader, nameBuf);
    offset += localHeader.length + nameBuf.length + compressed.length;
    entryCount += 1;
  }

  const centralDirBuf = Buffer.concat(centralParts);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(0, 4);
  eocd.writeUInt16LE(0, 6);
  eocd.writeUInt16LE(entryCount, 8);
  eocd.writeUInt16LE(entryCount, 10);
  eocd.writeUInt32LE(centralDirBuf.length, 12);
  eocd.writeUInt32LE(offset, 16);
  eocd.writeUInt16LE(0, 20);

  return Buffer.concat([...localParts, centralDirBuf, eocd]);
}

function buildZipFromFiles(filePaths = [], maxTotalBytes = 128 * 1024 * 1024) {
  const entries = [];
  let total = 0;

  for (const p of filePaths) {
    if (!p || !fs.existsSync(p)) continue;
    const stat = fs.statSync(p);
    if (!stat.isFile()) continue;
    total += stat.size;
    if (total > maxTotalBytes) {
      const err = new Error(`ZIP archive total size exceeds ${Math.round(maxTotalBytes / (1024 * 1024))} MB limit.`);
      err.status = 413;
      throw err;
    }
    entries.push({
      name: path.basename(p),
      data: fs.readFileSync(p),
      mtime: stat.mtime
    });
  }

  return buildZipBuffer(entries);
}

module.exports = {
  buildZipBuffer,
  buildZipFromFiles
};
