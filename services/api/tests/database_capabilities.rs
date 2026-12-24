use sqlx::{PgPool, postgres::PgPoolOptions};
use std::process::{Command, Stdio};

async fn as_role(url: &str, schema: &str, role: &str) -> PgPool {
    let options: sqlx::postgres::PgConnectOptions = url.parse().unwrap();
    PgPoolOptions::new()
        .max_connections(3)
        .connect_with(options.options([("search_path", schema), ("role", role)]))
        .await
        .unwrap()
}

#[tokio::test]
#[ignore = "requires isolated TEST_DATABASE_URL and role-creating migration owner"]
async fn runtime_and_backup_capabilities_allow_only_required_budget_operations() {
    let url = std::env::var("TEST_DATABASE_URL").expect("explicit test database required");
    let owner = PgPoolOptions::new().connect(&url).await.unwrap();
    let schema = format!("test_capabilities_{}", std::process::id());
    sqlx::query(sqlx::AssertSqlSafe(format!("CREATE SCHEMA {schema}")))
        .execute(&owner)
        .await
        .unwrap();
    let options: sqlx::postgres::PgConnectOptions = url.parse().unwrap();
    let admin = PgPoolOptions::new()
        .connect_with(options.options([("search_path", schema.as_str())]))
        .await
        .unwrap();
    let mut migration_url: reqwest::Url = url.parse().unwrap();
    migration_url
        .query_pairs_mut()
        .append_pair("options", &format!("-c search_path={schema}"));
    let migrated = Command::new(env!("CARGO_BIN_EXE_migrate-api"))
        .env("DATABASE_URL", migration_url.as_str())
        .output()
        .unwrap();
    assert!(migrated.status.success());
    assert_eq!(migrated.stdout, b"API migration completed\n");
    assert!(migrated.stderr.is_empty());
    smallnext_api::migrate(&admin).await.unwrap();
    // After a rollback this image meets a migration that only a later image knows.
    sqlx::query("INSERT INTO _sqlx_migrations(version, description, success, checksum, execution_time) VALUES (9999, 'later image', TRUE, '\\x00', 0)")
        .execute(&admin)
        .await
        .unwrap();
    let migrate = || {
        Command::new(env!("CARGO_BIN_EXE_migrate-api"))
            .env("DATABASE_URL", migration_url.as_str())
            .output()
            .unwrap()
    };
    assert!(migrate().status.success());
    // A known migration with other contents still stops.
    sqlx::query("UPDATE _sqlx_migrations SET checksum='\\x00' WHERE version=1")
        .execute(&admin)
        .await
        .unwrap();
    assert!(!migrate().status.success());
    let runtime = as_role(&url, &schema, "smallnext_api").await;
    let backup = as_role(&url, &schema, "smallnext_backup").await;
    let identity: String = sqlx::query_scalar("SELECT current_user")
        .fetch_one(&runtime)
        .await
        .unwrap();
    assert_eq!(identity, "smallnext_api");
    let privileged: i64 = sqlx::query_scalar("SELECT count(*) FROM pg_roles WHERE rolname IN ('smallnext_api','smallnext_backup') AND (rolcanlogin OR rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls)")
        .fetch_one(&admin).await.unwrap();
    assert_eq!(privileged, 0);
    let owned: i64 = sqlx::query_scalar("SELECT count(*) FROM pg_class c JOIN pg_roles r ON r.oid=c.relowner WHERE r.rolname IN ('smallnext_api','smallnext_backup')")
        .fetch_one(&admin).await.unwrap();
    assert_eq!(owned, 0);
    let previous: String = sqlx::query_scalar(
        "SELECT to_char(CURRENT_TIMESTAMP AT TIME ZONE 'UTC' - interval '1 month','YYYY-MM')",
    )
    .fetch_one(&admin)
    .await
    .unwrap();
    let current: String =
        sqlx::query_scalar("SELECT to_char(CURRENT_TIMESTAMP AT TIME ZONE 'UTC','YYYY-MM')")
            .fetch_one(&admin)
            .await
            .unwrap();
    sqlx::query("INSERT INTO ai_budget(singleton,month,charged_micro_usd) VALUES(TRUE,$1,9)")
        .bind(previous)
        .execute(&runtime)
        .await
        .unwrap();
    smallnext_api::user_ai::budget::purge_expired(&runtime)
        .await
        .unwrap();
    let remaining: i64 = sqlx::query_scalar("SELECT count(*) FROM ai_budget")
        .fetch_one(&runtime)
        .await
        .unwrap();
    assert_eq!(remaining, 0);
    sqlx::query("INSERT INTO ai_budget(singleton,month,charged_micro_usd) VALUES(TRUE,$1,0) ON CONFLICT DO NOTHING").bind(current).execute(&runtime).await.unwrap();
    let mut reservation = runtime.begin().await.unwrap();
    let before: i64 =
        sqlx::query_scalar("SELECT charged_micro_usd FROM ai_budget WHERE singleton FOR UPDATE")
            .fetch_one(&mut *reservation)
            .await
            .unwrap();
    assert_eq!(before, 0);
    sqlx::query("UPDATE ai_budget SET charged_micro_usd=100 WHERE singleton")
        .execute(&mut *reservation)
        .await
        .unwrap();
    reservation.commit().await.unwrap();
    let row: (bool, String, i64, bool) =
        sqlx::query_as("SELECT singleton,month,charged_micro_usd,blocked FROM ai_budget")
            .fetch_one(&backup)
            .await
            .unwrap();
    assert_eq!(row.2, 100);
    let table_select: bool =
        sqlx::query_scalar("SELECT has_table_privilege('smallnext_backup',$1,'SELECT')")
            .bind(format!("{schema}.ai_budget"))
            .fetch_one(&admin)
            .await
            .unwrap();
    assert!(!table_select, "backup has column grants only");
    let active: bool = sqlx::query_scalar("SELECT smallnext_session_active('11111111-1111-4111-8111-111111111111','33333333-3333-4333-8333-333333333333')").fetch_one(&runtime).await.unwrap();
    assert!(!active, "ordinary PostgreSQL has no managed Auth session");
    let purged = smallnext_api::user_ai::budget::purge_unused_accounts(&runtime).await;
    assert_eq!(purged.unwrap(), 0, "ordinary PostgreSQL has no accounts");
    let kept: i64 = {
        // Runtime inserts and purges reports. The day of a report counts as the first of the 90 days.
        for days in [0, 89, 90] {
            sqlx::query("INSERT INTO ai_suggestion_reports(reported_on,kind,reason,text) VALUES((CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date - $1::int,'action','wrong','펜 하나 옮기기')")
                .bind(days).execute(&runtime).await.unwrap();
        }
        smallnext_api::user_ai::budget::purge_expired(&runtime)
            .await
            .unwrap();
        sqlx::query_scalar("SELECT count(*) FROM ai_suggestion_reports")
            .fetch_one(&runtime)
            .await
            .unwrap()
    };
    assert_eq!(kept, 2);
    assert!(
        sqlx::query("UPDATE ai_suggestion_reports SET text='바뀐 글'")
            .execute(&runtime)
            .await
            .is_err(),
        "a stored report never changes"
    );
    for pool in [&runtime, &backup] {
        for denied in [
            "SELECT * FROM app_metadata",
            "SELECT * FROM _sqlx_migrations",
            "TRUNCATE ai_budget",
            "CREATE TABLE unexpected(value INT)",
            "CREATE SCHEMA unexpected_capability_schema",
            "ALTER TABLE ai_budget ADD COLUMN unexpected INT",
            "ALTER FUNCTION smallnext_session_active(TEXT,TEXT) OWNER TO smallnext_api",
        ] {
            assert!(
                sqlx::query(denied).execute(pool).await.is_err(),
                "forbidden operation succeeded: {denied}"
            );
        }
    }
    for denied in [
        "INSERT INTO ai_budget(singleton,month,charged_micro_usd) VALUES(TRUE,'2099-01',0)",
        "UPDATE ai_budget SET charged_micro_usd=0",
        "DELETE FROM ai_budget",
        "SELECT text FROM ai_suggestion_reports",
        "INSERT INTO ai_suggestion_reports(kind,reason,text) VALUES('action','wrong','x')",
        "DELETE FROM ai_suggestion_reports",
        "SELECT smallnext_session_active('a','b')",
        "SELECT smallnext_purge_unused_anonymous_users()",
    ] {
        assert!(
            sqlx::query(denied).execute(&backup).await.is_err(),
            "backup operation succeeded: {denied}"
        );
    }
    let mut altered = admin.acquire().await.unwrap();
    sqlx::query("ALTER TABLE ai_budget ADD COLUMN owner_only_secret TEXT")
        .execute(&mut *altered)
        .await
        .unwrap();
    assert!(
        sqlx::query("SELECT owner_only_secret FROM ai_budget")
            .execute(&backup)
            .await
            .is_err()
    );
    sqlx::query("ALTER TABLE ai_budget DROP COLUMN owner_only_secret")
        .execute(&mut *altered)
        .await
        .unwrap();
    drop(altered);

    // This test uses synthetic role startup options. Operational LOGIN credentials are separate.
    let base: reqwest::Url = url.parse().unwrap();
    let mut runtime_url = base.clone();
    runtime_url.query_pairs_mut().append_pair(
        "options",
        &format!("-c search_path={schema} -c role=smallnext_api"),
    );
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let address = listener.local_addr().unwrap();
    drop(listener);
    let mut child = Command::new(env!("CARGO_BIN_EXE_smallnext-api"))
        .env("DATABASE_URL", runtime_url.as_str())
        .env("API_AUTO_MIGRATE", "0")
        .env("API_BIND_ADDRESS", address.to_string())
        .env("USER_SERVER_AI", "0")
        .env("DEVELOPMENT_SUBSCRIPTION_AI", "0")
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .unwrap();
    let http = reqwest::Client::new();
    let mut ready = false;
    for _ in 0..50 {
        if http
            .get(format!("http://{address}/ready"))
            .send()
            .await
            .is_ok_and(|r| r.status().is_success())
        {
            ready = true;
            break;
        }
        if child.try_wait().unwrap().is_some() {
            break;
        }
        tokio::time::sleep(std::time::Duration::from_millis(50)).await;
    }
    let _ = child.kill();
    let _ = child.wait();
    assert!(
        ready,
        "runtime starts without migration/metadata privileges when API_AUTO_MIGRATE=0"
    );
    let mut default = Command::new(env!("CARGO_BIN_EXE_smallnext-api"))
        .env("DATABASE_URL", runtime_url.as_str())
        .env_remove("API_AUTO_MIGRATE")
        .env("API_BIND_ADDRESS", address.to_string())
        .env("USER_SERVER_AI", "0")
        .env("DEVELOPMENT_SUBSCRIPTION_AI", "0")
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .unwrap();
    let mut rejected = false;
    for _ in 0..50 {
        if let Some(exit) = default.try_wait().unwrap() {
            rejected = !exit.success();
            break;
        }
        tokio::time::sleep(std::time::Duration::from_millis(50)).await;
    }
    let _ = default.kill();
    let _ = default.wait();
    assert!(rejected, "development default still attempts migration");
    let denied = Command::new(env!("CARGO_BIN_EXE_migrate-api"))
        .env("DATABASE_URL", runtime_url.as_str())
        .output()
        .unwrap();
    assert!(!denied.status.success());
    assert!(denied.stdout.is_empty());
    assert_eq!(denied.stderr, b"API migration failed\n");
    runtime.close().await;
    backup.close().await;
    admin.close().await;
    sqlx::query(sqlx::AssertSqlSafe(format!("DROP SCHEMA {schema} CASCADE")))
        .execute(&owner)
        .await
        .unwrap();
    owner.close().await;
}

