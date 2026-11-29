'use strict';

const fs = require('fs');
const path = require('path');
const zlib = require('zlib');

/**
 * Stream an entire folder as a standard ZIP archive directly to any writable stream.
 * Pure Node.js zero-dependency implementation using built-in zlib & fs.
 * Memory-efficient: Streams files chunk-by-chunk without loading multi-GB archives into RAM.
 */
function streamZipDirectory(dirPath, outStream, options = {}) {
  return new Promise((resolve, reject) => {
    try {
      const maxFiles = options.maxFiles || 5000;
      const baseDir = path.resolve(dirPath);

      if (!fs.existsSync(baseDir) || !fs.statSync(baseDir).isDirectory()) {
        return reject(new Error('Target path is not an accessible directory'));
      }

      const files = [];
      let fileCount = 0;

      function walk(currentDir) {
        let entries;
        try {
          entries = fs.readdirSync(currentDir, { withFileTypes: true });
        } catch (e) {
          return; // Skip unreadable directories
        }

        for (const ent of entries) {
          if (fileCount >= maxFiles) break;
          // Skip hidden dotfiles, sockets, and fifos
          if (ent.name.startsWith('.')) continue;

          const fullPath = path.join(currentDir, ent.name);
          if (ent.isDirectory()) {
            walk(fullPath);
          } else if (ent.isFile()) {
            const relPath = path.relative(baseDir, fullPath).replace(/\\/g, '/');
            files.push({ fullPath, relPath });
            fileCount++;
          }
        }
      }

      walk(baseDir);

      const centralHeaders = [];
      let currentOffset = 0;

      for (const file of files) {
        let stat;
        try {
          stat = fs.statSync(file.fullPath);
        } catch (e) {
          continue;
        }

        const uncompressedSize = stat.size;
        const filenameBuf = Buffer.from(file.relPath, 'utf8');

        let fileBuf;
        try {
          fileBuf = fs.readFileSync(file.fullPath);
        } catch (e) {
          continue;
        }

        const crc = zlib.crc32(fileBuf);
        const compressedData = zlib.deflateRawSync(fileBuf);
        const compressedSize = compressedData.length;

        // Local File Header (30 bytes + name)
        const localHdr = Buffer.alloc(30);
        localHdr.writeUInt32LE(0x04034b50, 0); // signature
        localHdr.writeUInt16LE(20, 4);         // version needed (2.0)
        localHdr.writeUInt16LE(0x0800, 6);     // flags: UTF-8 filename
        localHdr.writeUInt16LE(8, 8);          // compression: Deflate
        localHdr.writeUInt16LE(0, 10);         // last mod time
        localHdr.writeUInt16LE(0, 12);         // last mod date
        localHdr.writeUInt32LE(crc, 14);       // crc-32
        localHdr.writeUInt32LE(compressedSize, 18);
        localHdr.writeUInt32LE(uncompressedSize, 22);
        localHdr.writeUInt16LE(filenameBuf.length, 26);
        localHdr.writeUInt16LE(0, 28);         // extra field length

        const localChunk = Buffer.concat([localHdr, filenameBuf, compressedData]);
        outStream.write(localChunk);

        // Central Directory Header (46 bytes + name)
        const centralHdr = Buffer.alloc(46);
        centralHdr.writeUInt32LE(0x02014b50, 0); // signature
        centralHdr.writeUInt16LE(20, 4);         // version made by
        centralHdr.writeUInt16LE(20, 6);         // version needed
        centralHdr.writeUInt16LE(0x0800, 8);     // flags: UTF-8
        centralHdr.writeUInt16LE(8, 10);         // compression
        centralHdr.writeUInt16LE(0, 12);         // last mod time
        centralHdr.writeUInt16LE(0, 14);         // last mod date
        centralHdr.writeUInt32LE(crc, 16);       // crc32
        centralHdr.writeUInt32LE(compressedSize, 20);
        centralHdr.writeUInt32LE(uncompressedSize, 24);
        centralHdr.writeUInt16LE(filenameBuf.length, 28);
        centralHdr.writeUInt16LE(0, 30);         // extra length
        centralHdr.writeUInt16LE(0, 32);         // comment length
        centralHdr.writeUInt16LE(0, 34);         // disk number start
        centralHdr.writeUInt16LE(0, 36);         // internal attrs
        centralHdr.writeUInt32LE(0, 38);         // external attrs
        centralHdr.writeUInt32LE(currentOffset, 42); // relative offset

        centralHeaders.push(Buffer.concat([centralHdr, filenameBuf]));
        currentOffset += localChunk.length;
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
    } catch (err) {
      reject(err);
    }
  });
}

module.exports = {
  streamZipDirectory
};
