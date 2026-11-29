'use strict';

const fs = require('fs');
const path = require('path');
const os = require('os');
const zlib = require('zlib');

/**
 * Converts a JS Date into standard MS-DOS 16-bit time and date formats for ZIP headers.
 */
function dateToDosDateTime(date) {
  const d = (date instanceof Date && !isNaN(date.getTime())) ? date : new Date();
  const year = Math.max(1980, Math.min(2099, d.getFullYear()));
  const month = d.getMonth() + 1;
  const day = d.getDate();
  const hours = d.getHours();
  const minutes = d.getMinutes();
  const seconds = Math.floor(d.getSeconds() / 2);

  const dosTime = (hours << 11) | (minutes << 5) | seconds;
  const dosDate = ((year - 1980) << 9) | (month << 5) | day;
  return { dosTime, dosDate };
}

/**
 * Creates an Info-ZIP Extended Timestamp Extra Field (0x5455 'UT').
 * Preserves high-precision Unix modification epoch timestamp across Windows, Mac, Linux, and Android.
 */
function createExtendedTimestampField(mtimeMs) {
  const mtimeSec = Math.floor((mtimeMs || Date.now()) / 1000);
  const extra = Buffer.alloc(9);
  extra.writeUInt16LE(0x5455, 0); // Header ID: 'UT'
  extra.writeUInt16LE(5, 2);      // Data size: 5 bytes
  extra.writeUInt8(0x01, 4);      // Flags: 0x01 = modification time present
  extra.writeUInt32LE(mtimeSec, 5); // 32-bit Unix epoch seconds
  return extra;
}

/**
 * Stream an entire folder as a standard ZIP archive directly to any writable stream.
 * Pure Node.js zero-dependency implementation using chunked streams & Data Descriptors.
 * Memory consumption is constant (~64KB chunk buffer) regardless of file or folder size.
 * Full Metadata Preservation:
 *  - Original file modification date and time (DOS DateTime + Extended Unix Timestamp 0x5455)
 *  - Unix file permissions and mode attributes (0644/0755)
 *  - Preserves exact directory tree hierarchy and UTF-8 file names
 */
