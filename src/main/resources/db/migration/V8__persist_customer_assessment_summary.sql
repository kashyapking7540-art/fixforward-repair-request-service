ALTER TABLE repair_requests
    ADD COLUMN assessment_schema_version VARCHAR(20),
    ADD COLUMN assessment_payload JSONB,
    ADD COLUMN assessment_generated_at TIMESTAMP WITH TIME ZONE,
    ADD CONSTRAINT ck_repair_requests_assessment_complete CHECK (
        (
            assessment_id IS NULL
            AND assessment_schema_version IS NULL
            AND assessment_payload IS NULL
            AND assessment_generated_at IS NULL
        )
        OR (
            assessment_id IS NOT NULL
            AND assessment_schema_version IS NOT NULL
            AND length(btrim(assessment_schema_version)) > 0
            AND assessment_payload IS NOT NULL
            AND jsonb_typeof(assessment_payload) = 'object'
            AND assessment_generated_at IS NOT NULL
        )
    );
