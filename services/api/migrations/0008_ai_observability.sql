-- Stage timings, failure reasons and rejection counts for finding bottlenecks.
-- Fixed enum strings, durations and counts only. No UID, user hash, goal, response, token or IP.
-- Nullable additions: an earlier image keeps inserting and updating rows after a rollback.
ALTER TABLE ai_request_metrics
    ADD COLUMN auth_ms BIGINT CHECK (auth_ms >= 0),
    ADD COLUMN queue_ms BIGINT CHECK (queue_ms >= 0),
    ADD COLUMN reserve_ms BIGINT CHECK (reserve_ms >= 0),
    ADD COLUMN generate_ms BIGINT CHECK (generate_ms >= 0),
    ADD COLUMN check_ms BIGINT CHECK (check_ms >= 0),
    -- The model role that failed, or that was running when the request was cancelled.
    ADD COLUMN failed_role TEXT CHECK (failed_role IN ('generate', 'check')),
    ADD COLUMN failure TEXT,
    ADD COLUMN generate_input_tokens BIGINT CHECK (generate_input_tokens >= 0),
    ADD COLUMN generate_output_tokens BIGINT CHECK (generate_output_tokens >= 0),
    ADD COLUMN generate_thinking_tokens BIGINT CHECK (generate_thinking_tokens >= 0),
    ADD COLUMN check_input_tokens BIGINT CHECK (check_input_tokens >= 0),
    ADD COLUMN check_output_tokens BIGINT CHECK (check_output_tokens >= 0),
    ADD COLUMN check_thinking_tokens BIGINT CHECK (check_thinking_tokens >= 0);

-- Requests refused before a reservation, counted per five-minute bucket. Rows expire after 90 days.
CREATE TABLE ai_rejections (
    bucket_start TIMESTAMPTZ NOT NULL,
    reason TEXT NOT NULL,
    count BIGINT NOT NULL CHECK (count > 0),
    PRIMARY KEY (bucket_start, reason)
);

ALTER TABLE ai_rejections ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON ai_rejections FROM PUBLIC;

DO $$
DECLARE client_role TEXT;
BEGIN
    FOREACH client_role IN ARRAY ARRAY['anon', 'authenticated', 'service_role', 'smallnext_backup'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = client_role) THEN
            EXECUTE format('REVOKE ALL ON TABLE ai_rejections FROM %I', client_role);
        END IF;
    END LOOP;
END;
$$;

GRANT SELECT, INSERT, UPDATE, DELETE ON ai_rejections TO smallnext_api;
CREATE POLICY smallnext_api_rejections ON ai_rejections TO smallnext_api
    USING (TRUE) WITH CHECK (TRUE);
