CREATE TABLE accounts (
    id          UUID PRIMARY KEY,
    code        VARCHAR(40)  NOT NULL,
    name        VARCHAR(200) NOT NULL,
    type        VARCHAR(16)  NOT NULL CHECK (type IN ('ASSET', 'LIABILITY', 'EQUITY', 'INCOME', 'EXPENSE')),
    currency    CHAR(3)      NOT NULL,
    status      VARCHAR(16)  NOT NULL CHECK (status IN ('ACTIVE', 'CLOSED')),
    parent_id   UUID REFERENCES accounts (id),
    version     BIGINT       NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ  NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL,
    CONSTRAINT accounts_code_key UNIQUE (code)
);

CREATE INDEX accounts_parent_idx ON accounts (parent_id) WHERE parent_id IS NOT NULL;

CREATE TABLE journal_entries (
    id                  UUID PRIMARY KEY,
    entry_no            BIGINT GENERATED ALWAYS AS IDENTITY,
    entry_date          DATE         NOT NULL,
    description         VARCHAR(500) NOT NULL,
    reference           VARCHAR(100),
    functional_currency CHAR(3)      NOT NULL,
    reversal_of         UUID REFERENCES journal_entries (id),
    posted_at           TIMESTAMPTZ  NOT NULL,
    CONSTRAINT journal_entries_entry_no_key UNIQUE (entry_no),
    -- note: an entry may be reversed at most once; enforced here so concurrent reversals cannot both win
    CONSTRAINT journal_entries_reversal_of_key UNIQUE (reversal_of)
);

CREATE INDEX journal_entries_date_idx ON journal_entries (entry_date, entry_no);

CREATE TABLE journal_lines (
    entry_id          UUID           NOT NULL REFERENCES journal_entries (id),
    line_no           INT            NOT NULL,
    account_id        UUID           NOT NULL REFERENCES accounts (id),
    side              VARCHAR(6)     NOT NULL CHECK (side IN ('DEBIT', 'CREDIT')),
    amount            NUMERIC(30, 4) NOT NULL CHECK (amount >= 0),
    currency          CHAR(3)        NOT NULL,
    functional_amount NUMERIC(30, 4) NOT NULL CHECK (functional_amount >= 0),
    fx_rate           NUMERIC(40, 20) NOT NULL,
    memo              VARCHAR(200),
    PRIMARY KEY (entry_id, line_no)
);

CREATE INDEX journal_lines_account_idx ON journal_lines (account_id, entry_id);

CREATE TABLE fx_rates (
    base           CHAR(3)         NOT NULL,
    quote          CHAR(3)         NOT NULL,
    effective_date DATE            NOT NULL,
    rate           NUMERIC(40, 20) NOT NULL CHECK (rate > 0),
    created_at     TIMESTAMPTZ     NOT NULL,
    PRIMARY KEY (base, quote, effective_date),
    CHECK (base <> quote)
);

CREATE TABLE accounting_periods (
    period           CHAR(7)     PRIMARY KEY,
    status           VARCHAR(16) NOT NULL CHECK (status IN ('OPEN', 'CLOSED')),
    closed_at        TIMESTAMPTZ,
    closing_entry_id UUID REFERENCES journal_entries (id),
    version          BIGINT      NOT NULL DEFAULT 0
);

CREATE TABLE idempotency_keys (
    idempotency_key VARCHAR(255) PRIMARY KEY,
    request_hash    CHAR(64)     NOT NULL,
    entry_id        UUID         NOT NULL REFERENCES journal_entries (id),
    created_at      TIMESTAMPTZ  NOT NULL
);