function streamZipDirectory(dirPath, outStream, options = {}) {
  return new Promise((resolve, reject) => {
    try {
      const baseDir = path.resolve(dirPath);

      if (!fs.existsSync(baseDir) || !fs.statSync(baseDir).isDirectory()) {
        return reject(new Error('Target path is not an accessible directory'));
      }

      // Root storage protection: Never allow zipping entire /sdcard, /storage, or Home root
      let canonicalBase;
      try {
        canonicalBase = fs.realpathSync(baseDir);
      } catch (e) {
        canonicalBase = baseDir;
      }

      const protectedRoots = [
        '/',
        '/sdcard',
        '/storage',
        '/storage/emulated',
        '/storage/emulated/0',
        '/storage/self/primary',
        os.homedir(),
        process.env.HOME
      ].filter(Boolean);

      const isProtectedRoot = protectedRoots.some(root => {
        try {
          const canonRoot = fs.existsSync(root) ? fs.realpathSync(root) : root;
          return canonicalBase === canonRoot || baseDir === root;
        } catch (e) {
          return baseDir === root;
        }
      });

      if (isProtectedRoot) {
        return reject(new Error(`Zipping root device storage (${baseDir}) is blocked to protect phone performance. Please navigate into a specific folder.`));
      }

      // Block Android system folder
      const folderName = path.basename(canonicalBase);
      if (folderName.toLowerCase() === 'android' || canonicalBase.toLowerCase().endsWith('/android')) {
        return reject(new Error('Cannot download Android system folder as ZIP.'));
      }

      const maxFiles = options.maxFiles || 2000;
      const maxTotalBytes = options.maxTotalBytes || 2 * 1024 * 1024 * 1024; // 2 GB limit for mobile safety

      const files = [];
      let totalBytes = 0;
      const visitedDirs = new Set();

      function walk(currentDir) {
        let realCurrent;
        try {
          realCurrent = fs.realpathSync(currentDir);
        } catch (e) {
          realCurrent = currentDir;
        }

        // Circular symlink protection
        if (visitedDirs.has(realCurrent)) return;
        visitedDirs.add(realCurrent);

        let entries;
        try {
          entries = fs.readdirSync(currentDir, { withFileTypes: true });
        } catch (e) {
          return; // Skip unreadable directories
        }

        for (const ent of entries) {
          if (files.length >= maxFiles) break;
          if (ent.name.startsWith('.')) continue; // skip hidden files

          const fullPath = path.join(currentDir, ent.name);
          try {
            if (ent.isDirectory()) {
              walk(fullPath);
            } else if (ent.isFile()) {
              const stat = fs.statSync(fullPath);
              totalBytes += stat.size;
              if (totalBytes > maxTotalBytes) {
                throw new Error(`Folder exceeds 2 GB limit for mobile ZIP export. Please download individual files or smaller subfolders.`);
              }
              const relPath = path.relative(baseDir, fullPath).replace(/\\/g, '/');
              files.push({
                fullPath,
                relPath,
                size: stat.size,
                mtime: stat.mtime,
                mtimeMs: stat.mtimeMs,
                mode: stat.mode
              });
            }
          } catch (err) {
            if (err.message.includes('2 GB limit')) throw err;
            // Ignore individual file stat errors
          }
        }
      }

      walk(baseDir);

      const centralHeaders = [];
      let currentOffset = 0;

      // Stream each file sequentially using streams (no buffer hogging)
      async function processFiles() {
        for (const file of files) {
          const filenameBuf = Buffer.from(file.relPath, 'utf8');
          const uncompressedSize = file.size;

          // Compute DOS date/time & Info-ZIP Extended Timestamp extra field
          const { dosTime, dosDate } = dateToDosDateTime(file.mtime);
          const extraField = createExtendedTimestampField(file.mtimeMs);

          // Local File Header with bit 3 (Data Descriptor) set
          const localHdr = Buffer.alloc(30);
          localHdr.writeUInt32LE(0x04034b50, 0); // signature
          localHdr.writeUInt16LE(20, 4);         // version needed (2.0)
          localHdr.writeUInt16LE(0x0808, 6);     // flags: UTF-8 (0x0800) | Data Descriptor (0x0008)
          localHdr.writeUInt16LE(0, 8);          // compression: STORE (0) for fast 0-RAM streaming
          localHdr.writeUInt16LE(dosTime, 10);   // accurate last mod time (from file metadata)
          localHdr.writeUInt16LE(dosDate, 12);   // accurate last mod date (from file metadata)
          localHdr.writeUInt32LE(0, 14);         // crc-32 (in data descriptor)
          localHdr.writeUInt32LE(0, 18);         // compressedSize (in data descriptor)
          localHdr.writeUInt32LE(0, 22);         // uncompressedSize (in data descriptor)
          localHdr.writeUInt16LE(filenameBuf.length, 26);
          localHdr.writeUInt16LE(extraField.length, 28); // extra field length (9 bytes)

          const headerChunk = Buffer.concat([localHdr, filenameBuf, extraField]);
          outStream.write(headerChunk);
          const localHeaderOffset = currentOffset;
          currentOffset += headerChunk.length;

          // Stream file chunk-by-chunk (64KB at a time, zero RAM consumption)
          let fileCrc = 0;
          await new Promise((fileResolve, fileReject) => {
            const readStream = fs.createReadStream(file.fullPath, { highWaterMark: 64 * 1024 });

            readStream.on('data', (chunk) => {
              fileCrc = zlib.crc32(chunk, fileCrc);
              outStream.write(chunk);
              currentOffset += chunk.length;
            });

            readStream.on('error', (err) => {
              fileReject(err);
            });

            readStream.on('end', () => {
              fileResolve();
            });
          });

          // Data Descriptor (16 bytes: signature + crc32 + compSize + uncompSize)
          const desc = Buffer.alloc(16);
          desc.writeUInt32LE(0x08074b50, 0);
          desc.writeUInt32LE(fileCrc, 4);
          desc.writeUInt32LE(uncompressedSize, 8);
          desc.writeUInt32LE(uncompressedSize, 12);
          outStream.write(desc);
          currentOffset += 16;

          // Central Directory Header (46 bytes + name + extra)
          const centralHdr = Buffer.alloc(46);
          centralHdr.writeUInt32LE(0x02014b50, 0); // signature
          centralHdr.writeUInt16LE(0x0314, 4);     // version made by: Unix OS (3) + Zip 2.0 (20)
          centralHdr.writeUInt16LE(20, 6);         // version needed
          centralHdr.writeUInt16LE(0x0808, 8);     // flags: UTF-8 | Descriptor
          centralHdr.writeUInt16LE(0, 10);         // compression: STORE
          centralHdr.writeUInt16LE(dosTime, 12);   // accurate last mod time
          centralHdr.writeUInt16LE(dosDate, 14);   // accurate last mod date
          centralHdr.writeUInt32LE(fileCrc, 16);
          centralHdr.writeUInt32LE(uncompressedSize, 20);
          centralHdr.writeUInt32LE(uncompressedSize, 24);
          centralHdr.writeUInt16LE(filenameBuf.length, 28);
          centralHdr.writeUInt16LE(extraField.length, 30); // extra length
          centralHdr.writeUInt16LE(0, 32);         // comment length
          centralHdr.writeUInt16LE(0, 34);         // disk number start
          centralHdr.writeUInt16LE(0, 36);         // internal attrs
          const unixMode = (file.mode || 0o100644);
          centralHdr.writeUInt32LE((unixMode << 16) >>> 0, 38); // external attrs: Unix permissions
          centralHdr.writeUInt32LE(localHeaderOffset, 42); // relative offset

          centralHeaders.push(Buffer.concat([centralHdr, filenameBuf, extraField]));
        }

        const centralDirData = Buffer.concat(centralHeaders);
        const centralDirSize = centralDirData.length;
        const centralDirOffset = currentOffset;

        // End of Central Directory Record (22 bytes)
        const eocd = Buffer.alloc(22);
        eocd.writeUInt32LE(0x06054b50, 0); // signature
        eocd.writeUInt16LE(0, 4);         // disk number
        eocd.writeUInt16LE(0, 6);         // start disk
        eocd.writeUInt16LE(files.length, 8); // entries on disk
        eocd.writeUInt16LE(files.length, 10); // total entries
        eocd.writeUInt32LE(centralDirSize, 12);
        eocd.writeUInt32LE(centralDirOffset, 16);
        eocd.writeUInt16LE(0, 20);        // comment length

        outStream.write(centralDirData);
        outStream.write(eocd);
        outStream.end();

        resolve({ fileCount: files.length, totalBytes: currentOffset + centralDirSize + 22 });
      }

      processFiles().catch((err) => {
        reject(err);
      });

    } catch (err) {
      reject(err);
    }
  });
}

module.exports = {
  streamZipDirectory,
  dateToDosDateTime,
  createExtendedTimestampField
};
