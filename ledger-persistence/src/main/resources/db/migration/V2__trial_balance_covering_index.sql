-- Balance and trial-balance queries aggregate lines by account and side up to a date;
-- the covering index lets Postgres answer them from the index alone.
CREATE INDEX journal_lines_account_side_cover_idx
    ON journal_lines (account_id, side) INCLUDE (amount, functional_amount, entry_id);
