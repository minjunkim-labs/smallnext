-- Deletes up to 100 anonymous accounts unused for 180 days and returns how many. Auth cascades their sessions.
-- The last use is the latest session creation or refresh, or the sign-up when no session is newer.
-- users.last_sign_in_at stays at the sign-up for an anonymous account. sessions.refreshed_at has no time zone and holds UTC.
-- GREATEST skips NULL. An account without any date is kept.
-- row_security = off: an owner that RLS hides sessions from gets an error instead of deleting accounts in use.
-- Dynamic SQL keeps migrations compatible with ordinary PostgreSQL, where nothing is deleted.
CREATE FUNCTION smallnext_purge_unused_anonymous_users()
RETURNS BIGINT LANGUAGE plpgsql SECURITY DEFINER
SET search_path = '' SET lock_timeout = '5s' SET row_security = off AS $$
DECLARE deleted BIGINT;
BEGIN
    IF to_regclass('auth.users') IS NULL OR to_regclass('auth.sessions') IS NULL THEN
        RETURN 0;
    END IF;
    EXECUTE 'WITH removed AS (
        DELETE FROM auth.users WHERE id IN (
            SELECT u.id FROM auth.users u
            WHERE u.is_anonymous IS TRUE
              AND GREATEST(u.created_at, u.last_sign_in_at) < CURRENT_TIMESTAMP - INTERVAL ''180 days''
              AND NOT EXISTS (
                  SELECT 1 FROM auth.sessions s
                  WHERE s.user_id = u.id
                    AND GREATEST(s.created_at, s.updated_at, s.refreshed_at AT TIME ZONE ''UTC'')
                        >= CURRENT_TIMESTAMP - INTERVAL ''180 days''
              )
            LIMIT 100
        ) RETURNING 1
    ) SELECT count(*) FROM removed' INTO deleted;
    RETURN deleted;
END;
$$;
REVOKE ALL ON FUNCTION smallnext_purge_unused_anonymous_users() FROM PUBLIC;

DO $$
DECLARE client_role TEXT;
BEGIN
    FOREACH client_role IN ARRAY ARRAY['anon', 'authenticated', 'service_role', 'smallnext_backup'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = client_role) THEN
            EXECUTE format('REVOKE ALL ON FUNCTION smallnext_purge_unused_anonymous_users() FROM %I', client_role);
        END IF;
    END LOOP;
END;
$$;
GRANT EXECUTE ON FUNCTION smallnext_purge_unused_anonymous_users() TO smallnext_api;
