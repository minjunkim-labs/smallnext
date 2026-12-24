use smallnext_api::user_ai::budget::purge_unused_accounts;
use sqlx::{PgPool, postgres::PgPoolOptions};

async fn delete(pool: &PgPool, user: &str) -> Result<bool, sqlx::Error> {
    sqlx::query_scalar("SELECT smallnext_delete_anonymous_user($1)")
        .bind(user)
        .fetch_one(pool)
        .await
}

async fn active(pool: &PgPool, user: &str, session: &str) -> bool {
    sqlx::query_scalar("SELECT smallnext_session_active($1,$2)")
        .bind(user)
        .bind(session)
        .fetch_one(pool)
        .await
        .unwrap()
}

/// Purges as the API role. Column types follow the Supabase Auth migrations: every date is nullable
/// and only `refreshed_at` has no time zone.
async fn unused_accounts_expire_after_180_days(admin: &PgPool, pool: &PgPool, api: &PgPool) {
    // name, is_anonymous, account age, then the ages of each session (created, updated, refreshed), kept.
    type Session = (Option<i32>, Option<i32>, Option<i32>);
    type Case = (
        &'static str,
        Option<bool>,
        Option<i32>,
        &'static [Session],
        bool,
    );
    let cases: [Case; 14] = [
        (
            "new account without a session",
            Some(true),
            Some(0),
            &[],
            true,
        ),
        (
            "179 days without a session",
            Some(true),
            Some(179),
            &[],
            true,
        ),
        (
            "181 days without a session",
            Some(true),
            Some(181),
            &[],
            false,
        ),
        ("no date at all", Some(true), None, &[], true),
        (
            "refreshed 179 days ago",
            Some(true),
            Some(400),
            &[(Some(400), Some(400), Some(179))],
            true,
        ),
        (
            "refreshed 181 days ago",
            Some(true),
            Some(400),
            &[(Some(400), Some(400), Some(181))],
            false,
        ),
        (
            "never refreshed, session 179 days old",
            Some(true),
            Some(400),
            &[(Some(179), None, None)],
            true,
        ),
        (
            "never refreshed, session 181 days old",
            Some(true),
            Some(400),
            &[(Some(181), Some(181), None)],
            false,
        ),
        (
            "session updated 179 days ago",
            Some(true),
            Some(400),
            &[(Some(400), Some(179), None)],
            true,
        ),
        (
            "session without dates",
            Some(true),
            Some(181),
            &[(None, None, None)],
            false,
        ),
        (
            "one of two sessions is recent",
            Some(true),
            Some(400),
            &[(Some(400), Some(400), Some(300)), (Some(9), Some(9), None)],
            true,
        ),
        ("permanent account", Some(false), Some(400), &[], true),
        ("unknown account type", None, Some(400), &[], true),
        (
            "permanent account with an old session",
            Some(false),
            Some(400),
            &[(Some(400), Some(400), Some(400))],
            true,
        ),
    ];
    let mut ids = Vec::new();
    for (name, anonymous, age, sessions, kept) in cases {
        let id: String = sqlx::query_scalar(
            "INSERT INTO auth.users(id,is_anonymous,created_at,last_sign_in_at)
             SELECT gen_random_uuid(),$1,t,t FROM (SELECT now()-make_interval(days => $2) AS t) d RETURNING id::text",
        )
        .bind(anonymous)
        .bind(age)
        .fetch_one(admin)
        .await
        .unwrap();
        for (created, updated, refreshed) in sessions {
            sqlx::query(
                "INSERT INTO auth.sessions(id,user_id,created_at,updated_at,refreshed_at) VALUES(gen_random_uuid(),$1::uuid,
                 now()-make_interval(days => $2),now()-make_interval(days => $3),(now()-make_interval(days => $4)) AT TIME ZONE 'UTC')",
            )
            .bind(&id)
            .bind(created)
            .bind(updated)
            .bind(refreshed)
            .execute(admin)
            .await
            .unwrap();
        }
        ids.push((name, id, kept));
    }
    // A later sign-in counts even when the account is old.
    let signed_in: String = sqlx::query_scalar("INSERT INTO auth.users(id,is_anonymous,created_at,last_sign_in_at) VALUES(gen_random_uuid(),TRUE,now()-interval '400 days',now()-interval '179 days') RETURNING id::text")
        .fetch_one(admin).await.unwrap();
    ids.push(("signed in 179 days ago", signed_in, true));
    assert_eq!(purge_unused_accounts(api).await.unwrap(), 4);
    for (name, id, kept) in &ids {
        let exists: bool =
            sqlx::query_scalar("SELECT EXISTS(SELECT 1 FROM auth.users WHERE id=$1::uuid)")
                .bind(id)
                .fetch_one(admin)
                .await
                .unwrap();
        assert_eq!(exists, *kept, "{name}");
    }

    // refreshed_at is UTC whatever the session time zone is: one hour inside the limit is kept.
    let mut far = api.begin().await.unwrap();
    for (hours, zone, deleted) in [
        (-1, "Pacific/Kiritimati", 0),
        (-1, "Etc/GMT+12", 0),
        (1, "Pacific/Kiritimati", 1),
        (1, "Etc/GMT+12", 1),
    ] {
        sqlx::query("WITH u AS (INSERT INTO auth.users(id,is_anonymous,created_at) VALUES(gen_random_uuid(),TRUE,now()-interval '400 days') RETURNING id)
             INSERT INTO auth.sessions(id,user_id,refreshed_at) SELECT gen_random_uuid(),id,(now()-interval '180 days'-make_interval(hours => $1)) AT TIME ZONE 'UTC' FROM u")
            .bind(hours).execute(admin).await.unwrap();
        sqlx::query("SELECT set_config('TimeZone',$1,TRUE)")
            .bind(zone)
            .execute(&mut *far)
            .await
            .unwrap();
        let count: i64 = sqlx::query_scalar("SELECT smallnext_purge_unused_anonymous_users()")
            .fetch_one(&mut *far)
            .await
            .unwrap();
        assert_eq!(count, deleted, "{hours} {zone}");
        far.commit().await.unwrap();
        far = api.begin().await.unwrap();
    }
    far.rollback().await.unwrap();

    // An owner that RLS hides sessions from must fail instead of deleting an account in use.
    sqlx::raw_sql("INSERT INTO auth.users(id,is_anonymous,created_at) VALUES(gen_random_uuid(),TRUE,now()-interval '181 days');
         ALTER TABLE auth.sessions ENABLE ROW LEVEL SECURITY; CREATE ROLE smallnext_test_owner NOLOGIN;
         GRANT USAGE ON SCHEMA auth TO smallnext_test_owner; GRANT SELECT, DELETE ON auth.users TO smallnext_test_owner; GRANT SELECT ON auth.sessions TO smallnext_test_owner;")
        .execute(admin).await.unwrap();
    let function = "smallnext_purge_unused_anonymous_users()";
    let schema: String = sqlx::query_scalar("SELECT current_schema()")
        .fetch_one(pool)
        .await
        .unwrap();
    sqlx::raw_sql(sqlx::AssertSqlSafe(format!(
        "GRANT USAGE, CREATE ON SCHEMA {schema} TO smallnext_test_owner; ALTER FUNCTION {function} OWNER TO smallnext_test_owner"
    )))
    .execute(pool)
    .await
    .unwrap();
    assert!(purge_unused_accounts(api).await.is_err());
    // SELECT and DELETE are enough for an owner that bypasses RLS, like the managed `postgres` role.
    sqlx::raw_sql("ALTER ROLE smallnext_test_owner BYPASSRLS")
        .execute(admin)
        .await
        .unwrap();
    assert_eq!(purge_unused_accounts(api).await.unwrap(), 1);
    sqlx::raw_sql(sqlx::AssertSqlSafe(format!(
        "ALTER FUNCTION {function} OWNER TO CURRENT_USER; ALTER TABLE auth.sessions DISABLE ROW LEVEL SECURITY; DROP OWNED BY smallnext_test_owner; DROP ROLE smallnext_test_owner"
    )))
    .execute(pool)
    .await
    .unwrap();

    // One call is bounded; the next one continues.
    sqlx::query("INSERT INTO auth.users(id,is_anonymous,created_at) SELECT gen_random_uuid(),TRUE,now()-interval '181 days' FROM generate_series(1,1001)")
        .execute(admin).await.unwrap();
    assert_eq!(purge_unused_accounts(api).await.unwrap(), 1000);
    assert_eq!(purge_unused_accounts(api).await.unwrap(), 1);

    let orphans: i64 = sqlx::query_scalar("SELECT count(*) FROM auth.sessions s WHERE NOT EXISTS(SELECT 1 FROM auth.users u WHERE u.id=s.user_id)")
        .fetch_one(admin).await.unwrap();
    assert_eq!(orphans, 0);
    for (_, id, _) in &ids {
        sqlx::query("DELETE FROM auth.users WHERE id=$1::uuid")
            .bind(id)
            .execute(admin)
            .await
            .unwrap();
    }
    sqlx::query("DELETE FROM auth.users WHERE created_at < now()-interval '180 days'")
        .execute(admin)
        .await
        .unwrap();
}

#[tokio::test]
#[ignore = "requires isolated TEST_DATABASE_URL with no existing auth schema"]
async fn session_and_client_privileges_fail_closed_without_changing_auth_schema() {
    let url =
        std::env::var("TEST_DATABASE_URL").expect("explicit isolated TEST_DATABASE_URL required");
    let admin = PgPoolOptions::new().connect(&url).await.unwrap();
    let auth_exists: bool = sqlx::query_scalar("SELECT to_regnamespace('auth') IS NOT NULL")
        .fetch_one(&admin)
        .await
        .unwrap();
    assert!(
        !auth_exists,
        "this synthetic Auth test requires an isolated database"
    );
    let schema = format!("test_supabase_boundary_{}", std::process::id());
    sqlx::query(sqlx::AssertSqlSafe(format!("CREATE SCHEMA {schema}")))
        .execute(&admin)
        .await
        .unwrap();
    let options: sqlx::postgres::PgConnectOptions = url.parse().unwrap();
    let pool = PgPoolOptions::new()
        .connect_with(options.options([("search_path", schema.as_str())]))
        .await
        .unwrap();
    let mut created = Vec::new();
    for role in ["anon", "authenticated", "service_role"] {
        let exists: bool =
            sqlx::query_scalar("SELECT EXISTS(SELECT 1 FROM pg_roles WHERE rolname=$1)")
                .bind(role)
                .fetch_one(&admin)
                .await
                .unwrap();
        if !exists {
            sqlx::query(sqlx::AssertSqlSafe(format!("CREATE ROLE {role} NOLOGIN")))
                .execute(&admin)
                .await
                .unwrap();
            created.push(role);
        }
        if role != "smallnext_api" {
            sqlx::query(sqlx::AssertSqlSafe(format!(
                "ALTER DEFAULT PRIVILEGES IN SCHEMA {schema} GRANT ALL ON TABLES TO {role}"
            )))
            .execute(&admin)
            .await
            .unwrap();
            sqlx::query(sqlx::AssertSqlSafe(format!(
                "ALTER DEFAULT PRIVILEGES IN SCHEMA {schema} GRANT EXECUTE ON FUNCTIONS TO {role}"
            )))
            .execute(&admin)
            .await
            .unwrap();
        }
    }
    smallnext_api::migrate(&pool).await.unwrap();
    let user = "11111111-1111-4111-8111-111111111111";
    let session = "33333333-3333-4333-8333-333333333333";
    assert!(!active(&pool, user, session).await);
    assert!(!delete(&pool, user).await.unwrap());
    for role in ["anon", "authenticated", "service_role"] {
        for table in [
            "ai_budget",
            "ai_daily_usage",
            "ai_request_metrics",
            "ai_rejections",
            "ai_suggestion_reports",
            "app_metadata",
            "_sqlx_migrations",
        ] {
            let permission: bool = sqlx::query_scalar(
                "SELECT has_table_privilege($1, $2, 'SELECT,INSERT,UPDATE,DELETE')",
            )
            .bind(role)
            .bind(format!("{schema}.{table}"))
            .fetch_one(&pool)
            .await
            .unwrap();
            assert!(!permission, "client role must have no app table privileges");
        }
        let permission: bool =
            sqlx::query_scalar("SELECT has_function_privilege($1, $2, 'EXECUTE')")
                .bind(role)
                .bind(format!("{schema}.smallnext_session_active(text,text)"))
                .fetch_one(&pool)
                .await
                .unwrap();
        assert!(!permission, "client role must not inspect sessions");
        let permission: bool =
            sqlx::query_scalar("SELECT has_function_privilege($1, $2, 'EXECUTE')")
                .bind(role)
                .bind(format!("{schema}.smallnext_delete_anonymous_user(text)"))
                .fetch_one(&pool)
                .await
                .unwrap();
        assert!(!permission, "client role must not delete accounts");
    }
    for role in ["anon", "authenticated", "service_role", "smallnext_backup"] {
        let permission: bool =
            sqlx::query_scalar("SELECT has_function_privilege($1, $2, 'EXECUTE')")
                .bind(role)
                .bind(format!("{schema}.smallnext_purge_unused_anonymous_users()"))
                .fetch_one(&pool)
                .await
                .unwrap();
        assert!(!permission, "{role} must not purge accounts");
    }
    // Without the managed Auth tables nothing is deleted and nothing fails.
    assert_eq!(purge_unused_accounts(&pool).await.unwrap(), 0);
    for table in [
        "ai_daily_usage",
        "ai_request_metrics",
        "ai_rejections",
        "ai_suggestion_reports",
    ] {
        let permission: bool = sqlx::query_scalar(
            "SELECT has_table_privilege('smallnext_backup', $1, 'SELECT,INSERT,UPDATE,DELETE')",
        )
        .bind(format!("{schema}.{table}"))
        .fetch_one(&pool)
        .await
        .unwrap();
        assert!(!permission, "backup reads only the budget columns");
    }
    let execute: bool =
        sqlx::query_scalar("SELECT has_function_privilege('smallnext_api', $1, 'EXECUTE')")
            .bind(format!("{schema}.smallnext_session_active(text,text)"))
            .fetch_one(&pool)
            .await
            .unwrap();
    assert!(execute);
    let protected: i64 = sqlx::query_scalar("SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname=$1 AND c.relname IN ('ai_budget','ai_daily_usage','ai_request_metrics','ai_rejections','ai_suggestion_reports','app_metadata','_sqlx_migrations') AND c.relrowsecurity")
        .bind(&schema).fetch_one(&pool).await.unwrap();
    assert_eq!(protected, 7);

    // Synthetic managed Auth schema, never executed against a remote Supabase project.
    sqlx::raw_sql("CREATE SCHEMA auth; CREATE TABLE auth.users(id UUID PRIMARY KEY, deleted_at TIMESTAMPTZ, banned_until TIMESTAMPTZ, is_anonymous BOOLEAN, created_at TIMESTAMPTZ, last_sign_in_at TIMESTAMPTZ); CREATE TABLE auth.sessions(id UUID PRIMARY KEY, user_id UUID REFERENCES auth.users ON DELETE CASCADE, not_after TIMESTAMPTZ, created_at TIMESTAMPTZ, updated_at TIMESTAMPTZ, refreshed_at TIMESTAMP)")
        .execute(&admin).await.unwrap();
    sqlx::query("INSERT INTO auth.users VALUES($1::text::uuid,NULL,NULL,TRUE)")
        .bind(user)
        .execute(&admin)
        .await
        .unwrap();
    sqlx::query("INSERT INTO auth.sessions VALUES($1::text::uuid,$2::text::uuid,NULL)")
        .bind(session)
        .bind(user)
        .execute(&admin)
        .await
        .unwrap();
    assert!(active(&pool, user, session).await);
    for role in ["smallnext_api", "smallnext_backup"] {
        let options: sqlx::postgres::PgConnectOptions = url.parse().unwrap();
        let restricted = PgPoolOptions::new()
            .connect_with(options.options([("search_path", schema.as_str()), ("role", role)]))
            .await
            .unwrap();
        for table in ["auth.users", "auth.sessions"] {
            assert!(
                sqlx::query(sqlx::AssertSqlSafe(format!("SELECT * FROM {table}")))
                    .fetch_all(&restricted)
                    .await
                    .is_err()
            );
        }
        if role == "smallnext_api" {
            assert!(active(&restricted, user, session).await);
        } else {
            assert!(delete(&restricted, user).await.is_err());
            assert!(
                sqlx::query("SELECT smallnext_session_active($1,$2)")
                    .bind(user)
                    .bind(session)
                    .fetch_one(&restricted)
                    .await
                    .is_err()
            );
        }
        restricted.close().await;
    }
    assert!(!active(&pool, "22222222-2222-4222-8222-222222222222", session).await);
    // Only an anonymous account is deleted, and only through the API capability.
    let permanent = "44444444-4444-4444-8444-444444444444";
    sqlx::query("INSERT INTO auth.users VALUES($1::text::uuid,NULL,NULL,FALSE)")
        .bind(permanent)
        .execute(&admin)
        .await
        .unwrap();
    let options: sqlx::postgres::PgConnectOptions = url.parse().unwrap();
    let api = PgPoolOptions::new()
        .connect_with(
            options.options([("search_path", schema.as_str()), ("role", "smallnext_api")]),
        )
        .await
        .unwrap();
    assert!(!delete(&api, permanent).await.unwrap());
    assert!(
        !delete(&api, "22222222-2222-4222-8222-222222222222")
            .await
            .unwrap()
    );
    sqlx::query("INSERT INTO auth.users VALUES($1::text::uuid,NULL,NULL,TRUE)")
        .bind("22222222-2222-4222-8222-222222222222")
        .execute(&admin)
        .await
        .unwrap();
    assert!(
        delete(&api, "22222222-2222-4222-8222-222222222222")
            .await
            .unwrap()
    );
    let remaining: i64 = sqlx::query_scalar("SELECT count(*) FROM auth.users")
        .fetch_one(&admin)
        .await
        .unwrap();
    assert_eq!(remaining, 2);
    unused_accounts_expire_after_180_days(&admin, &pool, &api).await;
    api.close().await;
    for mutation in [
        "UPDATE auth.sessions SET not_after=now()-interval '1 second'",
        "UPDATE auth.users SET banned_until=now()+interval '1 hour'",
        "UPDATE auth.users SET deleted_at=now()",
        "UPDATE auth.users SET is_anonymous=FALSE",
    ] {
        sqlx::raw_sql(mutation).execute(&admin).await.unwrap();
        assert!(!active(&pool, user, session).await);
        sqlx::raw_sql("UPDATE auth.sessions SET not_after=NULL; UPDATE auth.users SET banned_until=NULL,deleted_at=NULL,is_anonymous=TRUE").execute(&admin).await.unwrap();
    }
    sqlx::query("DELETE FROM auth.sessions")
        .execute(&admin)
        .await
        .unwrap();
    assert!(!active(&pool, user, session).await);
    pool.close().await;
    sqlx::raw_sql(sqlx::AssertSqlSafe(format!(
        "DROP SCHEMA auth CASCADE; DROP SCHEMA {schema} CASCADE"
    )))
    .execute(&admin)
    .await
    .unwrap();
    for role in created {
        sqlx::raw_sql(sqlx::AssertSqlSafe(format!(
            "DROP OWNED BY {role}; DROP ROLE {role}"
        )))
        .execute(&admin)
        .await
        .unwrap();
    }
    admin.close().await;
}
