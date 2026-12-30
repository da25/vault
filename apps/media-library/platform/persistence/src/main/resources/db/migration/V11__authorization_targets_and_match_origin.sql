ALTER TABLE account_authorization
    ADD COLUMN target_id uuid REFERENCES linked_account(id) ON DELETE CASCADE,
    ADD COLUMN target_generation uuid,
    ADD CONSTRAINT target_requires_generation CHECK ((target_id IS NULL) = (target_generation IS NULL)),
    ADD CONSTRAINT receipt_matches_target CHECK (target_id IS NULL OR account_id IS NULL OR target_id = account_id);

CREATE INDEX account_authorization_target_idx ON account_authorization(target_id) WHERE target_id IS NOT NULL;

ALTER TABLE entry_identification ADD COLUMN reused boolean NOT NULL DEFAULT false;
UPDATE entry_identification SET reused = true
WHERE evidence_summary = 'Matched by info-hash consensus from existing identification';
