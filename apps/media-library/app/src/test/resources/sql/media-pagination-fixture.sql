-- Deterministic fixture for read-model keyset pagination tests (fixed UUIDv7 IDs and UTC timestamps).

INSERT INTO app_user (id, email, display_name)
VALUES ('0194b8a0-0000-7000-8000-000000000001', 'google-42@example.test', 'google-42');

INSERT INTO login_identity (id, user_id, issuer, subject, email)
VALUES (
    '0194b8a0-0000-7000-8000-000000000002',
    '0194b8a0-0000-7000-8000-000000000001',
    'https://accounts.google.com',
    'google-42',
    'google-42@example.test'
);

INSERT INTO linked_account (id, user_id, provider, external_account_id, credentials, authorization_generation)
VALUES (
    '0194b8a0-0000-7000-8000-000000000010',
    '0194b8a0-0000-7000-8000-000000000001',
    'real_debrid',
    '42',
    E'\\x00',
    '0194b8a0-0000-7000-8000-000000000011'
);

INSERT INTO inventory_sync (account_id)
VALUES ('0194b8a0-0000-7000-8000-000000000010');

-- Three canonical movies: Charlie (oldest), Alpha (middle), Bravo (most recent).
INSERT INTO media (id, type, title, year) VALUES
    ('0194b8a0-0000-7000-8000-000000000101', 'movie', 'Charlie', 2025),
    ('0194b8a0-0000-7000-8000-000000000102', 'movie', 'Alpha',   2025),
    ('0194b8a0-0000-7000-8000-000000000103', 'movie', 'Bravo',   2025);

INSERT INTO media_external_id (media_id, source, external_id) VALUES
    ('0194b8a0-0000-7000-8000-000000000101', 'tmdb', '1'),
    ('0194b8a0-0000-7000-8000-000000000102', 'tmdb', '2'),
    ('0194b8a0-0000-7000-8000-000000000103', 'tmdb', '3');

-- Linked entries (Charlie has 3 entries of distinct sizes for entry-list pagination).
INSERT INTO inventory_entry (id, account_id, source_id, name, hash, size_bytes, status, added_at) VALUES
    ('0194b8a0-0000-7000-8000-000000000201', '0194b8a0-0000-7000-8000-000000000010', 'src-c1', 'Charlie 1080p', '0123456789012345678901234567890123456781', 1000, 'downloaded', '2026-01-01T00:00:10Z'),
    ('0194b8a0-0000-7000-8000-000000000202', '0194b8a0-0000-7000-8000-000000000010', 'src-c2', 'Charlie 4K',    '0123456789012345678901234567890123456782', 5000, 'downloaded', '2026-01-01T00:00:11Z'),
    ('0194b8a0-0000-7000-8000-000000000203', '0194b8a0-0000-7000-8000-000000000010', 'src-c3', 'Charlie Remux', '0123456789012345678901234567890123456783', 9000, 'downloaded', '2026-01-01T00:00:12Z'),
    ('0194b8a0-0000-7000-8000-000000000204', '0194b8a0-0000-7000-8000-000000000010', 'src-a1', 'Alpha',         '0123456789012345678901234567890123456784', 2000, 'downloaded', '2026-01-01T00:00:20Z'),
    ('0194b8a0-0000-7000-8000-000000000205', '0194b8a0-0000-7000-8000-000000000010', 'src-b1', 'Bravo',         '0123456789012345678901234567890123456785', 3000, 'downloaded', '2026-01-01T00:00:30Z');

INSERT INTO entry_identification (entry_id, media_id, scan_epoch, model, prompt_version, evidence_summary) VALUES
    ('0194b8a0-0000-7000-8000-000000000201', '0194b8a0-0000-7000-8000-000000000101', 1, 'test-model', 'v4', 'synthetic'),
    ('0194b8a0-0000-7000-8000-000000000202', '0194b8a0-0000-7000-8000-000000000101', 1, 'test-model', 'v4', 'synthetic'),
    ('0194b8a0-0000-7000-8000-000000000203', '0194b8a0-0000-7000-8000-000000000101', 1, 'test-model', 'v4', 'synthetic'),
    ('0194b8a0-0000-7000-8000-000000000204', '0194b8a0-0000-7000-8000-000000000102', 1, 'test-model', 'v4', 'synthetic'),
    ('0194b8a0-0000-7000-8000-000000000205', '0194b8a0-0000-7000-8000-000000000103', 1, 'test-model', 'v4', 'synthetic');

-- Three unlinked entries for /api/entries/unlinked pagination.
INSERT INTO inventory_entry (id, account_id, source_id, name, hash, size_bytes, status, added_at) VALUES
    ('0194b8a0-0000-7000-8000-000000000301', '0194b8a0-0000-7000-8000-000000000010', 'src-u1', 'Unlinked Small',  '1123456789012345678901234567890123456781', 100, 'downloaded', '2026-01-01T00:01:00Z'),
    ('0194b8a0-0000-7000-8000-000000000302', '0194b8a0-0000-7000-8000-000000000010', 'src-u2', 'Unlinked Medium', '1123456789012345678901234567890123456782', 500, 'downloaded', '2026-01-01T00:01:01Z'),
    ('0194b8a0-0000-7000-8000-000000000303', '0194b8a0-0000-7000-8000-000000000010', 'src-u3', 'Unlinked Large',  '1123456789012345678901234567890123456783', 900, 'downloaded', '2026-01-01T00:01:02Z');
