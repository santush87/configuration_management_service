CREATE TABLE config_entries (
    id BIGSERIAL PRIMARY KEY,
    application VARCHAR(100) NOT NULL,
    environment VARCHAR(50) NOT NULL,
    config_key VARCHAR(150) NOT NULL,
    config_value TEXT NOT NULL,
    version BIGINT,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uk_config_entry_key UNIQUE (application, environment, config_key)
);

CREATE INDEX idx_config_app_env ON config_entries (application, environment);
CREATE INDEX idx_config_key ON config_entries (config_key);
