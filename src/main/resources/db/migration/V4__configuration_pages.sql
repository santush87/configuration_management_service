-- Support the default stable ordering on the most common filtered pages.
CREATE INDEX idx_config_environment_id ON config_entries (environment, id);
CREATE INDEX idx_config_application_id ON config_entries (application, id);
CREATE INDEX idx_config_app_env_id ON config_entries (application, environment, id);
DROP INDEX idx_config_environment;
DROP INDEX idx_config_app_env;
