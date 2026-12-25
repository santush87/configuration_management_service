UPDATE config_entries SET version = 0 WHERE version IS NULL;
ALTER TABLE config_entries ALTER COLUMN version SET NOT NULL;

CREATE INDEX idx_config_environment ON config_entries (environment);
