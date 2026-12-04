CREATE TABLE participants (
    id UUID PRIMARY KEY,
    code VARCHAR(40) NOT NULL UNIQUE
);

CREATE TABLE accounts (
    id UUID PRIMARY KEY,
    participant_id UUID NOT NULL REFERENCES participants(id),
    name VARCHAR(120) NOT NULL,
    currency VARCHAR(3) NOT NULL CHECK (currency = 'INR'),
    balance NUMERIC(19,2) NOT NULL,
    reserved_balance NUMERIC(19,2) NOT NULL DEFAULT 0,
    version BIGINT NOT NULL DEFAULT 0,
    CHECK (reserved_balance >= 0),
    CHECK (balance - reserved_balance >= 0 OR name = 'SYSTEM_EQUITY')
);

CREATE TABLE payments (
    id UUID PRIMARY KEY,
    idempotency_key VARCHAR(200) NOT NULL UNIQUE,
    source_account_id UUID NOT NULL REFERENCES accounts(id),
    destination_account_id UUID NOT NULL REFERENCES accounts(id),
    amount NUMERIC(19,2) NOT NULL CHECK (amount > 0),
    fee NUMERIC(19,2) NOT NULL CHECK (fee > 0),
    currency VARCHAR(3) NOT NULL CHECK (currency = 'INR'),
    fee_policy_version VARCHAR(80) NOT NULL,
    status VARCHAR(20) NOT NULL,
    external_payment_id VARCHAR(100) NOT NULL UNIQUE,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CHECK (source_account_id <> destination_account_id)
);

CREATE TABLE payment_timeline (
    id BIGSERIAL PRIMARY KEY,
    payment_id UUID NOT NULL REFERENCES payments(id),
    status VARCHAR(20) NOT NULL,
    reason VARCHAR(500),
    occurred_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_payment_timeline_payment ON payment_timeline(payment_id, occurred_at);

CREATE TABLE journal_transactions (
    id UUID PRIMARY KEY,
    payment_id UUID REFERENCES payments(id),
    type VARCHAR(20) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE ledger_entries (
    id UUID PRIMARY KEY,
    journal_id UUID NOT NULL REFERENCES journal_transactions(id),
    account_id UUID NOT NULL REFERENCES accounts(id),
    direction VARCHAR(10) NOT NULL,
    amount NUMERIC(19,2) NOT NULL CHECK (amount > 0),
    currency VARCHAR(3) NOT NULL CHECK (currency = 'INR'),
    created_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_ledger_account ON ledger_entries(account_id, created_at);

CREATE TABLE reversals (
    id UUID PRIMARY KEY,
    payment_id UUID NOT NULL UNIQUE REFERENCES payments(id),
    idempotency_key VARCHAR(200) NOT NULL UNIQUE,
    journal_id UUID NOT NULL REFERENCES journal_transactions(id),
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE audit_records (
    id BIGSERIAL PRIMARY KEY,
    action VARCHAR(100) NOT NULL,
    aggregate_type VARCHAR(50) NOT NULL,
    aggregate_id VARCHAR(100) NOT NULL,
    operator_name VARCHAR(100) NOT NULL,
    details TEXT,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE outbox_events (
    id UUID PRIMARY KEY,
    event_type VARCHAR(100) NOT NULL,
    event_version INTEGER NOT NULL,
    aggregate_id UUID NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    correlation_id VARCHAR(100) NOT NULL,
    payload TEXT NOT NULL,
    topic VARCHAR(150) NOT NULL,
    published_at TIMESTAMPTZ,
    attempts INTEGER NOT NULL DEFAULT 0,
    last_error VARCHAR(1000)
);
CREATE INDEX idx_outbox_pending ON outbox_events(published_at, occurred_at);

CREATE TABLE processed_events (
    event_id UUID PRIMARY KEY,
    processed_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE settlement_windows (
    id UUID PRIMARY KEY,
    business_date DATE NOT NULL,
    currency VARCHAR(3) NOT NULL CHECK (currency = 'INR'),
    status VARCHAR(20) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    closed_at TIMESTAMPTZ,
    UNIQUE (business_date, currency)
);

CREATE TABLE settlement_positions (
    id UUID PRIMARY KEY,
    window_id UUID NOT NULL REFERENCES settlement_windows(id),
    participant_code VARCHAR(40) NOT NULL,
    net_amount NUMERIC(19,2) NOT NULL,
    currency VARCHAR(3) NOT NULL,
    UNIQUE (window_id, participant_code)
);

CREATE TABLE reconciliation_runs (
    id UUID PRIMARY KEY,
    input_hash VARCHAR(64) NOT NULL UNIQUE,
    settlement_date DATE NOT NULL,
    row_count INTEGER NOT NULL,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE reconciliation_breaks (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES reconciliation_runs(id),
    payment_id UUID REFERENCES payments(id),
    external_payment_id VARCHAR(100),
    break_type VARCHAR(50) NOT NULL,
    details VARCHAR(1000) NOT NULL,
    status VARCHAR(20) NOT NULL,
    dedupe_key VARCHAR(250) NOT NULL UNIQUE,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE break_resolutions (
    id UUID PRIMARY KEY,
    break_id UUID NOT NULL REFERENCES reconciliation_breaks(id),
    resolution VARCHAR(100) NOT NULL,
    note VARCHAR(1000) NOT NULL,
    operator_name VARCHAR(100) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL
);

INSERT INTO participants(id, code) VALUES
('00000000-0000-0000-0000-0000000000a1', 'BANK_A'),
('00000000-0000-0000-0000-0000000000b1', 'BANK_B');

INSERT INTO accounts(id, participant_id, name, currency, balance, reserved_balance) VALUES
('00000000-0000-0000-0000-000000000101', '00000000-0000-0000-0000-0000000000a1', 'BANK_A_DEMO', 'INR', 10000.00, 0),
('00000000-0000-0000-0000-000000000201', '00000000-0000-0000-0000-0000000000b1', 'BANK_B_DEMO', 'INR', 10000.00, 0),
('00000000-0000-0000-0000-000000000999', '00000000-0000-0000-0000-0000000000a1', 'FEE_REVENUE', 'INR', 0.00, 0),
('00000000-0000-0000-0000-000000000998', '00000000-0000-0000-0000-0000000000a1', 'SYSTEM_EQUITY', 'INR', -20000.00, 0);

INSERT INTO journal_transactions(id, payment_id, type, created_at) VALUES
('00000000-0000-0000-0000-000000000001', NULL, 'OPENING', now());

INSERT INTO ledger_entries(id, journal_id, account_id, direction, amount, currency, created_at) VALUES
('00000000-0000-0000-0000-000000000011', '00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000998', 'DEBIT', 20000.00, 'INR', now()),
('00000000-0000-0000-0000-000000000012', '00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000101', 'CREDIT', 10000.00, 'INR', now()),
('00000000-0000-0000-0000-000000000013', '00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000201', 'CREDIT', 10000.00, 'INR', now());
