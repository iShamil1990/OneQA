-- Existing references remain valid without a payload. Keep file bytes out of
-- the scenario list and diagnosis queries.
ALTER TABLE vanessa_artifacts ADD COLUMN content BYTEA;
ALTER TABLE vanessa_artifacts ADD CONSTRAINT vanessa_artifact_content_check CHECK (
    content IS NULL OR (kind IN ('SCREENSHOT', 'LOG') AND octet_length(content) BETWEEN 1 AND 2097152)
);
CREATE INDEX idx_vanessa_artifacts_scenario ON vanessa_artifacts(scenario_id);
