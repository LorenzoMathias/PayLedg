-- PayLedger — Initial Relational Schema (PostgreSQL 16)

CREATE TABLE accounts (
    id          UUID            PRIMARY KEY,
    owner_name  VARCHAR(255)    NOT NULL,
    document    VARCHAR(20)     NOT NULL,
    balance     NUMERIC(19, 2)  NOT NULL DEFAULT 0.00,
    status      VARCHAR(20)     NOT NULL DEFAULT 'ACTIVE',
    version     BIGINT          NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMPTZ     NOT NULL DEFAULT NOW(),

    CONSTRAINT uk_accounts_document UNIQUE (document),
    CONSTRAINT chk_accounts_balance_non_negative CHECK (balance >= 0),
    CONSTRAINT chk_accounts_status CHECK (status IN ('ACTIVE', 'BLOCKED'))
);

CREATE TABLE transactions (
    id                       UUID            PRIMARY KEY,
    type                     VARCHAR(20)     NOT NULL,
    status                   VARCHAR(20)     NOT NULL,
    amount                   NUMERIC(19, 2)  NOT NULL,
    source_account_id        UUID            REFERENCES accounts (id),
    target_account_id        UUID            REFERENCES accounts (id),
    reference_transaction_id UUID            REFERENCES transactions (id),
    description              VARCHAR(500),
    created_at               TIMESTAMPTZ     NOT NULL DEFAULT NOW(),

    CONSTRAINT chk_transactions_type CHECK (type IN ('DEPOSIT', 'WITHDRAWAL', 'TRANSFER', 'REVERSAL')),
    CONSTRAINT chk_transactions_status CHECK (status IN ('COMPLETED', 'FAILED')),
    CONSTRAINT chk_transactions_amount_positive CHECK (amount > 0)
);

CREATE TABLE ledger_entries (
    id              UUID            PRIMARY KEY,
    transaction_id  UUID            NOT NULL REFERENCES transactions (id),
    account_id      UUID            NOT NULL REFERENCES accounts (id),
    entry_type      VARCHAR(10)     NOT NULL,
    amount          NUMERIC(19, 2)  NOT NULL,
    balance_after   NUMERIC(19, 2)  NOT NULL,
    created_at      TIMESTAMPTZ     NOT NULL DEFAULT NOW(),

    CONSTRAINT chk_ledger_entries_entry_type CHECK (entry_type IN ('DEBIT', 'CREDIT')),
    CONSTRAINT chk_ledger_entries_amount_positive CHECK (amount > 0),
    CONSTRAINT chk_ledger_entries_balance_after_non_negative CHECK (balance_after >= 0)
);

CREATE TABLE idempotency_keys (
    key           VARCHAR(255)  PRIMARY KEY,
    request_hash  VARCHAR(64)   NOT NULL,
    http_status   INT           NOT NULL,
    response_body JSONB         NOT NULL,
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    expires_at    TIMESTAMPTZ   NOT NULL
);

-- Indexes for query performance and statements
CREATE INDEX idx_transactions_source_account_id ON transactions (source_account_id);
CREATE INDEX idx_transactions_target_account_id ON transactions (target_account_id);
CREATE INDEX idx_transactions_reference_transaction_id ON transactions (reference_transaction_id);
CREATE INDEX idx_transactions_created_at ON transactions (created_at DESC);

CREATE INDEX idx_ledger_entries_account_created_at ON ledger_entries (account_id, created_at DESC);
CREATE INDEX idx_ledger_entries_transaction_id ON ledger_entries (transaction_id);

CREATE INDEX idx_idempotency_keys_expires_at ON idempotency_keys (expires_at);
