//! What the operator can see after a request, driven through HTTP and read back from PostgreSQL.
use super::*;
use crate::user_ai::report::{BudgetLimits, Window, report};
use http_body_util::BodyExt;
use serde_json::Value;

const ROW: &str =
    "SELECT to_jsonb(m) FROM (SELECT * FROM ai_request_metrics ORDER BY id DESC LIMIT 1) m";

async fn json_row(database: &sqlx::PgPool, sql: &'static str) -> Value {
    let text: String = sqlx::query_scalar(sqlx::AssertSqlSafe(format!("SELECT ({sql})::text")))
        .fetch_one(database)
        .await
        .unwrap();
    serde_json::from_str(&text).unwrap()
}

impl Fixture {
    fn mode(&self, mode: &str) {
        *self.remote.mode.lock().unwrap() = mode.into();
    }
    fn rebuild(&mut self) {
        self.app = crate::user_ai::router(Some(self.config.clone()), self.database.clone());
    }
    pub(super) async fn latest(&self) -> Value {
        json_row(&self.database, ROW).await
    }
    pub(super) async fn rejections(&self) -> Value {
        json_row(
            &self.database,
            "SELECT COALESCE(jsonb_object_agg(reason, count), '{}') FROM ai_rejections",
        )
        .await
    }
    async fn recent(&self, minutes: u32, limits: BudgetLimits) -> Value {
        report(&self.database, &Window::Recent { minutes }, limits)
            .await
            .unwrap()
    }
    /// Rows as the server would have written them a moment ago.
    async fn metrics(&self, count: i32, columns: &str, values: &str) {
        sqlx::query(sqlx::AssertSqlSafe(format!(
            "INSERT INTO ai_request_metrics(kind, {columns}) SELECT 'first_action', {values} FROM generate_series(1, {count})"
        )))
        .execute(&self.database)
        .await
        .unwrap();
    }
}

