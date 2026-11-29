'use strict';

/**
 * Migration 003: Transfer Vault Schema
 * Creates table for temporary offline/async drop-box transfers with claim codes.
 */
module.exports = {
  version: 3,
  name: '003_transfer_vault_schema',
  up: (db) => {
    db.exec(`
      CREATE TABLE IF NOT EXISTS vault_shares (
        id TEXT PRIMARY KEY,
        code TEXT UNIQUE NOT NULL COLLATE NOCASE,
        original_name TEXT NOT NULL,
        stored_filename TEXT NOT NULL,
        file_path TEXT NOT NULL,
        mime_type TEXT,
        file_size INTEGER NOT NULL DEFAULT 0,
        pin_hash TEXT,
        salt TEXT,
        max_downloads INTEGER NOT NULL DEFAULT 1,
        download_count INTEGER NOT NULL DEFAULT 0,
        sender_device TEXT,
        created_at INTEGER NOT NULL,
        expires_at INTEGER NOT NULL
      );

      CREATE INDEX IF NOT EXISTS idx_vault_shares_code ON vault_shares(code);
      CREATE INDEX IF NOT EXISTS idx_vault_shares_expires_at ON vault_shares(expires_at);
    `);
  },
  down: (db) => {
    db.exec(`
      DROP TABLE IF EXISTS vault_shares;
    `);
  }
};
