-- Prism gateway schema. Periods are UTC calendar months, stored as CHAR(7) 'YYYY-MM'.
-- virtual_keys.created_at is required by the data model. request_logs.id is the request id.

CREATE TABLE model_prices (
    model TEXT PRIMARY KEY,
    input_per_1m NUMERIC(20, 8) NOT NULL,
    output_per_1m NUMERIC(20, 8) NOT NULL
);

CREATE TABLE virtual_keys (
    virtual_key TEXT PRIMARY KEY,
    team TEXT NOT NULL,
    monthly_budget_usd NUMERIC(20, 8) NOT NULL,
    requests_per_minute INT NOT NULL,
    tokens_per_minute INT NOT NULL,
    model_allowlist TEXT[] NOT NULL,
    cache_enabled BOOLEAN NOT NULL,
    cache_similarity_threshold DOUBLE PRECISION,
    status TEXT NOT NULL DEFAULT 'active',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE usage_periods (
    virtual_key TEXT NOT NULL REFERENCES virtual_keys (virtual_key),
    period CHAR(7) NOT NULL,
    requests BIGINT NOT NULL DEFAULT 0,
    prompt_tokens BIGINT NOT NULL DEFAULT 0,
    completion_tokens BIGINT NOT NULL DEFAULT 0,
    cost_usd NUMERIC(20, 8) NOT NULL DEFAULT 0,
    reserved_usd NUMERIC(20, 8) NOT NULL DEFAULT 0,
    cache_hits BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (virtual_key, period),
    CONSTRAINT usage_periods_period_format CHECK (period ~ '^[0-9]{4}-[0-9]{2}$')
);

CREATE TABLE rate_limit_windows (
    virtual_key TEXT NOT NULL REFERENCES virtual_keys (virtual_key),
    window_start TIMESTAMPTZ NOT NULL,
    count INT NOT NULL,
    PRIMARY KEY (virtual_key, window_start)
);

CREATE TABLE request_logs (
    id BIGSERIAL PRIMARY KEY,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    virtual_key TEXT,
    requested_model TEXT,
    resolved_model TEXT,
    provider TEXT,
    status_code INT,
    outcome TEXT,
    prompt_tokens BIGINT,
    completion_tokens BIGINT,
    cost_usd NUMERIC(20, 8),
    cache_result TEXT,
    fallback BOOLEAN,
    retries INT,
    attempt_trail JSONB,
    routed_tier TEXT,
    routed_reason TEXT,
    latency_ms INT,
    error_code TEXT
);

CREATE INDEX request_logs_virtual_key_created_at_idx
    ON request_logs (virtual_key, created_at DESC);

CREATE INDEX request_logs_created_at_idx
    ON request_logs (created_at DESC);

CREATE TABLE cache_entries (
    id BIGSERIAL PRIMARY KEY,
    virtual_key TEXT NOT NULL REFERENCES virtual_keys (virtual_key),
    model TEXT NOT NULL,
    prefix_hash TEXT,
    embedding BYTEA,
    response JSONB,
    prompt_tokens BIGINT,
    completion_tokens BIGINT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ,
    hit_count BIGINT NOT NULL DEFAULT 0
);

CREATE INDEX cache_entries_lookup_idx
    ON cache_entries (virtual_key, model, prefix_hash, expires_at);