fn codes(report: &Value) -> Vec<&str> {
    report["findings"]
        .as_array()
        .unwrap()
        .iter()
        .map(|finding| {
            assert!(finding["evidence"].is_object() && finding["threshold"].is_object());
            assert!(
                finding["action"].as_str().unwrap().ends_with("니다.")
                    || finding["action"].as_str().unwrap().ends_with("시오.")
            );
            let code = finding["code"].as_str().unwrap();
            let tune_later = [
                "slow_total",
                "check_refused",
                "cancelled",
                "input_too_large",
                "invalid_output",
                "model_refused",
            ];
            assert_eq!(finding["urgent"], !tune_later.contains(&code), "{code}");
            code
        })
        .collect()
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; mock auth/provider against isolated PostgreSQL"]
async fn accepted_request_records_each_stage_and_role_tokens_without_content() {
    let fixture = Fixture::new().await;
    fixture.remote.delay_ms.store(30, Ordering::SeqCst);
    let body = result(fixture.request("allowed", "stages").await).await;
    assert_eq!(body["disposition"], "accepted");
    let row = fixture.latest().await;
    assert_eq!(row["outcome"], "accepted");
    for stage in ["auth_ms", "queue_ms", "reserve_ms"] {
        assert!(row[stage].is_u64(), "{stage}: {row}");
    }
    let ms = |key: &str| row[key].as_i64().unwrap();
    assert!(ms("generate_ms") >= 30 && ms("check_ms") >= 30, "{row}");
    let stages = [
        "auth_ms",
        "queue_ms",
        "reserve_ms",
        "generate_ms",
        "check_ms",
    ];
    assert!(stages.iter().map(|s| ms(s)).sum::<i64>() <= ms("elapsed_ms"));
    for role in ["generate", "check"] {
        assert_eq!(row[format!("{role}_input_tokens")], 11);
        assert_eq!(row[format!("{role}_output_tokens")], 7);
        assert_eq!(row[format!("{role}_thinking_tokens")], 2);
    }
    assert!(row["failure"].is_null() && row["failed_role"].is_null());
    // Only fixed names are stored as text: nothing from the goal, the answer or the identity.
    for (key, value) in row.as_object().unwrap() {
        if key != "started_at"
            && let Some(text) = value.as_str()
        {
            assert!(
                ["first_action", "accepted"].contains(&text),
                "{key}: {text}"
            );
        }
    }
    let report = fixture.recent(5, BudgetLimits::default()).await;
    assert_eq!(report["requests"], 1);
    assert_eq!(report["stages_ms"]["generate"]["samples"], 1);
    assert_eq!(report["stages_ms"]["check"]["max"], row["check_ms"]);
    assert_eq!(report["tokens"]["check"]["thinking"]["p95"], 2);
    assert_eq!(report["findings"], json!([]));
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; mock auth/provider against isolated PostgreSQL"]
async fn each_failure_names_its_role_and_reason_and_keeps_the_public_disposition() {
    let mut fixture = Fixture::new().await;
    fixture.config.budget_limit = 10_000_000;
    fixture.config.daily_limit = 10_000_000;
    fixture.rebuild();
    for (mode, disposition, role, failure) in [
        (
            "generate_http_429",
            "budget_limit",
            "generate",
            "rate_limited",
        ),
        ("check_http_429", "budget_limit", "check", "rate_limited"),
        ("generate_http_529", "failed", "generate", "overloaded"),
        ("check_http_500", "failed", "check", "provider_error"),
        (
            "generate_http_400",
            "failed",
            "generate",
            "provider_rejected",
        ),
        ("generate_max_tokens", "failed", "generate", "output_limit"),
        ("check_max_tokens", "failed", "check", "output_limit"),
        ("generate_refused", "failed", "generate", "refusal"),
        ("refusal", "rejected", "generate", "refusal"),
        ("tool", "rejected", "generate", "invalid_response"),
        (
            "generate_syntax",
            "invalid_proposal",
            "generate",
            "invalid_proposal",
        ),
        ("check_criteria", "failed", "check", "invalid_check"),
        ("check_syntax", "failed", "check", "invalid_check"),
        ("reject", "rejected", "check", "check_rejected"),
        ("uncertain", "uncertain", "check", "check_uncertain"),
    ] {
        fixture.mode(mode);
        let body = result(fixture.request("allowed", mode).await).await;
        assert_eq!(body["disposition"], disposition, "{mode}");
        let row = fixture.latest().await;
        assert_eq!(row["outcome"], disposition, "{mode}");
        assert_eq!(row["failed_role"], role, "{mode}");
        assert_eq!(row["failure"], failure, "{mode}");
        assert!(row["generate_ms"].is_u64(), "{mode}");
        assert_eq!(row["check_ms"].is_u64(), role == "check", "{mode}");
        assert!(!row.to_string().contains("private"), "{mode}: {row}");
    }
    let report = fixture.recent(5, BudgetLimits::default()).await;
    assert_eq!(report["failures"]["generate"]["output_limit"], 1);
    assert_eq!(report["failures"]["check"]["output_limit"], 1);
    assert_eq!(report["failures"]["generate"]["refusal"], 2);

    // The stage that was running when the deadline passed is visible with its duration.
    fixture.mode("");
    fixture.config.evaluation_timeout = std::time::Duration::from_millis(100);
    fixture.rebuild();
    fixture.remote.delay_ms.store(5_000, Ordering::SeqCst);
    let body = result(fixture.request("allowed", "timeout").await).await;
    assert_eq!(body["disposition"], "timed_out");
    let row = fixture.latest().await;
    assert_eq!(
        (&row["failed_role"], &row["failure"]),
        (&json!("generate"), &json!("timeout"))
    );
    assert!(row["generate_ms"].as_i64().unwrap() >= 100);
    assert!(row["check_ms"].is_null() && row["cost_micro_usd"].is_null());

    fixture.remote.delay_ms.store(0, Ordering::SeqCst);
    fixture.config.provider.endpoint = "http://127.0.0.1:1/messages".into();
    fixture.rebuild();
    let body = result(fixture.request("allowed", "connection").await).await;
    assert_eq!(body["disposition"], "connection_lost");
    assert_eq!(fixture.latest().await["failure"], "connection");
    fixture.close().await;

    for (mode, failure) in [
        ("wrong_check_model", "model_mismatch"),
        ("overrun", "usage_overrun"),
    ] {
        let fixture = Fixture::new().await;
        fixture.mode(mode);
        result(fixture.request("allowed", mode).await).await;
        assert_eq!(fixture.latest().await["failure"], failure);
        let report = fixture.recent(5, BudgetLimits::default()).await;
        assert_eq!(codes(&report), ["budget_blocked"]);
        fixture.close().await;
    }
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; mock auth/provider against isolated PostgreSQL"]
async fn disconnect_records_cancelled_with_the_running_stage_and_keeps_the_reservation() {
    let fixture = Fixture::new().await;
    for (role, calls) in [("generate", 1), ("check", 2), ("none", 0)] {
        fixture.remote.calls.lock().unwrap().clear();
        fixture
            .remote
            .delay_ms
            .store(if role == "check" { 0 } else { 5_000 }, Ordering::SeqCst);
        let response = fixture.request("allowed", role).await;
        let before: i64 = sqlx::query_scalar("SELECT charged_micro_usd FROM ai_budget")
            .fetch_one(&fixture.database)
            .await
            .unwrap();
        if role == "none" {
            // The client left before the body was ever read.
            drop(response);
        } else {
            let pending = tokio::spawn(async move { response.into_body().collect().await });
            while fixture.remote.calls.lock().unwrap().is_empty() {
                tokio::time::sleep(std::time::Duration::from_millis(1)).await;
            }
            // The checker call reads the delay when it arrives.
            fixture.remote.delay_ms.store(5_000, Ordering::SeqCst);
            while fixture.remote.calls.lock().unwrap().len() < calls {
                tokio::time::sleep(std::time::Duration::from_millis(1)).await;
            }
            tokio::time::sleep(std::time::Duration::from_millis(60)).await;
            pending.abort();
            assert!(pending.await.is_err_and(|error| error.is_cancelled()));
        }
        let mut row = fixture.latest().await;
        for _ in 0..200 {
            if row["outcome"] != "started" {
                break;
            }
            tokio::time::sleep(std::time::Duration::from_millis(10)).await;
            row = fixture.latest().await;
        }
        assert_eq!(row["outcome"], "cancelled", "{role}");
        assert!(row["elapsed_ms"].is_u64() && row["reserve_ms"].is_u64());
        assert!(row["failure"].is_null() && row["cost_micro_usd"].is_null());
        assert_eq!(row["generate_ms"].is_u64(), role != "none", "{role}");
        assert_eq!(row["check_ms"].is_u64(), role == "check", "{role}");
        if role == "none" {
            assert!(row["failed_role"].is_null());
        } else {
            assert_eq!(row["failed_role"], role);
            assert!(row[format!("{role}_ms")].as_i64().unwrap() >= 50, "{row}");
        }
        assert_eq!(row["generate_input_tokens"].is_u64(), role == "check");
        let after: i64 = sqlx::query_scalar("SELECT charged_micro_usd FROM ai_budget")
            .fetch_one(&fixture.database)
            .await
            .unwrap();
        assert_eq!(before, after, "cancellation never settles the reservation");
        sqlx::query("UPDATE ai_budget SET charged_micro_usd=0, day_charged_micro_usd=0")
            .execute(&fixture.database)
            .await
            .unwrap();
    }
    let report = fixture.recent(5, BudgetLimits::default()).await;
    // A cancellation is not a response time.
    assert_eq!(report["latency_ms"]["samples"], 0);
    let cancelled = &report["cancelled"];
    assert_eq!(cancelled["count"], 3);
    assert!(cancelled["elapsed_ms_p50"].is_u64());
    assert_eq!(
        cancelled["running_role"],
        json!({"generate": 1, "check": 1, "none": 1})
    );
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; mock auth/provider against isolated PostgreSQL"]
async fn a_failed_settlement_after_a_provider_failure_is_still_a_database_finding() {
    let fixture = Fixture::new().await;
    fixture.mode("generate_http_500");
    fixture.remote.delay_ms.store(300, Ordering::SeqCst);
    for call in 1..=2 {
        let (body, ()) = tokio::join!(
            async { result(fixture.request("allowed", "unsettled").await).await },
            async {
                while fixture.remote.calls.lock().unwrap().len() < call {
                    tokio::time::sleep(std::time::Duration::from_millis(1)).await;
                }
                sqlx::query("ALTER TABLE ai_budget RENAME TO hidden_budget")
                    .execute(&fixture.database)
                    .await
                    .unwrap();
            }
        );
        sqlx::query("ALTER TABLE hidden_budget RENAME TO ai_budget")
            .execute(&fixture.database)
            .await
            .unwrap();
        assert_eq!(body["disposition"], "failed");
        assert_eq!(fixture.latest().await["failure"], "provider_error");
        let report = fixture.recent(5, BudgetLimits::default()).await;
        let expected: &[&str] = if call == 2 { &["slow_database"] } else { &[] };
        assert_eq!(codes(&report), expected);
        if call == 2 {
            assert_eq!(report["findings"][0]["evidence"]["settlement_failed"], 2);
        }
    }
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; mock auth/provider against isolated PostgreSQL"]
async fn rejections_wait_in_memory_survive_a_failed_flush_and_are_added_once() {
    let mut fixture = Fixture::new().await;
    let rejections = fixture.config.rejections();
    let raw = |authorization: Option<String>, origin: bool, body: String| {
        let mut request =
            Request::post("/v1/suggestions").header("Content-Type", "application/json");
        if let Some(value) = authorization {
            request = request.header("Authorization", value);
        }
        if origin {
            request = request.header("Origin", "https://example.invalid");
        }
        let request = request.body(Body::from(body)).unwrap();
        let app = fixture.app.clone();
        async move { app.oneshot(request).await.unwrap().status() }
    };
    for _ in 0..3 {
        assert_eq!(
            raw(None, false, "{}".into()).await,
            StatusCode::UNAUTHORIZED
        );
    }
    let bearer = format!("Bearer {}", token("allowed"));
    for (authorization, origin, body, status) in [
        (None, true, "{}".to_owned(), StatusCode::FORBIDDEN),
        (
            Some(bearer.clone()),
            false,
            "{}".into(),
            StatusCode::BAD_REQUEST,
        ),
        (
            None,
            false,
            "x".repeat(33 * 1024),
            StatusCode::PAYLOAD_TOO_LARGE,
        ),
    ] {
        assert_eq!(raw(authorization, origin, body).await, status);
    }
    assert_eq!(
        fixture.request("stranger", "forbidden").await.status(),
        StatusCode::FORBIDDEN
    );
    fixture.remote.user_failure.store(true, Ordering::SeqCst);
    assert_eq!(
        fixture.request("allowed", "auth-down").await.status(),
        StatusCode::SERVICE_UNAVAILABLE
    );
    fixture.remote.user_failure.store(false, Ordering::SeqCst);
    let held = fixture.request("allowed", "held").await;
    assert_eq!(
        fixture.request("allowed", "duplicate").await.status(),
        StatusCode::CONFLICT
    );
    drop(held);
    for (sql, key) in [
        ("UPDATE ai_budget SET blocked=TRUE", "blocked"),
        (
            "UPDATE ai_budget SET blocked=FALSE, day_charged_micro_usd=100000",
            "day",
        ),
        (
            "UPDATE ai_budget SET day_charged_micro_usd=0, charged_micro_usd=100000",
            "month",
        ),
    ] {
        sqlx::query(sql).execute(&fixture.database).await.unwrap();
        assert_eq!(
            fixture.request("other", key).await.status(),
            StatusCode::TOO_MANY_REQUESTS,
            "{key}"
        );
    }
    sqlx::query("UPDATE ai_budget SET charged_micro_usd=0")
        .execute(&fixture.database)
        .await
        .unwrap();
    fixture.config.user_daily_requests = 1;
    fixture.rebuild();
    result(fixture.request("other", "only-one").await).await;
    assert_eq!(
        fixture.request("other", "user-limit").await.status(),
        StatusCode::TOO_MANY_REQUESTS
    );
    assert_eq!(
        fixture.rejections().await,
        json!({}),
        "no write per rejection"
    );

    sqlx::query("ALTER TABLE ai_rejections RENAME TO hidden")
        .execute(&fixture.database)
        .await
        .unwrap();
    assert!(rejections.flush(&fixture.database).await.is_err());
    sqlx::query("ALTER TABLE hidden RENAME TO ai_rejections")
        .execute(&fixture.database)
        .await
        .unwrap();
    let mut expected = json!({"auth_invalid": 3, "auth_forbidden": 1, "auth_unavailable": 1,
        "invalid_request": 3, "duplicate": 1, "budget_blocked": 1, "budget_day": 1,
        "budget_month": 1, "user_daily_limit": 1});
    for _ in 0..2 {
        rejections.flush(&fixture.database).await.unwrap();
        // Two buckets can hold one reason when the clock crosses five minutes; the report adds them.
        let report = fixture.recent(5, BudgetLimits::default()).await;
        assert_eq!(report["rejections"], expected);
    }
    assert_eq!(
        fixture.request("stranger", "again").await.status(),
        StatusCode::FORBIDDEN
    );
    rejections.flush(&fixture.database).await.unwrap();
    expected["auth_forbidden"] = json!(2);
    let report = fixture.recent(5, BudgetLimits::default()).await;
    assert_eq!(report["rejections"], expected);
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; report over isolated PostgreSQL"]
async fn findings_name_the_problem_and_stay_silent_for_small_or_healthy_samples() {
    let clear = "TRUNCATE ai_request_metrics, ai_rejections, ai_budget";
    let fixture = Fixture::new().await;
    let healthy = "100, 'accepted', 20000, 100, 0, 50, 12000, 7000, NULL, NULL";
    // Every row is settled.
    let columns = "cost_micro_usd, outcome, elapsed_ms, auth_ms, queue_ms, reserve_ms, generate_ms, check_ms, failed_role, failure";
    let limits = BudgetLimits {
        month: Some(1_000_000),
        day: Some(100_000),
    };
    for (bad, expected) in [
        (
            "'failed', 9000, 100, 0, 50, 9000, NULL, 'generate', 'output_limit'",
            "output_limit",
        ),
        (
            "'timed_out', 30000, 100, 0, 50, 29000, NULL, 'generate', 'timeout'",
            "provider_timeout",
        ),
        (
            "'failed', 900, 100, 0, 50, 700, NULL, 'generate', 'overloaded'",
            "provider_overloaded",
        ),
        (
            "'budget_limit', 900, 100, 0, 50, 700, NULL, 'generate', 'rate_limited'",
            "provider_rate_limited",
        ),
        (
            "'failed', 900, 100, 0, 50, 700, NULL, 'generate', 'provider_rejected'",
            "provider_errors",
        ),
        (
            "'failed', 100, 100, 0, 50, 0, NULL, 'generate', 'input_too_large'",
            "input_too_large",
        ),
        (
            "'failed', 9000, 100, 0, 50, 4000, 4000, 'check', 'invalid_check'",
            "invalid_output",
        ),
        (
            "'failed', 9000, 100, 0, 50, 8000, NULL, 'generate', 'refusal'",
            "model_refused",
        ),
        (
            "'accepted', 50000, 100, 0, 50, 41000, 8000, NULL, NULL",
            "slow_total",
        ),
        (
            "'accepted', 25000, 100, 9000, 50, 9000, 6000, NULL, NULL",
            "capacity",
        ),
        (
            "'accepted', 25000, 9000, 0, 50, 9000, 6000, NULL, NULL",
            "slow_auth",
        ),
        (
            "'accepted', 25000, 100, 0, 5000, 9000, 6000, NULL, NULL",
            "slow_database",
        ),
        (
            "'rejected', 20000, 100, 0, 50, 12000, 7000, 'check', 'check_rejected'",
            "check_refused",
        ),
        (
            "'cancelled', 28000, 100, 0, 50, 27000, NULL, 'generate', NULL",
            "cancelled",
        ),
    ] {
        sqlx::query(clear).execute(&fixture.database).await.unwrap();
        let bad = &format!("100, {bad}");
        fixture.metrics(4, columns, healthy).await;
        fixture.metrics(1, columns, bad).await;
        let report = fixture.recent(15, limits).await;
        assert_eq!(codes(&report), [""; 0], "one request: {expected}");
        fixture.metrics(2, columns, bad).await;
        let report = fixture.recent(15, limits).await;
        assert_eq!(codes(&report), [expected], "{report}");
        // Two bad requests alone are below the sample minimum.
        sqlx::query(clear).execute(&fixture.database).await.unwrap();
        fixture.metrics(2, columns, bad).await;
        let report = fixture.recent(15, limits).await;
        assert_eq!(codes(&report), [""; 0], "small sample: {expected}");
    }
    sqlx::query(clear).execute(&fixture.database).await.unwrap();
    fixture
        .metrics(
            5,
            columns,
            "100, 'accepted', 50000, 100, 0, 50, 8000, 41000, NULL, NULL",
        )
        .await;
    let report = fixture.recent(15, limits).await;
    assert_eq!(report["findings"][0]["evidence"]["slowest_stage"], "check");
    assert!(
        report["findings"][0]["action"]
            .as_str()
            .unwrap()
            .contains("check")
    );

    for (reason, count, expected) in [
        ("capacity", 2, "capacity"),
        ("auth_timeout", 2, "slow_auth"),
        ("database_unavailable", 2, "slow_database"),
        ("budget_day", 2, "budget_day"),
        ("budget_month", 2, "budget_month"),
        ("budget_blocked", 2, "budget_blocked"),
        ("auth_invalid", 20, "auth_burst"),
    ] {
        for (count, found) in [(count / 2, vec![]), (count, vec![expected])] {
            sqlx::query(clear).execute(&fixture.database).await.unwrap();
            sqlx::query("INSERT INTO ai_rejections VALUES (CURRENT_TIMESTAMP - INTERVAL '1 minute', $1, $2)")
                .bind(reason)
                .bind(count)
                .execute(&fixture.database)
                .await
                .unwrap();
            let report = fixture.recent(15, limits).await;
            assert_eq!(codes(&report), found, "{reason} {count}");
        }
    }

    for (month, day, found) in [
        (799_999, 79_999, vec![]),
        (800_000, 79_999, vec!["budget_month"]),
        (799_999, 80_000, vec!["budget_day"]),
    ] {
        sqlx::query(clear).execute(&fixture.database).await.unwrap();
        sqlx::query("INSERT INTO ai_budget(singleton, month, charged_micro_usd, day, day_charged_micro_usd) SELECT TRUE, to_char(t, 'YYYY-MM'), $1, to_char(t, 'YYYY-MM-DD'), $2 FROM (SELECT CURRENT_TIMESTAMP AT TIME ZONE 'UTC' AS t) now")
            .bind(month)
            .bind(day)
            .execute(&fixture.database)
            .await
            .unwrap();
        let report = fixture.recent(15, limits).await;
        assert_eq!(report["budget"]["month_used_micro_usd"], month);
        assert_eq!(report["budget"]["includes_in_flight_reservations"], true);
        assert_eq!(codes(&report), found);
        let unknown = fixture.recent(15, BudgetLimits::default()).await;
        assert_eq!(codes(&unknown), [""; 0], "no limit, no share");
        assert!(unknown["budget"]["day_limit_micro_usd"].is_null());
    }
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; report over isolated PostgreSQL"]
async fn consecutive_recent_windows_miss_no_late_finish_or_late_flush() {
    let fixture = Fixture::new().await;
    // Started 16 minutes ago and finished 14 minutes ago: the previous run saw only 'started'.
    fixture
        .metrics(
            1,
            "started_at, outcome, elapsed_ms",
            "CURRENT_TIMESTAMP - INTERVAL '16 minutes', 'accepted', 120000",
        )
        .await;
    fixture
        .metrics(
            1,
            "started_at, outcome, elapsed_ms",
            "CURRENT_TIMESTAMP - INTERVAL '17 minutes', 'accepted', 1000",
        )
        .await;
    // The bucket that was still open or unflushed at the previous run.
    sqlx::query(
        "INSERT INTO ai_rejections SELECT to_timestamp(floor((extract(epoch FROM CURRENT_TIMESTAMP) - 960) / 300) * 300 - offset_s), 'capacity', n
         FROM (VALUES (0, 1), (300, 10)) v(offset_s, n)",
    )
    .execute(&fixture.database)
    .await
    .unwrap();
    let report = fixture.recent(15, BudgetLimits::default()).await;
    assert_eq!(report["requests"], 1);
    assert_eq!(report["rejections"], json!({"capacity": 1}));
    fixture.close().await;
}
