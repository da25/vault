-- Reauthorization retains the same account. Never choose between existing duplicates.
CREATE UNIQUE INDEX linked_account_single_simkl
    ON linked_account (user_id, provider)
    WHERE provider = 'simkl';
