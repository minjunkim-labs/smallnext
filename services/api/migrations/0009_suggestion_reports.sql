-- In-app reports of AI suggestions. Only the reported text, its kind, the chosen reason and the UTC day.
-- No goal, UID, user hash or token. Rows expire after 90 days.
CREATE TABLE ai_suggestion_reports (
    id BIGSERIAL PRIMARY KEY,
    reported_on DATE NOT NULL DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date,
    kind TEXT NOT NULL CHECK (kind IN ('action', 'question', 'completion_criteria', 'notice')),
    reason TEXT NOT NULL CHECK (reason IN ('harmful', 'offensive', 'wrong', 'other')),
    text TEXT NOT NULL CHECK (char_length(text) BETWEEN 1 AND 2000)
);
CREATE INDEX ai_suggestion_reports_reported_on ON ai_suggestion_reports (reported_on);

ALTER TABLE ai_suggestion_reports ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON ai_suggestion_reports FROM PUBLIC;
REVOKE ALL ON SEQUENCE ai_suggestion_reports_id_seq FROM PUBLIC;

DO $$
DECLARE client_role TEXT;
BEGIN
    FOREACH client_role IN ARRAY ARRAY['anon', 'authenticated', 'service_role', 'smallnext_backup'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = client_role) THEN
            EXECUTE format('REVOKE ALL ON TABLE ai_suggestion_reports FROM %I', client_role);
            EXECUTE format('REVOKE ALL ON SEQUENCE ai_suggestion_reports_id_seq FROM %I', client_role);
        END IF;
    END LOOP;
END;
$$;

-- A stored report never changes. DELETE is for the expiry purge.
GRANT SELECT, INSERT, DELETE ON ai_suggestion_reports TO smallnext_api;
GRANT USAGE ON SEQUENCE ai_suggestion_reports_id_seq TO smallnext_api;
CREATE POLICY smallnext_api_suggestion_reports ON ai_suggestion_reports TO smallnext_api
    USING (TRUE) WITH CHECK (TRUE);
