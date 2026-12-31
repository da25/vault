-- Speeds up info-hash consensus lookups during identification.
CREATE INDEX debrid_entry_lower_hash_idx ON debrid_entry (lower(hash));