#[tokio::test]
#[ignore = "requires isolated TEST_DATABASE_URL and role-creating migration owner"]
async fn runtime_role_flushes_rejections_on_shutdown_and_reports_findings_by_exit_code() {
    let url = std::env::var("TEST_DATABASE_URL").expect("explicit test database required");
    let owner = PgPoolOptions::new().connect(&url).await.unwrap();
    let schema = format!("test_observability_{}", std::process::id());
    sqlx::query(sqlx::AssertSqlSafe(format!("CREATE SCHEMA {schema}")))
        .execute(&owner)
        .await
        .unwrap();
    let options: sqlx::postgres::PgConnectOptions = url.parse().unwrap();
    let admin = PgPoolOptions::new()
        .connect_with(options.options([("search_path", schema.as_str())]))
        .await
        .unwrap();
    smallnext_api::migrate(&admin).await.unwrap();
    let mut runtime_url: reqwest::Url = url.parse().unwrap();
    runtime_url.query_pairs_mut().append_pair(
        "options",
        &format!("-c search_path={schema} -c role=smallnext_api"),
    );
    let report = |args: &[&str], limit: &str| {
        Command::new(env!("CARGO_BIN_EXE_report-ai-metrics"))
            .args(args)
            .env("DATABASE_URL", runtime_url.as_str())
            .env("AI_BUDGET_MICRO_USD", limit)
            .env("AI_DAILY_BUDGET_MICRO_USD", "")
            .output()
            .unwrap()
    };
    let healthy = report(&["--recent", "15"], "30000000");
    assert_eq!(healthy.status.code(), Some(0));
    let json: serde_json::Value = serde_json::from_slice(&healthy.stdout).unwrap();
    assert_eq!(json["findings"], serde_json::json!([]));
    // A condition to tune over time is printed but does not alert.
    sqlx::query("INSERT INTO ai_request_metrics(kind, outcome, elapsed_ms) SELECT 'first_action', 'accepted', 50000 FROM generate_series(1, 5)")
        .execute(&admin)
        .await
        .unwrap();
    let slow = report(&["--recent", "15"], "");
    assert_eq!(slow.status.code(), Some(0));
    let slow: serde_json::Value = serde_json::from_slice(&slow.stdout).unwrap();
    assert_eq!(slow["findings"].as_array().unwrap().len(), 1);
    assert_eq!(slow["findings"][0]["code"], "slow_total");
    assert_eq!(slow["findings"][0]["urgent"], false);
    sqlx::query("DELETE FROM ai_request_metrics")
        .execute(&admin)
        .await
        .unwrap();
    assert_eq!(json["budget"]["month_limit_micro_usd"], 30_000_000);
    for (args, limit) in [
        (&["--recent", "0"][..], ""),
        (&["--recent", "soon"], ""),
        (&["2026-11-02", "2026-11-01"], ""),
        (&["2026-02-31", "2026-03-01"], ""),
        (&["--recent", "15"], "invalid"),
    ] {
        let failed = report(args, limit);
        assert_eq!(failed.status.code(), Some(1), "{args:?}");
        assert!(failed.stdout.is_empty() && !failed.stderr.is_empty());
    }

    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let address = listener.local_addr().unwrap();
    drop(listener);
    // Synthetic configuration: a missing bearer is refused before any remote call.
    let mut server = Command::new(env!("CARGO_BIN_EXE_smallnext-api"))
        .env("DATABASE_URL", runtime_url.as_str())
        .env("API_AUTO_MIGRATE", "0")
        .env("API_BIND_ADDRESS", address.to_string())
        .env("DEVELOPMENT_SUBSCRIPTION_AI", "0")
        .env("USER_SERVER_AI", "1")
        .env("SUPABASE_URL", "https://test-project.supabase.co")
        .env("SUPABASE_PUBLISHABLE_KEY", "sb_publishable_test")
        .env("AI_PUBLIC_ACCESS", "1")
        .env("AI_USAGE_HASH_KEY", "test-usage-key-with-at-least-32-bytes")
        .env("AI_MODEL_CONFIRMED", "1")
        .env("ANTHROPIC_API_KEY", "test-provider")
        .env("AI_MODEL_CONTEXT_TOKENS", "100000")
        .env("AI_MAX_OUTPUT_TOKENS", "8192")
        .env("AI_INPUT_MICRO_USD_PER_MILLION", "100000")
        .env("AI_OUTPUT_MICRO_USD_PER_MILLION", "500000")
        .env("AI_BUDGET_MICRO_USD", "3000000")
        .env("AI_DAILY_BUDGET_MICRO_USD", "3000000")
        .env("AI_USER_DAILY_REQUESTS", "20")
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .unwrap();
    let http = reqwest::Client::new();
    let mut statuses = Vec::new();
    for _ in 0..100 {
        if let Ok(response) = http
            .post(format!("http://{address}/v1/suggestions"))
            .header("Content-Type", "application/json")
            .body("{}")
            .send()
            .await
        {
            statuses.push(response.status().as_u16());
            if statuses.len() == 20 {
                break;
            }
        } else {
            tokio::time::sleep(std::time::Duration::from_millis(50)).await;
        }
    }
    drop(http);
    let stopped = Command::new("kill").arg(server.id().to_string()).status();
    assert!(stopped.unwrap().success());
    assert!(server.wait().unwrap().success());
    assert_eq!(statuses, [401; 20]);
    let flushed: i64 = sqlx::query_scalar(
        "SELECT sum(count)::bigint FROM ai_rejections WHERE reason='auth_invalid'",
    )
    .fetch_one(&admin)
    .await
    .unwrap();
    assert_eq!(flushed, 20);

    // One bucket decides a burst, so do not depend on the clock staying inside five minutes.
    sqlx::query("INSERT INTO ai_rejections VALUES (CURRENT_TIMESTAMP, 'capacity', 2)")
        .execute(&admin)
        .await
        .unwrap();
    let found = report(&["--recent", "15"], "");
    assert_eq!(found.status.code(), Some(2));
    assert!(found.stderr.is_empty());
    let json: serde_json::Value = serde_json::from_slice(&found.stdout).unwrap();
    assert_eq!(json["findings"][0]["code"], "capacity");
    assert!(json["budget"]["month_limit_micro_usd"].is_null());
    let (from, to): (String, String) = sqlx::query_as(
        "SELECT to_char(d, 'YYYY-MM-DD'), to_char(d + 1, 'YYYY-MM-DD') FROM (SELECT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date AS d) t",
    )
    .fetch_one(&admin)
    .await
    .unwrap();
    assert_eq!(report(&[&from, &to], "").status.code(), Some(0));
    admin.close().await;
    sqlx::query(sqlx::AssertSqlSafe(format!("DROP SCHEMA {schema} CASCADE")))
        .execute(&owner)
        .await
        .unwrap();
    owner.close().await;
}
