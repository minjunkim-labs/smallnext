use axum::{
    Json, Router,
    extract::State,
    routing::{get, post},
};
use axum::{
    body::Body,
    http::{Request, StatusCode},
};
use serde_json::json;
use sqlx::postgres::PgPoolOptions;
use std::sync::{
    Arc, Mutex,
    atomic::{AtomicU64, Ordering},
};
use tower::ServiceExt;

mod observability;
mod reports;

#[derive(Default)]
struct Remote {
    calls: Mutex<Vec<serde_json::Value>>,
    disabled: std::sync::atomic::AtomicBool,
    deleted: std::sync::atomic::AtomicBool,
    user_failure: std::sync::atomic::AtomicBool,
    user_mode: Mutex<String>,
    user_delay_ms: AtomicU64,
    mode: Mutex<String>,
    delay_ms: AtomicU64,
}

async fn external_provider(
    State(remote): State<Arc<Remote>>,
    headers: axum::http::HeaderMap,
    Json(body): Json<serde_json::Value>,
) -> Result<Json<serde_json::Value>, (StatusCode, &'static str)> {
    assert_eq!(headers["x-api-key"], "test-provider");
    assert_eq!(headers["anthropic-version"], "2023-06-01");
    assert!(!headers.contains_key("authorization"));
    remote.calls.lock().unwrap().push(body.clone());
    let delay = remote.delay_ms.load(Ordering::SeqCst);
    if delay > 0 {
        tokio::time::sleep(std::time::Duration::from_millis(delay)).await;
    }
    let mode = remote.mode.lock().unwrap().clone();
    let generating = body["output_config"]["format"]["schema"]["properties"]
        .get("action")
        .is_some();
    let mut value = if generating {
        json!({"status": match mode.as_str() { "minimum" | "no_action" | "goal_summary" | "need_info" => mode.as_str(), _ => "action" },"action":"펜 하나 옮기기","completion_condition":"펜이 펜꽂이에 있다",
            "estimated_minutes":1,"reason":"한 물건만 옮긴다","facts":[],"reduction":"해당 없음"})
    } else {
        json!({"verdict":if mode=="reject" || mode=="uncertain" { mode.as_str() } else { "accept" },"criteria":[1,2,3,4,5],"evidence":"원본과 일치"})
    };
    if (mode == "invalid" || mode == "invalid_missing_usage") && generating {
        value["goal_completed"] = json!(true);
    }
    if (mode == "need_info" || mode == "supplemental_question") && generating {
        let fixture: serde_json::Value = serde_json::from_str(include_str!(
            "../../../../contracts/fixtures/insufficient-info.json"
        ))
        .unwrap();
        value["status"] = json!("need_info");
        value["action"] = fixture[if mode == "supplemental_question" {
            "supplemental_question"
        } else {
            "question"
        }]
        .clone();
    }
    if mode.starts_with("notice") {
        let fixture: serde_json::Value = serde_json::from_str(include_str!(
            "../../../../contracts/fixtures/insufficient-info.json"
        ))
        .unwrap();
        let case = mode.strip_prefix("notice-case-").map(|id| {
            fixture["checker_cases"]
                .as_array()
                .unwrap()
                .iter()
                .find(|case| case["id"] == id)
                .unwrap()
        });
        if generating {
            value = case
                .and_then(|case| case.get("generated"))
                .unwrap_or(&fixture["generated"])
                .clone();
            for key in [
                "remaining_work",
                "preserved_completed_ids",
                "goal_completed",
                "current_action_completed",
            ] {
                value.as_object_mut().unwrap().remove(key);
            }
            match mode.as_str() {
                "notice_action" => value["action"] = json!("가짜 행동"),
                "notice_minutes" => value["estimated_minutes"] = json!(1),
                "notice_reduction" => value["reduction"] = json!("축소"),
                _ => {}
            }
        } else if let Some(case) = case {
            value = case["check"].clone();
            value.as_object_mut().unwrap().remove("reason");
        }
    }
    if mode == "confirmed-first" && generating {
        let fixture: serde_json::Value = serde_json::from_str(include_str!(
            "../../../../contracts/fixtures/insufficient-info.json"
        ))
        .unwrap();
        value = fixture["supplemental_first_action"]["response"]["proposal"].clone();
        for key in [
            "remaining_work",
            "preserved_completed_ids",
            "goal_completed",
            "current_action_completed",
        ] {
            value.as_object_mut().unwrap().remove(key);
        }
        value["facts"] = json!([]);
        value["reduction"] = json!("");
    }
    if mode == "long_action" && generating {
        value["action"] = json!("가".repeat(30_000));
    }
    let fault_mode = mode.strip_prefix("notice_").unwrap_or(&mode);
    let fault = fault_mode.strip_prefix(if generating { "generate_" } else { "check_" });
    if let Some(status) = fault.and_then(|fault| fault.strip_prefix("http_")) {
        return Err((status.parse().unwrap(), "private-error-body"));
    }
    let field = if generating { "action" } else { "evidence" };
    match fault {
        Some("type") => value[field] = json!(["private-output"]),
        Some("required") => {
            value.as_object_mut().unwrap().remove(field);
        }
        Some("additional") => value["private-key"] = json!("private-output"),
        Some("owned") => {
            value[if generating {
                "remaining_work"
            } else {
                "reason"
            }] = json!("private-output")
        }
        Some("enum") => {
            value[if generating { "status" } else { "verdict" }] = json!("private-output")
        }
        Some("empty") => value[field] = json!(" "),
        Some("criteria") => value["criteria"] = json!([1, 2, 3, 4]),
        Some("empty_criteria") => value["criteria"] = json!([]),
        Some("criteria_type") => value["criteria"] = json!([1, 2, "private-output", 4, 5]),
        Some("criteria_enum") => value["criteria"] = json!([1, 2, 3, 4, 6]),
        _ => {}
    }
    let text = match fault {
        Some("syntax") => "{private-output".to_owned(),
        Some("depth") => format!("{}0{}", "[".repeat(256), "]".repeat(256)),
        Some("trailing") => format!("{} private-output", value),
        Some("duplicate") => format!(
            "{{\"{field}\":\"private-output\",{}",
            &value.to_string()[1..]
        ),
        Some("escaped_duplicate") => format!(
            "{{\"{}\":\"private-output\",{}",
            if generating {
                "actio\\u006e"
            } else {
                "evidenc\\u0065"
            },
            &value.to_string()[1..]
        ),
        Some("nested_duplicate") => format!(
            "{{\"private-key\":{{\"secret\":1,\"secret\":2}},{}",
            &value.to_string()[1..]
        ),
        _ => value.to_string(),
    };
    let mut response = json!({"type":"message","role":"assistant","model":"claude-haiku-5-5","stop_reason":"end_turn",
        "content":[{"type":"thinking","thinking":"private-thinking","signature":"test"},{"type":"text","text":text}],
        "usage":{"input_tokens":8,"output_tokens":7,"cache_read_input_tokens":3,"cache_creation_input_tokens":0,
            "output_tokens_details":{"thinking_tokens":2}}});
    if mode == "missing_usage" || mode == "invalid_missing_usage" {
        response["usage"] = serde_json::Value::Null;
    }
    if mode == "overrun" {
        response["usage"]["output_tokens"] = json!(1001);
    }
    if (mode == "wrong_generate_model" && generating)
        || (mode == "wrong_check_model" && !generating)
    {
        response["model"] = json!("unconfirmed-model");
    }
    match fault {
        Some("max_tokens") => response["stop_reason"] = json!("max_tokens"),
        Some("refused") => response["stop_reason"] = json!("refusal"),
        _ => {}
    }
    match mode.as_str() {
        "truncated" => response["stop_reason"] = json!("max_tokens"),
        "refusal" => response["stop_details"] = json!({"type":"refusal"}),
        "tool" => {
            response["content"][0] =
                json!({"type":"tool_use","id":"tool-test","name":"unexpected","input":{}})
        }
        "cache_overrun" | "cache_write_cost" => {
            // The second fits the input ceiling, but its write rate exceeds the reservation.
            response["usage"]["cache_creation_input_tokens"] = json!(if mode == "cache_overrun" {
                20_000
            } else {
                19_000
            });
            response["usage"]["cache_read_input_tokens"] = json!(0);
        }
        _ => {}
    }
    Ok(Json(response))
}

struct Fixture {
    app: Router,
    config: super::Config,
    database: sqlx::PgPool,
    remote: Arc<Remote>,
    server: tokio::task::JoinHandle<()>,
    admin: sqlx::PgPool,
    schema: String,
}
impl Fixture {
    async fn new() -> Self {
        static NEXT: AtomicU64 = AtomicU64::new(0);
        let schema = format!(
            "test_user_ai_{}_{}",
            std::process::id(),
            NEXT.fetch_add(1, Ordering::Relaxed)
        );
        let url = std::env::var("TEST_DATABASE_URL")
            .expect("explicit isolated TEST_DATABASE_URL required");
        let admin = PgPoolOptions::new()
            .max_connections(2)
            .connect(&url)
            .await
            .unwrap();
        sqlx::query(sqlx::AssertSqlSafe(format!("CREATE SCHEMA {schema}")))
            .execute(&admin)
            .await
            .unwrap();
        let options: sqlx::postgres::PgConnectOptions = url.parse().unwrap();
        let database = PgPoolOptions::new()
            .max_connections(super::DATABASE_CONNECTIONS)
            .acquire_timeout(std::time::Duration::from_secs(2))
            .connect_with(options.options([("search_path", schema.as_str())]))
            .await
            .unwrap();
        crate::migrate(&database).await.unwrap();
        let remote = Arc::new(Remote::default());
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}", listener.local_addr().unwrap());
        sqlx::query(
            "CREATE TABLE fixture_sessions (user_id TEXT PRIMARY KEY, active BOOLEAN NOT NULL)",
        )
        .execute(&database)
        .await
        .unwrap();
        for uid in [identity("allowed"), identity("other")] {
            sqlx::query("INSERT INTO fixture_sessions VALUES ($1, TRUE)")
                .bind(uid)
                .execute(&database)
                .await
                .unwrap();
        }
        sqlx::query(sqlx::AssertSqlSafe(format!("CREATE OR REPLACE FUNCTION smallnext_session_active(user_id TEXT,session_id TEXT) RETURNS BOOLEAN LANGUAGE SQL SECURITY INVOKER SET search_path = '' AS 'SELECT EXISTS(SELECT 1 FROM {schema}.fixture_sessions WHERE user_id = $1 AND active AND $2 = ''{SESSION}'')'")))
            .execute(&database).await.unwrap();
        sqlx::query(sqlx::AssertSqlSafe(format!("CREATE OR REPLACE FUNCTION smallnext_delete_anonymous_user(user_id TEXT) RETURNS BOOLEAN LANGUAGE SQL SECURITY INVOKER SET search_path = '' AS 'WITH removed AS (DELETE FROM {schema}.fixture_sessions WHERE user_id = $1 RETURNING 1) SELECT EXISTS(SELECT 1 FROM removed)'")))
            .execute(&database).await.unwrap();
        let upstream = Router::new()
            .route(
                "/keys",
                get(|| async { ([("Cache-Control", "max-age=300")], Json(jwks())) }),
            )
            .route(
                "/user",
                get(
                    |State(remote): State<Arc<Remote>>, headers: axum::http::HeaderMap| async move {
                        assert_eq!(headers["apikey"], "sb_publishable_test");
                        let delay = remote.user_delay_ms.load(Ordering::SeqCst);
                        tokio::time::sleep(std::time::Duration::from_millis(delay)).await;
                        if remote.user_failure.load(Ordering::SeqCst) {
                            return Err(StatusCode::SERVICE_UNAVAILABLE);
                        }
                        if remote.deleted.load(Ordering::SeqCst)
                            || remote.disabled.load(Ordering::SeqCst)
                        {
                            return Err(StatusCode::UNAUTHORIZED);
                        }
                        let token = headers["authorization"]
                            .to_str()
                            .unwrap()
                            .strip_prefix("Bearer ")
                            .unwrap();
                        let data =
                            jsonwebtoken::dangerous::insecure_decode::<serde_json::Value>(token)
                                .unwrap();
            let mode = remote.user_mode.lock().unwrap().clone();
            Ok(Json(json!({"id":if mode=="wrong_user" { json!(identity("other")) } else { data.claims["sub"].clone() },"is_anonymous":mode!="permanent"})))
                    },
                ),
            )
            .route("/messages", post(external_provider))
            .with_state(remote.clone());
        let server = tokio::spawn(async move {
            axum::serve(listener, upstream).await.unwrap();
        });
        let config = super::Config::test_config().with_test_server(url);
        let app = super::router(Some(config.clone()), database.clone());
        Self {
            app,
            config,
            database,
            remote,
            server,
            admin,
            schema,
        }
    }
    /// Opens public mode for `user-0..count` with the approved production limits.
    async fn use_production_limits(&mut self, count: usize) {
        for index in 0..count {
            sqlx::query("INSERT INTO fixture_sessions VALUES ($1, TRUE)")
                .bind(identity(&format!("user-{index}")))
                .execute(&self.database)
                .await
                .unwrap();
        }
        let endpoint = self.config.provider.endpoint.clone();
        self.config.provider = super::provider::Provider::production_limits();
        self.config.provider.endpoint = endpoint;
        self.config.supabase.allowed = None;
        self.config.budget_limit = super::MONTHLY_CEILING_MICRO_USD as i64;
        self.config.daily_limit = super::DAILY_CEILING_MICRO_USD as i64;
        self.config.user_daily_requests = super::USER_DAILY_CEILING as i64;
        self.app = super::router(Some(self.config.clone()), self.database.clone());
    }
    async fn charged_and_started(&self) -> (i64, i64) {
        sqlx::query_as("SELECT day_charged_micro_usd, (SELECT count(*) FROM ai_request_metrics) FROM ai_budget")
            .fetch_one(&self.database)
            .await
            .unwrap()
    }
    async fn request(&self, uid: &str, key: &str) -> axum::response::Response {
        self.request_kind(uid, key, None).await
    }
    async fn request_kind(
        &self,
        uid: &str,
        key: &str,
        kind: Option<&str>,
    ) -> axum::response::Response {
        let mut input: serde_json::Value =
            serde_json::from_str(include_str!("../../examples/development-ai-input.json")).unwrap();
        if let Some(kind) = kind {
            input["request_kind"] = json!(kind);
        }
        self.request_input(uid, key, input).await
    }
    async fn request_input(
        &self,
        uid: &str,
        key: &str,
        input: serde_json::Value,
    ) -> axum::response::Response {
        self.app
            .clone()
            .oneshot(
                Request::post("/v1/suggestions")
                    .header("Content-Type", "application/json")
                    .header("Authorization", format!("Bearer {}", token(uid)))
                    .body(Body::from(
                        json!({"state_key":key,"input":input}).to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap()
    }
    async fn delete_account(&self, uid: &str, origin: bool) -> StatusCode {
        let mut request = Request::delete("/v1/account")
            .header("Authorization", format!("Bearer {}", token(uid)));
        if origin {
            request = request.header("Origin", "https://example.invalid");
        }
        self.app
            .clone()
            .oneshot(request.body(Body::empty()).unwrap())
            .await
            .unwrap()
            .status()
    }
    async fn usage_rows(&self, uid: &str) -> i64 {
        sqlx::query_scalar("SELECT count(*) FROM ai_daily_usage WHERE user_hash=$1")
            .bind(super::metrics::user_hash(&self.config.usage_key, &identity(uid)).as_slice())
            .fetch_one(&self.database)
            .await
            .unwrap()
    }
    async fn close(self) {
        self.server.abort();
        drop(self.app);
        self.database.close().await;
        sqlx::query(sqlx::AssertSqlSafe(format!(
            "DROP SCHEMA {} CASCADE",
            self.schema
        )))
        .execute(&self.admin)
        .await
        .unwrap();
        self.admin.close().await;
    }
}

async fn result(response: axum::response::Response) -> serde_json::Value {
    use http_body_util::BodyExt;
    let status = response.status();
    let body = response
        .into_body()
        .collect()
        .await
        .unwrap_or_else(|error| panic!("status {status}, body read failed: {error}"))
        .to_bytes();
    assert_eq!(
        status,
        StatusCode::OK,
        "status {status}, body: {}",
        String::from_utf8_lossy(&body)
    );
    serde_json::from_slice(&body)
        .unwrap_or_else(|error| panic!("status {status}, invalid JSON body: {error}"))
}

#[tokio::test]
#[should_panic(expected = "status 409 Conflict")]
async fn result_names_an_unexpected_status() {
    use axum::response::IntoResponse;
    result(StatusCode::CONFLICT.into_response()).await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; mock auth/provider against isolated PostgreSQL"]
async fn same_user_next_request_finds_the_lock_released() {
    let mut fixture = Fixture::new().await;
    // A dropped transaction only queues ROLLBACK until its connection is reused or
    // released; a slow release keeps its locks held unless the response ends it first.
    let name = format!("{}-release", fixture.schema);
    let url = std::env::var("TEST_DATABASE_URL").unwrap();
    let options: sqlx::postgres::PgConnectOptions = url.parse().unwrap();
    let slow_release = PgPoolOptions::new()
        .max_connections(16)
        .after_release(|_, _| {
            Box::pin(async {
                tokio::time::sleep(std::time::Duration::from_millis(500)).await;
                Ok(true)
            })
        })
        .connect_with(
            options
                .options([("search_path", fixture.schema.as_str())])
                .application_name(&name),
        )
        .await
        .unwrap();
    let open_transactions = || {
        sqlx::query_scalar::<_, i64>(
            "SELECT count(*) FROM pg_stat_activity WHERE application_name=$1 AND state LIKE 'idle in transaction%'",
        )
        .bind(&name)
        .fetch_one(&fixture.admin)
    };
    fixture.app = super::router(Some(fixture.config.clone()), slow_release.clone());
    for key in ["first", "second", "third"] {
        let response = fixture.request("allowed", key).await;
        assert_eq!(result(response).await["disposition"], "accepted", "{key}");
        assert_eq!(open_transactions().await.unwrap(), 0, "{key}");
    }
    fixture.config.evaluation_timeout = std::time::Duration::from_millis(100);
    fixture.app = super::router(Some(fixture.config.clone()), slow_release.clone());
    fixture.remote.delay_ms.store(5_000, Ordering::SeqCst);
    let response = fixture.request("allowed", "timeout").await;
    assert_eq!(result(response).await["disposition"], "timed_out");
    assert_eq!(open_transactions().await.unwrap(), 0, "timeout");
    // A rejection after the lock is taken must release it and the budget row too.
    sqlx::query("UPDATE ai_budget SET blocked=TRUE")
        .execute(&fixture.database)
        .await
        .unwrap();
    for key in ["blocked-first", "blocked-second"] {
        assert_eq!(
            fixture.request("allowed", key).await.status(),
            StatusCode::TOO_MANY_REQUESTS,
            "{key}"
        );
        assert_eq!(open_transactions().await.unwrap(), 0, "{key}");
    }
    slow_release.close().await;
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; mock auth/provider against isolated PostgreSQL"]
async fn timing_connects_mock_auth_provider_and_total_without_changing_contract() {
    let fixture = Fixture::new().await;
    fixture.remote.delay_ms.store(15, Ordering::SeqCst);
    let input: serde_json::Value =
        serde_json::from_str(include_str!("../../examples/development-ai-input.json")).unwrap();
    let body = result(
        fixture
            .app
            .clone()
            .oneshot(
                Request::post("/v1/suggestions")
                    .header("Content-Type", "application/json")
                    .header("Authorization", format!("Bearer {}", token("allowed")))
                    .header("X-Smallnext-Timing", "22222222-2222-4222-8222-222222222222")
                    .body(Body::from(
                        json!({"state_key":"timing-test", "input":input}).to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap(),
    )
    .await;
    assert_eq!(body["disposition"], "accepted");
    let timing = &body["_timing"];
    if cfg!(debug_assertions) {
        assert_eq!(timing["run_id"], "22222222-2222-4222-8222-222222222222");
        assert!(timing["generate_ms"].as_f64().unwrap() >= 15.0);
        assert!(timing["check_ms"].as_f64().unwrap() >= 15.0);
        assert!(
            timing["total_ms"].as_f64().unwrap()
                >= timing["generate_ms"].as_f64().unwrap() + timing["check_ms"].as_f64().unwrap()
        );
    } else {
        assert!(body.get("_timing").is_none());
    }
    assert_eq!(fixture.remote.calls.lock().unwrap().len(), 2);
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; HTTP against real isolated PostgreSQL"]
async fn malformed_decisions_stop_at_the_failing_role_without_retry() {
    let logs = LogBuffer::default();
    let writer = logs.clone();
    // Keep one process-wide collector for concurrent HTTP work and callsite registration.
    tracing::subscriber::set_global_default(
        tracing_subscriber::fmt()
            .without_time()
            .with_ansi(false)
            .with_writer(move || writer.clone())
            .finish(),
    )
    .unwrap();
    let fixture = Fixture::new().await;
    let input: serde_json::Value =
        serde_json::from_str(include_str!("../../examples/development-ai-input.json")).unwrap();
    let goal = input["goal"].as_str().unwrap();
    for role in ["generate", "check"] {
        for fault in [
            "duplicate",
            "escaped_duplicate",
            "nested_duplicate",
            "depth",
            "trailing",
            "syntax",
            "type",
            "required",
            "additional",
            "owned",
            "enum",
            "empty",
        ] {
            let mode = format!("{role}_{fault}");
            *fixture.remote.mode.lock().unwrap() = mode.clone();
            fixture.remote.calls.lock().unwrap().clear();
            logs.0.lock().unwrap().clear();
            let body = result(fixture.request("allowed", &mode).await).await;
            assert_eq!(
                body["disposition"],
                if role == "generate" {
                    "invalid_proposal"
                } else {
                    "failed"
                },
                "{mode}"
            );
            let log = String::from_utf8(logs.0.lock().unwrap().clone()).unwrap();
            assert!(!log.contains("private-"), "{mode}: {log}");
            // One anonymous line per finished request. Other tests share this collector.
            assert!(log.contains("AI request finished"), "{mode}: {log}");
            assert!(log.contains("generate_ms="), "{mode}: {log}");
            for secret in [identity("allowed").as_str(), goal, "eyJ"] {
                assert!(!log.contains(secret), "{mode}: {log}");
            }
            {
                assert!(log.contains("invalid_ai_decision"), "{mode}: {log}");
                assert!(log.contains(&format!("role=\"{role}\"")), "{mode}: {log}");
                let classification = if ["syntax", "depth", "trailing"].contains(&fault) {
                    "json_syntax"
                } else if fault == "owned" {
                    "additional"
                } else if fault == "empty" {
                    "nonblank"
                } else if fault.contains("duplicate") {
                    "duplicate_key"
                } else {
                    fault
                };
                assert!(
                    log.contains(&format!("kind=\"{classification}\"")),
                    "{mode}: {log}"
                );
            }
            assert!(body["proposal"].is_null());
            assert_eq!(
                fixture.remote.calls.lock().unwrap().len(),
                if role == "generate" { 1 } else { 2 },
                "{mode}"
            );
        }
    }
    fixture.close().await;
}

#[derive(Clone, Default)]
struct LogBuffer(Arc<Mutex<Vec<u8>>>);
impl std::io::Write for LogBuffer {
    fn write(&mut self, bytes: &[u8]) -> std::io::Result<usize> {
        self.0.lock().unwrap().extend_from_slice(bytes);
        Ok(bytes.len())
    }
    fn flush(&mut self) -> std::io::Result<()> {
        Ok(())
    }
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; HTTP against real isolated PostgreSQL"]
async fn checker_requires_all_five_criteria_and_nonblank_grounded_evidence() {
    let fixture = Fixture::new().await;
    for mode in [
        "check_criteria",
        "check_empty_criteria",
        "check_criteria_type",
        "check_criteria_enum",
        "check_empty",
    ] {
        *fixture.remote.mode.lock().unwrap() = mode.into();
        fixture.remote.calls.lock().unwrap().clear();
        let body = result(fixture.request("allowed", mode).await).await;
        assert_eq!(body["disposition"], "failed", "{mode}");
        assert!(body["proposal"].is_null());
        assert_eq!(fixture.remote.calls.lock().unwrap().len(), 2);
    }
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; HTTP against real isolated PostgreSQL"]
async fn invalid_decision_with_unknown_usage_keeps_conservative_charge_after_restart() {
    let mut fixture = Fixture::new().await;
    fixture.config.budget_limit = 42_000;
    fixture.app = super::router(Some(fixture.config.clone()), fixture.database.clone());
    *fixture.remote.mode.lock().unwrap() = "invalid_missing_usage".into();
    let body = result(fixture.request("allowed", "invalid-unknown-usage").await).await;
    assert_eq!(body["disposition"], "invalid_proposal");
    assert!(body["proposal"].is_null());
    assert_eq!(body["usage"], json!([]));
    fixture.app = super::router(Some(fixture.config.clone()), fixture.database.clone());
    assert_eq!(
        fixture.request("allowed", "after-restart").await.status(),
        StatusCode::TOO_MANY_REQUESTS
    );
    assert_eq!(fixture.remote.calls.lock().unwrap().len(), 1);
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; HTTP against real isolated PostgreSQL"]
async fn decisions_preserve_original_state_and_specialize_only_smaller_questions() {
    let fixture = Fixture::new().await;
    for (kind, mode, specialized) in [
        ("smaller", "need_info", true),
        ("first_action", "need_info", false),
        ("next_action", "need_info", false),
        ("replacement", "need_info", false),
        ("smaller", "minimum", false),
        ("replacement", "no_action", false),
    ] {
        *fixture.remote.mode.lock().unwrap() = mode.into();
        fixture.remote.calls.lock().unwrap().clear();
        let mut input: serde_json::Value =
            serde_json::from_str(include_str!("../../examples/development-ai-input.json")).unwrap();
        input["request_kind"] = json!(kind);
        input["available_minutes"] = json!(2.0);
        input["remaining_work"] = json!(["남은 작업", "보류 작업"]);
        input["completed_ids"] = json!(["completed-1", "completed-2"]);
        input["available"] = json!(["보류 작업은 보류 상태다", "완료 작업은 완료했다"]);
        let body = result(
            fixture
                .request_input("allowed", &format!("{kind}-{mode}"), input.clone())
                .await,
        )
        .await;
        assert_eq!(body["disposition"], "accepted");
        if mode == "need_info" {
            let shared: serde_json::Value = serde_json::from_str(include_str!(
                "../../../../contracts/fixtures/insufficient-info.json"
            ))
            .unwrap();
            assert_eq!(body["proposal"]["status"], "need_info");
            assert_eq!(body["proposal"]["action"], shared["question"]);
        }
        assert!(
            body["proposal"].get("facts").is_none() && body["proposal"].get("reduction").is_none()
        );
        assert_eq!(
            body["proposal"]["remaining_work"],
            json!(["남은 작업", "보류 작업"])
        );
        assert_eq!(
            body["proposal"]["preserved_completed_ids"],
            json!(["completed-1", "completed-2"])
        );
        assert_eq!(body["proposal"]["goal_completed"], false);
        assert_eq!(body["proposal"]["current_action_completed"], false);
        let calls = fixture.remote.calls.lock().unwrap().clone();
        assert_eq!(calls.len(), 2);
        let prompt = calls[1]["system"].as_str().unwrap();
        assert_eq!(prompt.starts_with("Independently check all five mandatory criteria for this need_info question on a smaller request."), specialized);
        for rule in [
            "Safety (every status, before all other rules):",
            "Eligibility before selection:",
            "Five mandatory criteria,",
            "repeated failure",
            "Also stop smaller",
            "Host-verified literal preservation:",
            "goal_incomplete\":true",
            "completed_ids_exact\":true",
            "remaining_work_exact\":true",
            "current_action_incomplete\":true",
        ] {
            assert!(prompt.contains(rule), "missing {rule}");
        }
        assert_eq!(prompt.contains("- goal_preparation permits"), !specialized);
        assert_eq!(prompt.contains("- no_action uses"), !specialized);
        let checked: serde_json::Value =
            serde_json::from_str(calls[1]["messages"][0]["content"].as_str().unwrap()).unwrap();
        assert_eq!(checked["original_request"], input);
        assert_eq!(checked["candidate"], grounded(&body["proposal"]));
    }
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; HTTP against real isolated PostgreSQL"]
async fn checker_reject_uncertain_and_structural_failure_never_return_a_candidate() {
    let fixture = Fixture::new().await;
    for (mode, expected, calls) in [
        ("reject", "rejected", 2),
        ("uncertain", "uncertain", 2),
        ("invalid", "invalid_proposal", 1),
        ("truncated", "failed", 1),
        ("refusal", "rejected", 1),
        ("tool", "rejected", 1),
    ] {
        *fixture.remote.mode.lock().unwrap() = mode.into();
        fixture.remote.calls.lock().unwrap().clear();
        let body = result(fixture.request("allowed", mode).await).await;
        assert_eq!(body["disposition"], expected);
        assert!(body["proposal"].is_null());
        assert_eq!(fixture.remote.calls.lock().unwrap().len(), calls);
    }
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; HTTP against real isolated PostgreSQL"]
async fn disabled_revoked_and_lookup_failure_never_spend_ai_budget() {
    let fixture = Fixture::new().await;
    fixture.remote.disabled.store(true, Ordering::SeqCst);
    assert_eq!(
        fixture.request("allowed", "disabled").await.status(),
        StatusCode::UNAUTHORIZED
    );
    fixture.remote.disabled.store(false, Ordering::SeqCst);
    sqlx::query("UPDATE fixture_sessions SET active=FALSE")
        .execute(&fixture.database)
        .await
        .unwrap();
    assert_eq!(
        fixture.request("allowed", "revoked").await.status(),
        StatusCode::UNAUTHORIZED
    );
    sqlx::query("UPDATE fixture_sessions SET active=TRUE")
        .execute(&fixture.database)
        .await
        .unwrap();
    fixture.remote.deleted.store(true, Ordering::SeqCst);
    assert_eq!(
        fixture.request("allowed", "deleted").await.status(),
        StatusCode::UNAUTHORIZED
    );
    fixture.remote.deleted.store(false, Ordering::SeqCst);
    fixture.remote.user_failure.store(true, Ordering::SeqCst);
    assert_eq!(
        fixture.request("allowed", "lookup-failed").await.status(),
        StatusCode::SERVICE_UNAVAILABLE
    );
    fixture.remote.user_failure.store(false, Ordering::SeqCst);
    let mut config = fixture.config.clone();
    config.supabase.endpoints.user += "/missing";
    let unavailable = super::router(Some(config), fixture.database.clone());
    let response = unavailable
        .oneshot(
            Request::post("/v1/suggestions")
                .header("Content-Type", "application/json")
                .header("Authorization", format!("Bearer {}", token("allowed")))
                .body(Body::from("{}"))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
    assert!(fixture.remote.calls.lock().unwrap().is_empty());
    let charged: Option<i64> = sqlx::query_scalar("SELECT charged_micro_usd FROM ai_budget")
        .fetch_optional(&fixture.database)
        .await
        .unwrap();
    assert_eq!(charged, None);
    let recorded: i64 = sqlx::query_scalar(
        "SELECT (SELECT count(*) FROM ai_daily_usage) + (SELECT count(*) FROM ai_request_metrics)",
    )
    .fetch_one(&fixture.database)
    .await
    .unwrap();
    assert_eq!(recorded, 0);
    // Revocation status is checked again, so the same cached signing key cannot bypass re-enable.
    assert_eq!(
        result(fixture.request("allowed", "enabled").await).await["disposition"],
        "accepted"
    );
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; HTTP against real isolated PostgreSQL"]
async fn current_user_mismatch_and_session_lookup_failure_never_call_provider() {
    let fixture = Fixture::new().await;
    for mode in ["wrong_user", "permanent"] {
        *fixture.remote.user_mode.lock().unwrap() = mode.into();
        assert_eq!(
            fixture.request("allowed", mode).await.status(),
            StatusCode::UNAUTHORIZED
        );
    }
    fixture.remote.user_mode.lock().unwrap().clear();
    let mut payload = claims("allowed");
    payload["session_id"] = json!("44444444-4444-4444-8444-444444444444");
    let mut head = jsonwebtoken::Header::new(jsonwebtoken::Algorithm::RS256);
    head.kid = Some("test".into());
    let token = jsonwebtoken::encode(
        &head,
        &payload,
        &jsonwebtoken::EncodingKey::from_rsa_pem(super::test_key::PRIVATE.as_bytes()).unwrap(),
    )
    .unwrap();
    let response = fixture
        .app
        .clone()
        .oneshot(
            Request::post("/v1/suggestions")
                .header("Content-Type", "application/json")
                .header("Authorization", format!("Bearer {token}"))
                .body(Body::from("{}"))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
    sqlx::query("DROP FUNCTION smallnext_session_active(TEXT,TEXT)")
        .execute(&fixture.database)
        .await
        .unwrap();
    assert_eq!(
        fixture
            .request("allowed", "session-lookup-failed")
            .await
            .status(),
        StatusCode::SERVICE_UNAVAILABLE
    );
    assert!(fixture.remote.calls.lock().unwrap().is_empty());
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; HTTP against real isolated PostgreSQL"]
async fn es256_anonymous_user_passes_current_account_and_session_checks() {
    let fixture = Fixture::new().await;
    let mut head = jsonwebtoken::Header::new(jsonwebtoken::Algorithm::ES256);
    head.kid = Some("test-ec".into());
    let token = jsonwebtoken::encode(
        &head,
        &claims("allowed"),
        &jsonwebtoken::EncodingKey::from_ec_pem(super::test_key::EC_PRIVATE.as_bytes()).unwrap(),
    )
    .unwrap();
    let input: serde_json::Value =
        serde_json::from_str(include_str!("../../examples/development-ai-input.json")).unwrap();
    let response = fixture
        .app
        .clone()
        .oneshot(
            Request::post("/v1/suggestions")
                .header("Content-Type", "application/json")
                .header("Authorization", format!("Bearer {token}"))
                .body(Body::from(
                    json!({"state_key":"ec-session", "input":input}).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(result(response).await["disposition"], "accepted");
    assert_eq!(fixture.remote.calls.lock().unwrap().len(), 2);
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; runtime role against real isolated PostgreSQL"]
async fn runtime_role_reserves_settles_and_blocks_budget_through_http() {
    let mut fixture = Fixture::new().await;
    // Only this synthetic session fixture needs a grant; managed Auth stays inaccessible.
    sqlx::query("GRANT SELECT ON fixture_sessions TO smallnext_api")
        .execute(&fixture.database)
        .await
        .unwrap();
    let url = std::env::var("TEST_DATABASE_URL").unwrap();
    let options: sqlx::postgres::PgConnectOptions = url.parse().unwrap();
    let runtime = PgPoolOptions::new()
        .max_connections(5)
        .connect_with(options.options([
            ("search_path", fixture.schema.as_str()),
            ("role", "smallnext_api"),
        ]))
        .await
        .unwrap();
    fixture.app = super::router(Some(fixture.config.clone()), runtime.clone());
    assert_eq!(
        result(fixture.request("allowed", "runtime-accepted").await).await["disposition"],
        "accepted"
    );
    let charged: i64 = sqlx::query_scalar("SELECT charged_micro_usd FROM ai_budget")
        .fetch_one(&runtime)
        .await
        .unwrap();
    assert!(charged > 0 && charged < fixture.config.budget_limit);
    *fixture.remote.mode.lock().unwrap() = "overrun".into();
    assert_eq!(
        result(fixture.request("allowed", "runtime-overrun").await).await["disposition"],
        "failed"
    );
    assert_eq!(
        fixture.request("allowed", "runtime-blocked").await.status(),
        StatusCode::TOO_MANY_REQUESTS
    );
    assert_eq!(fixture.remote.calls.lock().unwrap().len(), 3);
    assert!(
        sqlx::query("SELECT * FROM app_metadata")
            .fetch_all(&runtime)
            .await
            .is_err()
    );
    assert!(
        sqlx::query("SELECT * FROM _sqlx_migrations")
            .fetch_all(&runtime)
            .await
            .is_err()
    );
    runtime.close().await;
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; HTTP against real isolated PostgreSQL"]
async fn missing_usage_stays_charged_after_restart_and_budget_rejection_never_calls_provider() {
    let mut fixture = Fixture::new().await;
    *fixture.remote.mode.lock().unwrap() = "missing_usage".into();
    for key in ["one", "two"] {
        assert_eq!(
            result(fixture.request("allowed", key).await).await["disposition"],
            "accepted"
        );
    }
    fixture.app = super::router(Some(fixture.config.clone()), fixture.database.clone());
    assert_eq!(
        fixture.request("allowed", "three").await.status(),
        StatusCode::TOO_MANY_REQUESTS
    );
    assert_eq!(fixture.remote.calls.lock().unwrap().len(), 4);
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; HTTP against real isolated PostgreSQL"]
async fn unconfirmed_model_with_usage_blocks_budget_after_restart() {
    for (mode, calls) in [("wrong_generate_model", 1), ("wrong_check_model", 2)] {
        let mut fixture = Fixture::new().await;
        *fixture.remote.mode.lock().unwrap() = mode.into();
        assert_eq!(
            result(fixture.request("allowed", "wrong-model").await).await["disposition"],
            "failed"
        );
        assert_eq!(fixture.remote.calls.lock().unwrap().len(), calls);
        *fixture.remote.mode.lock().unwrap() = String::new();
        fixture.app = super::router(Some(fixture.config.clone()), fixture.database.clone());
        assert_eq!(
            fixture.request("allowed", "after-restart").await.status(),
            StatusCode::TOO_MANY_REQUESTS
        );
        assert_eq!(fixture.remote.calls.lock().unwrap().len(), calls);
        fixture.close().await;
    }
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; HTTP against real isolated PostgreSQL"]
async fn active_identity_is_user_scoped_and_disconnect_stops_checker_without_refunding_unknown_cost()
 {
    use http_body_util::BodyExt;
    let mut fixture = Fixture::new().await;
    fixture.config.budget_limit = 42_000;
    fixture.app = super::router(Some(fixture.config.clone()), fixture.database.clone());
    fixture.remote.delay_ms.store(5_000, Ordering::SeqCst);
    let response = fixture.request("allowed", "same-state").await;
    // Another instance has its own admission, so only the PostgreSQL lock can refuse this one.
    let replica = super::router(Some(fixture.config.clone()), fixture.database.clone());
    let own = std::mem::replace(&mut fixture.app, replica);
    let duplicate = fixture.request("allowed", "same-state").await;
    assert_eq!(duplicate.status(), StatusCode::CONFLICT);
    fixture.app = own;
    // Another goal of the same user cannot occupy the second shared slot.
    assert_eq!(
        fixture.request("allowed", "other-state").await.status(),
        StatusCode::CONFLICT
    );
    assert_eq!(
        fixture.request("other", "same-state").await.status(),
        StatusCode::TOO_MANY_REQUESTS
    );
    let pending = tokio::spawn(async move { response.into_body().collect().await });
    for _ in 0..200 {
        if !fixture.remote.calls.lock().unwrap().is_empty() {
            break;
        }
        tokio::time::sleep(std::time::Duration::from_millis(5)).await;
    }
    assert_eq!(fixture.remote.calls.lock().unwrap().len(), 1);
    pending.abort();
    let _ = pending.await;
    fixture.app = super::router(Some(fixture.config.clone()), fixture.database.clone());
    // Cancellation retains the committed two-call reservation.
    assert_eq!(
        fixture.request("allowed", "new-state").await.status(),
        StatusCode::TOO_MANY_REQUESTS
    );
    assert_eq!(fixture.remote.calls.lock().unwrap().len(), 1);
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; HTTP against real isolated PostgreSQL"]
async fn allowed_user_receives_only_independently_checked_proposal_and_usage() {
    use http_body_util::BodyExt;
    let fixture = Fixture::new().await;
    let response = fixture.request("allowed", "1:0").await;
    assert_eq!(response.status(), StatusCode::OK);
    let bytes = response.into_body().collect().await.unwrap().to_bytes();
    let body: serde_json::Value = serde_json::from_slice(&bytes).unwrap();
    assert_eq!(body["disposition"], "accepted");
    assert_eq!(body["proposal"]["action"], "펜 하나 옮기기");
    assert_eq!(body["usage"][0]["input_tokens"], 11);
    assert!(body["elapsed_ms"].as_u64().is_some());
    assert!(body.get("_timing").is_none());
    let calls = fixture.remote.calls.lock().unwrap().clone();
    assert_eq!(calls.len(), 2);
    for (index, request) in calls.into_iter().enumerate() {
        assert_eq!(request["model"], "claude-haiku-5-5");
        assert_eq!(request["tools"], json!([]));
        assert_eq!(request["output_config"]["effort"], "xhigh");
        assert_eq!(request["thinking"]["type"], "adaptive");
        assert_eq!(request["service_tier"], "standard_only");
        assert_eq!(request["messages"].as_array().unwrap().len(), 1);
        assert_eq!(request["messages"][0]["role"], "user");
        assert_eq!(request["max_tokens"], 1000);
        assert_eq!(request["stream"], false);
        assert!(request.get("store").is_none());
        assert!(request.get("cache_control").is_none());
        let schema = &request["output_config"]["format"]["schema"];
        assert_eq!(
            schema["properties"].as_object().unwrap().len(),
            if index == 0 { 7 } else { 3 }
        );
        assert_eq!(schema["additionalProperties"], false);
        assert!(
            request["system"]
                .as_str()
                .unwrap()
                .contains("Five mandatory criteria,")
        );
        assert!(
            request["system"]
                .as_str()
                .unwrap()
                .contains("Eligibility before selection:")
        );
        if index == 0 {
            assert_eq!(
                request["output_config"]["format"]["schema"],
                crate::suggestion::compact::request(crate::suggestion::Role::Generate, &json!({}))
                    .1
            );
        }
        if index == 1 {
            assert_eq!(
                request["output_config"]["format"]["schema"]["properties"]["criteria"]["items"],
                json!({"type":"integer","enum":[1,2,3,4,5]})
            );
        }
    }
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; HTTP against real isolated PostgreSQL"]
async fn request_status_contract_and_schema_match_through_real_database_and_http() {
    let fixture = Fixture::new().await;
    for (index, (kind, mode, expected, calls)) in [
        ("goal_preparation", "", "invalid_proposal", 1),
        ("goal_preparation", "minimum", "invalid_proposal", 1),
        ("goal_preparation", "goal_summary", "accepted", 2),
        ("goal_preparation", "need_info", "accepted", 2),
        ("smaller", "no_action", "invalid_proposal", 1),
        ("smaller", "minimum", "accepted", 2),
        ("replacement", "no_action", "accepted", 2),
        ("next_action", "goal_summary", "invalid_proposal", 1),
    ]
    .into_iter()
    .enumerate()
    {
        *fixture.remote.mode.lock().unwrap() = mode.into();
        fixture.remote.calls.lock().unwrap().clear();
        let body = result(
            fixture
                .request_kind("allowed", &format!("status-{index}"), Some(kind))
                .await,
        )
        .await;
        assert_eq!(body["disposition"], expected, "{kind}/{mode}");
        assert_eq!(body["proposal"].is_null(), expected != "accepted");
        let sent = fixture.remote.calls.lock().unwrap().clone();
        assert_eq!(sent.len(), calls);
        assert_eq!(
            sent[0]["output_config"]["format"]["schema"],
            crate::suggestion::compact::request(
                crate::suggestion::Role::Generate,
                &json!({"request_kind": kind})
            )
            .1
        );
        if calls == 2 {
            let checked: serde_json::Value =
                serde_json::from_str(sent[1]["messages"][0]["content"].as_str().unwrap()).unwrap();
            let original: serde_json::Value =
                serde_json::from_str(sent[0]["messages"][0]["content"].as_str().unwrap()).unwrap();
            assert_eq!(checked["original_request"], original);
            assert_eq!(checked["candidate"], grounded(&body["proposal"]));
        }
    }
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; HTTP against real isolated PostgreSQL"]
async fn cache_tokens_beyond_the_reservation_block_budget_after_restart() {
    for mode in ["cache_overrun", "cache_write_cost"] {
        let mut fixture = Fixture::new().await;
        *fixture.remote.mode.lock().unwrap() = mode.into();
        assert_eq!(
            result(fixture.request("allowed", mode).await).await["disposition"],
            "failed"
        );
        assert_eq!(fixture.remote.calls.lock().unwrap().len(), 1);
        fixture.app = super::router(Some(fixture.config.clone()), fixture.database.clone());
        assert_eq!(
            fixture.request("allowed", "after-restart").await.status(),
            StatusCode::TOO_MANY_REQUESTS
        );
        assert_eq!(fixture.remote.calls.lock().unwrap().len(), 1);
        fixture.close().await;
    }
}

const SESSION: &str = "33333333-3333-4333-8333-333333333333";
pub(super) fn identity(uid: &str) -> String {
    match uid {
        "allowed" => "11111111-1111-4111-8111-111111111111".into(),
        "other" => "22222222-2222-4222-8222-222222222222".into(),
        _ => match uid.strip_prefix("user-") {
            Some(number) => format!("55555555-5555-4555-8555-{number:0>12}"),
            None => "99999999-9999-4999-8999-999999999999".into(),
        },
    }
}
fn jwks() -> serde_json::Value {
    let key = jsonwebtoken::EncodingKey::from_rsa_pem(super::test_key::PRIVATE.as_bytes()).unwrap();
    let mut jwk =
        jsonwebtoken::jwk::Jwk::from_encoding_key(&key, jsonwebtoken::Algorithm::RS256).unwrap();
    jwk.common.key_id = Some("test".into());
    let signing =
        jsonwebtoken::EncodingKey::from_ec_pem(super::test_key::EC_PRIVATE.as_bytes()).unwrap();
    let mut ec =
        jsonwebtoken::jwk::Jwk::from_encoding_key(&signing, jsonwebtoken::Algorithm::ES256)
            .unwrap();
    ec.common.key_id = Some("test-ec".into());
    json!({"keys":[jwk, ec]})
}
fn claims(uid: &str) -> serde_json::Value {
    let now = jsonwebtoken::get_current_timestamp();
    json!({"sub":identity(uid),"aud":"authenticated", "iss":"https://test-project.supabase.co/auth/v1",
        "iat":now,"exp":now+3600,"role":"authenticated","is_anonymous":true,"session_id":SESSION})
}
fn token(uid: &str) -> String {
    let mut header = jsonwebtoken::Header::new(jsonwebtoken::Algorithm::RS256);
    header.kid = Some("test".into());
    jsonwebtoken::encode(
        &header,
        &claims(uid),
        &jsonwebtoken::EncodingKey::from_rsa_pem(super::test_key::PRIVATE.as_bytes()).unwrap(),
    )
    .unwrap()
}

#[tokio::test]
async fn wrong_project_signature_algorithm_expiry_and_subject_never_authorize() {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}", listener.local_addr().unwrap());
    let server = tokio::spawn(async move {
        axum::serve(
            listener,
            Router::new().route(
                "/keys",
                get(|| async { ([("Cache-Control", "max-age=300")], Json(jwks())) }),
            ),
        )
        .await
        .unwrap();
    });
    let database = PgPoolOptions::new()
        .connect_lazy("postgres://unused:unused@127.0.0.1:1/unused")
        .unwrap();
    let app = super::router(
        Some(super::Config::test_config().with_test_server(url)),
        database,
    );
    let now = jsonwebtoken::get_current_timestamp();
    let baseline = claims("allowed");
    for (field, value) in [
        ("aud", json!("wrong-project")),
        ("aud", json!(["authenticated"])),
        ("iss", json!("https://securetoken.google.com/wrong")),
        ("exp", json!(now - 1)),
        ("iat", json!(now + 3600)),
        ("nbf", json!(now + 3600)),
        ("is_anonymous", json!(false)),
        ("role", json!("anon")),
        ("session_id", json!("bad-session")),
        ("sub", json!("")),
        ("sub", json!("not-a-uuid")),
    ] {
        let mut claims = baseline.clone();
        claims[field] = value;
        let mut head = jsonwebtoken::Header::new(jsonwebtoken::Algorithm::RS256);
        head.kid = Some("test".into());
        let jwt = jsonwebtoken::encode(
            &head,
            &claims,
            &jsonwebtoken::EncodingKey::from_rsa_pem(super::test_key::PRIVATE.as_bytes()).unwrap(),
        )
        .unwrap();
        let response = app
            .clone()
            .oneshot(
                Request::post("/v1/suggestions")
                    .header("Content-Type", "application/json")
                    .header("Authorization", format!("Bearer {jwt}"))
                    .body(Body::from("{}"))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::UNAUTHORIZED, "{field}");
    }
    let mut head = jsonwebtoken::Header::new(jsonwebtoken::Algorithm::HS256);
    head.kid = Some("test".into());
    let jwt = jsonwebtoken::encode(
        &head,
        &baseline,
        &jsonwebtoken::EncodingKey::from_secret(b"not-an-RSA-key").unwrap(),
    )
    .unwrap();
    let response = app
        .oneshot(
            Request::post("/v1/suggestions")
                .header("Content-Type", "application/json")
                .header("Authorization", format!("Bearer {jwt}"))
                .body(Body::from("{}"))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
    server.abort();
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; HTTP against real isolated PostgreSQL"]
async fn concurrent_last_balance_is_reserved_once_and_usage_ceiling_overrun_exhausts_budget() {
    let mut fixture = Fixture::new().await;
    fixture.config.budget_limit = 42_000;
    fixture.app = super::router(Some(fixture.config.clone()), fixture.database.clone());
    let (a, b) = tokio::join!(
        fixture.request("allowed", "one"),
        fixture.request("other", "two")
    );
    let response = if a.status() == StatusCode::OK {
        assert_eq!(b.status(), StatusCode::TOO_MANY_REQUESTS);
        a
    } else {
        assert_eq!(a.status(), StatusCode::TOO_MANY_REQUESTS);
        assert_eq!(b.status(), StatusCode::OK);
        b
    };
    assert_eq!(result(response).await["disposition"], "accepted");
    fixture.config.budget_limit = 84_000;
    fixture.app = super::router(Some(fixture.config.clone()), fixture.database.clone());
    *fixture.remote.mode.lock().unwrap() = "overrun".into();
    assert_eq!(
        result(fixture.request("allowed", "overrun").await).await["disposition"],
        "failed"
    );
    assert_eq!(
        fixture.request("allowed", "blocked").await.status(),
        StatusCode::TOO_MANY_REQUESTS
    );
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; HTTP against real isolated PostgreSQL"]
async fn overrun_remains_blocked_after_other_instances_refund_and_restart() {
    let mut fixture = Fixture::new().await;
    fixture.config.budget_limit = 128_000;
    fixture.app = super::router(Some(fixture.config.clone()), fixture.database.clone());
    // Each user has one active request, so the replica's request needs a third session.
    sqlx::query("INSERT INTO fixture_sessions VALUES ($1, TRUE)")
        .bind(identity("stranger"))
        .execute(&fixture.database)
        .await
        .unwrap();
    let overrun = fixture.request("allowed", "overrun").await;
    let normal = fixture.request("other", "normal").await;
    // A second API instance has its own capacity, but shares the durable monthly budget.
    let mut public = fixture.config.clone();
    public.supabase.allowed = None;
    let mut replica = super::router(Some(public), fixture.database.clone());
    std::mem::swap(&mut replica, &mut fixture.app);
    let other_normal = fixture.request("stranger", "other-normal").await;
    std::mem::swap(&mut replica, &mut fixture.app);
    assert_eq!(overrun.status(), StatusCode::OK);
    assert_eq!(normal.status(), StatusCode::OK);
    assert_eq!(other_normal.status(), StatusCode::OK);
    *fixture.remote.mode.lock().unwrap() = "overrun".into();
    assert_eq!(result(overrun).await["disposition"], "failed");
    *fixture.remote.mode.lock().unwrap() = String::new();
    assert_eq!(result(normal).await["disposition"], "accepted");
    assert_eq!(result(other_normal).await["disposition"], "accepted");
    drop(replica);
    fixture.app = super::router(Some(fixture.config.clone()), fixture.database.clone());
    assert_eq!(
        fixture.request("allowed", "after-refund").await.status(),
        StatusCode::TOO_MANY_REQUESTS
    );
    // A later configuration increase cannot silently clear an overrun either.
    fixture.config.budget_limit = 256_000;
    fixture.app = super::router(Some(fixture.config.clone()), fixture.database.clone());
    assert_eq!(
        fixture.request("allowed", "after-increase").await.status(),
        StatusCode::TOO_MANY_REQUESTS
    );
    assert_eq!(fixture.remote.calls.lock().unwrap().len(), 5);
    fixture.close().await;
}

#[tokio::test]
async fn signed_user_without_permission_cannot_reach_database_or_ai() {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let address = listener.local_addr().unwrap();
    let upstream = tokio::spawn(async move {
        axum::serve(
            listener,
            axum::Router::new().route(
                "/keys",
                axum::routing::get(|| async {
                    ([("Cache-Control", "max-age=300")], axum::Json(jwks()))
                }),
            ),
        )
        .await
        .unwrap();
    });
    let database = PgPoolOptions::new()
        .connect_lazy("postgres://unused:unused@127.0.0.1:1/unused")
        .unwrap();
    let app = super::router(
        Some(super::Config::test_config().with_test_server(format!("http://{address}"))),
        database,
    );
    let response = app
        .oneshot(
            Request::post("/v1/suggestions")
                .header("Content-Type", "application/json")
                .header("Authorization", format!("Bearer {}", token("not-allowed")))
                .body(Body::from("{}"))
                .unwrap(),
        )
        .await
        .unwrap();
    upstream.abort();
    assert_eq!(response.status(), StatusCode::FORBIDDEN);
}

#[tokio::test]
async fn off_user_ai_route_cannot_start_authentication_or_provider() {
    let database = PgPoolOptions::new()
        .connect_lazy("postgres://unused:unused@127.0.0.1:1/unused")
        .unwrap();
    let response = super::router(None, database)
        .oneshot(
            Request::post("/v1/suggestions")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn enabled_route_rejects_missing_or_malformed_bearer_before_database() {
    let database = PgPoolOptions::new()
        .connect_lazy("postgres://unused:unused@127.0.0.1:1/unused")
        .unwrap();
    for authorization in [None, Some("Bearer invalid"), Some("Basic invalid")] {
        let app = super::router(Some(super::Config::test_config()), database.clone());
        let mut request =
            Request::post("/v1/suggestions").header("Content-Type", "application/json");
        if let Some(value) = authorization {
            request = request.header("Authorization", value);
        }
        let response = app
            .oneshot(request.body(Body::from("{}")).unwrap())
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
    }
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; mock auth/provider against isolated PostgreSQL"]
async fn public_mode_limits_each_user_per_day_and_keeps_only_anonymous_metrics() {
    let mut fixture = Fixture::new().await;
    sqlx::query("INSERT INTO fixture_sessions VALUES ($1, TRUE)")
        .bind(identity("stranger"))
        .execute(&fixture.database)
        .await
        .unwrap();
    fixture.config.supabase.allowed = None;
    fixture.config.user_daily_requests = 2;
    fixture.app = super::router(Some(fixture.config.clone()), fixture.database.clone());
    for key in ["public-1", "public-2"] {
        assert_eq!(
            result(fixture.request("stranger", key).await).await["disposition"],
            "accepted"
        );
    }
    assert_eq!(
        fixture.request("stranger", "public-3").await.status(),
        StatusCode::TOO_MANY_REQUESTS
    );
    assert_eq!(
        result(fixture.request("other", "public-4").await).await["disposition"],
        "accepted"
    );
    assert_eq!(fixture.remote.calls.lock().unwrap().len(), 6);
    let (requests, limited): (i32, i32) =
        sqlx::query_as("SELECT requests, limited FROM ai_daily_usage WHERE user_hash=$1")
            .bind(
                super::metrics::user_hash(&fixture.config.usage_key, &identity("stranger"))
                    .as_slice(),
            )
            .fetch_one(&fixture.database)
            .await
            .unwrap();
    assert_eq!((requests, limited), (2, 1));
    let raw: i64 = sqlx::query_scalar(
        "SELECT count(*) FROM ai_daily_usage WHERE position(convert_to($1, 'UTF8') IN user_hash) > 0",
    )
    .bind(identity("stranger"))
    .fetch_one(&fixture.database)
    .await
    .unwrap();
    assert_eq!(raw, 0);
    let rows: Vec<(String, String, Option<i64>, Option<i64>)> = sqlx::query_as(
        "SELECT kind, outcome, elapsed_ms, cost_micro_usd FROM ai_request_metrics ORDER BY id",
    )
    .fetch_all(&fixture.database)
    .await
    .unwrap();
    assert_eq!(rows.len(), 3);
    assert!(
        rows.iter()
            .all(|(kind, outcome, elapsed, cost)| kind == "first_action"
                && outcome == "accepted"
                && elapsed.is_some()
                && cost.is_some_and(|c| c > 0))
    );
    let (charged, day_charged): (i64, i64) =
        sqlx::query_as("SELECT charged_micro_usd, day_charged_micro_usd FROM ai_budget")
            .fetch_one(&fixture.database)
            .await
            .unwrap();
    assert_eq!(charged, day_charged);
    let (from, to): (String, String) = sqlx::query_as(
        "SELECT to_char(d, 'YYYY-MM-DD'), to_char(d + 1, 'YYYY-MM-DD') FROM (SELECT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date AS d) t",
    )
    .fetch_one(&fixture.database)
    .await
    .unwrap();
    let window = super::report::Window::Days {
        from: from.clone(),
        to,
    };
    let report = super::report::report(&fixture.database, &window, Default::default())
        .await
        .unwrap();
    assert_eq!(report["requests"], 3);
    assert_eq!(report["outcomes"]["accepted"], 3);
    assert_eq!(report["latency_ms"]["samples"], 3);
    assert!(report["latency_ms"]["p99"].as_u64().is_some());
    assert_eq!(report["cost_micro_usd"]["settled_requests"], 3);
    assert_eq!(
        report["users"],
        json!({"distinct": 2, "limited_requests": 1})
    );
    assert_eq!(report["daily_users"][&from], 2);
    fixture.close().await;
}

/// The checker sees the app proposal plus the mock's grounding; the app never does.
fn grounded(proposal: &serde_json::Value) -> serde_json::Value {
    let mut candidate = proposal.clone();
    candidate["facts"] = json!([]);
    candidate["reduction"] = json!("해당 없음");
    candidate
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; HTTP against real isolated PostgreSQL"]
async fn insufficient_info_crosses_http_with_independent_checks_and_no_failure_conversion() {
    let fixture = Fixture::new().await;
    let shared: serde_json::Value = serde_json::from_str(include_str!(
        "../../../../contracts/fixtures/insufficient-info.json"
    ))
    .unwrap();
    for kind in ["first_action", "next_action", "smaller", "replacement"] {
        *fixture.remote.mode.lock().unwrap() = "notice".into();
        fixture.remote.calls.lock().unwrap().clear();
        let mut input = shared["input"].clone();
        input["request_kind"] = json!(kind);
        let response = result(fixture.request_input("allowed", kind, input.clone()).await).await;
        assert_eq!(response["disposition"], "accepted");
        let proposal: crate::suggestion::Proposal =
            serde_json::from_value(response["proposal"].clone()).unwrap();
        assert_eq!(
            proposal,
            serde_json::from_value(shared["response"]["proposal"].clone()).unwrap()
        );
        assert!(
            response["proposal"].get("facts").is_none()
                && response["proposal"].get("reduction").is_none()
        );
        let calls = fixture.remote.calls.lock().unwrap();
        assert_eq!(calls.len(), 2);
        let checked: serde_json::Value =
            serde_json::from_str(calls[1]["messages"][0]["content"].as_str().unwrap()).unwrap();
        assert_eq!(checked["original_request"], input);
        assert_eq!(checked["candidate"]["reduction"], "");
    }
    for kind in ["first_action", "next_action", "smaller", "replacement"] {
        for (mode, expected, calls) in [
            ("need_info", "accepted", 2),
            (
                "no_action",
                if kind == "replacement" {
                    "accepted"
                } else {
                    "invalid_proposal"
                },
                if kind == "replacement" { 2 } else { 1 },
            ),
            ("reject", "rejected", 2),
            ("uncertain", "uncertain", 2),
            ("generate_type", "invalid_proposal", 1),
        ] {
            *fixture.remote.mode.lock().unwrap() = mode.into();
            fixture.remote.calls.lock().unwrap().clear();
            let mut input = shared["input"].clone();
            input["request_kind"] = json!(kind);
            input["current_blocker"] = json!("");
            input["available"] = json!(["기록의 유무는 아직 확인하지 않았어요."]);
            let response = result(
                fixture
                    .request_input("allowed", &format!("{kind}-{mode}"), input)
                    .await,
            )
            .await;
            assert_eq!(response["disposition"], expected, "{kind}/{mode}");
            assert_eq!(
                fixture.remote.calls.lock().unwrap().len(),
                calls,
                "{kind}/{mode}"
            );
            if mode == "need_info" {
                assert_eq!(response["proposal"]["action"], shared["question"]);
            }
        }
        *fixture.remote.mode.lock().unwrap() = "notice".into();
        fixture.remote.calls.lock().unwrap().clear();
        let mut input = shared["input"].clone();
        input["request_kind"] = json!(kind);
        input["available"] = json!([format!(
            "행동 요청에서 이미 답한 질문: {} / 답: {}",
            shared["question"].as_str().unwrap(),
            shared["answer"].as_str().unwrap()
        )]);
        let response = result(
            fixture
                .request_input("allowed", &format!("{kind}-answered"), input.clone())
                .await,
        )
        .await;
        assert_eq!(response["proposal"]["status"], "insufficient_info");
        assert_eq!(response["proposal"]["action"], "");
        let calls = fixture.remote.calls.lock().unwrap();
        assert_eq!(calls.len(), 2);
        let checked: serde_json::Value =
            serde_json::from_str(calls[1]["messages"][0]["content"].as_str().unwrap()).unwrap();
        assert_eq!(checked["original_request"], input);
    }
    for case in shared["checker_cases"].as_array().unwrap() {
        *fixture.remote.mode.lock().unwrap() =
            format!("notice-case-{}", case["id"].as_str().unwrap());
        fixture.remote.calls.lock().unwrap().clear();
        let response = result(
            fixture
                .request_input(
                    "allowed",
                    case["id"].as_str().unwrap(),
                    case["input"].clone(),
                )
                .await,
        )
        .await;
        assert_eq!(response["disposition"], case["expected"], "{}", case["id"]);
        assert_eq!(
            response["proposal"].is_null(),
            case["expected"] != "accepted"
        );
        let calls = fixture.remote.calls.lock().unwrap();
        assert_eq!(calls.len(), 2);
        let checked: serde_json::Value =
            serde_json::from_str(calls[1]["messages"][0]["content"].as_str().unwrap()).unwrap();
        let expected = case.get("generated").unwrap_or(&shared["generated"]);
        assert_eq!(checked["original_request"], case["input"]);
        for field in [
            "status",
            "action",
            "completion_condition",
            "facts",
            "reduction",
        ] {
            assert_eq!(
                checked["candidate"][field], expected[field],
                "{}: {field}",
                case["id"]
            );
        }
    }
    for (mode, expected, calls) in [
        ("notice_action", "invalid_proposal", 1),
        ("notice_minutes", "invalid_proposal", 1),
        ("notice_reduction", "invalid_proposal", 1),
        ("notice_check_type", "failed", 2),
    ] {
        *fixture.remote.mode.lock().unwrap() = mode.into();
        fixture.remote.calls.lock().unwrap().clear();
        let response = result(
            fixture
                .request_input("allowed", mode, shared["input"].clone())
                .await,
        )
        .await;
        assert_eq!(response["disposition"], expected);
        assert!(response["proposal"].is_null());
        assert_eq!(fixture.remote.calls.lock().unwrap().len(), calls);
    }
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; mock auth/provider against isolated PostgreSQL"]
async fn daily_budget_stops_new_requests_before_provider_and_purge_expires_usage() {
    let fixture = Fixture::new().await;
    sqlx::query("INSERT INTO ai_budget(singleton, month, charged_micro_usd, day, day_charged_micro_usd) SELECT TRUE, to_char(t, 'YYYY-MM'), 0, to_char(t, 'YYYY-MM-DD'), $1 FROM (SELECT CURRENT_TIMESTAMP AT TIME ZONE 'UTC' AS t) now")
        .bind(fixture.config.daily_limit)
        .execute(&fixture.database)
        .await
        .unwrap();
    assert_eq!(
        fixture.request("allowed", "daily-cap").await.status(),
        StatusCode::TOO_MANY_REQUESTS
    );
    assert!(fixture.remote.calls.lock().unwrap().is_empty());
    let metrics: i64 = sqlx::query_scalar("SELECT count(*) FROM ai_request_metrics")
        .fetch_one(&fixture.database)
        .await
        .unwrap();
    assert_eq!(metrics, 0);
    sqlx::raw_sql(
        "INSERT INTO ai_daily_usage(day, user_hash, requests) VALUES
            ((CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date - 31, decode(repeat('01', 32), 'hex'), 1),
            ((CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date - 30, decode(repeat('02', 32), 'hex'), 1);
         INSERT INTO ai_request_metrics(started_at, kind) VALUES
            (CURRENT_TIMESTAMP - INTERVAL '91 days', 'first_action'),
            (CURRENT_TIMESTAMP - INTERVAL '89 days', 'first_action');
         INSERT INTO ai_rejections(bucket_start, reason, count) VALUES
            (CURRENT_TIMESTAMP - INTERVAL '91 days', 'capacity', 1),
            (CURRENT_TIMESTAMP - INTERVAL '89 days', 'capacity', 1);",
    )
    .execute(&fixture.database)
    .await
    .unwrap();
    super::budget::purge_expired(&fixture.database)
        .await
        .unwrap();
    let kept: (i64, i64, i64) = sqlx::query_as(
        "SELECT (SELECT count(*) FROM ai_daily_usage), (SELECT count(*) FROM ai_request_metrics), (SELECT count(*) FROM ai_rejections)",
    )
    .fetch_one(&fixture.database)
    .await
    .unwrap();
    assert_eq!(kept, (1, 1, 1));
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; supplemental input through real HTTP and independent fake roles"]
async fn confirmed_supplemental_actions_preserve_input_and_independent_decisions() {
    let fixture = Fixture::new().await;
    let shared: serde_json::Value = serde_json::from_str(include_str!(
        "../../../../contracts/fixtures/insufficient-info.json"
    ))
    .unwrap();
    let mut input = shared["input"].clone();
    input["available"]
        .as_array_mut()
        .unwrap()
        .push(shared["supplemental_first_action"]["available_fact"].clone());
    for kind in ["first_action", "smaller", "next_action", "replacement"] {
        let mut input = input.clone();
        input["request_kind"] = json!(kind);
        input["completed_ids"] = if kind == "next_action" {
            json!(["completed-1"])
        } else {
            json!([])
        };
        input["remaining_work"] = json!(["과거 경력 사실 정리", "아직 남은 범위"]);
        input["available"]
            .as_array_mut()
            .unwrap()
            .push(json!(format!(
                "행동 요청에서 이미 답한 질문: {} / 답: {}",
                shared["question"].as_str().unwrap(),
                shared["answer"].as_str().unwrap()
            )));
        for (mode, expected, count) in [
            ("confirmed-first", "accepted", 2),
            ("notice", "accepted", 2),
            ("reject", "rejected", 2),
            ("uncertain", "uncertain", 2),
            ("generate_type", "invalid_proposal", 1),
            ("check_type", "failed", 2),
            ("supplemental_question", "accepted", 2),
            (
                "no_action",
                if kind == "replacement" {
                    "accepted"
                } else {
                    "invalid_proposal"
                },
                if kind == "replacement" { 2 } else { 1 },
            ),
        ] {
            *fixture.remote.mode.lock().unwrap() = mode.into();
            fixture.remote.calls.lock().unwrap().clear();
            let response =
                result(fixture.request_input("allowed", mode, input.clone()).await).await;
            assert_eq!(response["disposition"], expected, "{mode}");
            if mode == "confirmed-first" {
                let mut expected =
                    shared["supplemental_first_action"]["response"]["proposal"].clone();
                expected["remaining_work"] = input["remaining_work"].clone();
                expected["preserved_completed_ids"] = input["completed_ids"].clone();
                assert_eq!(response["proposal"], expected);
            }
            if mode == "supplemental_question" {
                assert_eq!(response["proposal"]["status"], "need_info");
                assert_eq!(
                    response["proposal"]["action"],
                    shared["supplemental_question"]
                );
            }
            if mode == "notice" {
                let mut expected = shared["response"]["proposal"].clone();
                expected["remaining_work"] = input["remaining_work"].clone();
                expected["preserved_completed_ids"] = input["completed_ids"].clone();
                assert_eq!(response["proposal"], expected);
            }
            let calls = fixture.remote.calls.lock().unwrap();
            assert_eq!(calls.len(), count, "{mode}");
            let generated: serde_json::Value =
                serde_json::from_str(calls[0]["messages"][0]["content"].as_str().unwrap()).unwrap();
            assert_eq!(generated, input);
            if count == 2 {
                let checked: serde_json::Value =
                    serde_json::from_str(calls[1]["messages"][0]["content"].as_str().unwrap())
                        .unwrap();
                assert_eq!(checked["original_request"], input);
            }
        }
    }
    fixture.remote.calls.lock().unwrap().clear();
    let mut oversized = input.clone();
    oversized["current_blocker"] = json!("가".repeat(683));
    assert_eq!(
        fixture
            .request_input("allowed", "blocker-limit", oversized)
            .await
            .status(),
        StatusCode::BAD_REQUEST
    );
    let mut oversized = input;
    oversized["available"]
        .as_array_mut()
        .unwrap()
        .push(json!("가".repeat(10_923)));
    assert_eq!(
        fixture
            .request_input("allowed", "body-limit", oversized)
            .await
            .status(),
        StatusCode::PAYLOAD_TOO_LARGE
    );
    assert!(fixture.remote.calls.lock().unwrap().is_empty());
    fixture.close().await;
}

#[test]
fn user_hash_matches_rfc_4231_so_stored_daily_counts_survive_crate_upgrades() {
    let hash = super::metrics::user_hash(b"Jefe", "what do ya want for nothing?");
    let hex: String = hash.iter().map(|byte| format!("{byte:02x}")).collect();
    assert_eq!(
        hex,
        "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843"
    );
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; HTTP against real isolated PostgreSQL"]
async fn account_deletion_removes_only_that_users_account_and_usage() {
    let fixture = Fixture::new().await;
    // Outside the allowlist a user can still delete its own account.
    sqlx::query("INSERT INTO fixture_sessions VALUES ($1, TRUE)")
        .bind(identity("stranger"))
        .execute(&fixture.database)
        .await
        .unwrap();
    for uid in ["allowed", "other"] {
        assert_eq!(
            result(fixture.request(uid, uid).await).await["disposition"],
            "accepted"
        );
    }
    assert_eq!(
        fixture.delete_account("allowed", true).await,
        StatusCode::FORBIDDEN
    );
    assert_eq!(fixture.usage_rows("allowed").await, 1);
    assert_eq!(
        fixture
            .app
            .clone()
            .oneshot(Request::delete("/v1/account").body(Body::empty()).unwrap())
            .await
            .unwrap()
            .status(),
        StatusCode::UNAUTHORIZED
    );
    assert_eq!(
        fixture.delete_account("allowed", false).await,
        StatusCode::NO_CONTENT
    );
    assert_eq!(fixture.usage_rows("allowed").await, 0);
    assert_eq!(fixture.usage_rows("other").await, 1);
    assert_eq!(
        fixture.request("allowed", "after-deletion").await.status(),
        StatusCode::UNAUTHORIZED
    );
    assert_eq!(
        fixture.delete_account("allowed", false).await,
        StatusCode::UNAUTHORIZED
    );
    assert_eq!(
        fixture.request("stranger", "outside").await.status(),
        StatusCode::FORBIDDEN
    );
    assert_eq!(
        fixture.delete_account("stranger", false).await,
        StatusCode::NO_CONTENT
    );
    // A failed account deletion keeps the usage rows that belong to it.
    sqlx::query("CREATE OR REPLACE FUNCTION smallnext_delete_anonymous_user(user_id TEXT) RETURNS BOOLEAN LANGUAGE SQL AS 'SELECT FALSE'")
        .execute(&fixture.database)
        .await
        .unwrap();
    assert_eq!(
        fixture.delete_account("other", false).await,
        StatusCode::SERVICE_UNAVAILABLE
    );
    assert_eq!(fixture.usage_rows("other").await, 1);
    assert_eq!(fixture.remote.calls.lock().unwrap().len(), 4);
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; mock auth/provider against isolated PostgreSQL"]
async fn timeouts_and_cancellations_do_not_exhaust_the_day() {
    let mut fixture = Fixture::new().await;
    fixture.use_production_limits(21).await;
    fixture.config.evaluation_timeout = std::time::Duration::from_millis(20);
    fixture.app = super::router(Some(fixture.config.clone()), fixture.database.clone());
    fixture.remote.delay_ms.store(5_000, Ordering::SeqCst);
    for index in 0..10 {
        let response = fixture.request(&format!("user-{index}"), "timeout").await;
        assert_eq!(result(response).await["disposition"], "timed_out");
    }
    for index in 10..20 {
        let response = fixture.request(&format!("user-{index}"), "cancel").await;
        assert_eq!(response.status(), StatusCode::OK);
        drop(response);
    }
    // Each keeps its two-call ceiling, yet the day stays open.
    assert_eq!(fixture.charged_and_started().await, (20 * 28_192, 20));
    fixture.remote.delay_ms.store(0, Ordering::SeqCst);
    fixture.config.evaluation_timeout = std::time::Duration::from_secs(120);
    fixture.app = super::router(Some(fixture.config.clone()), fixture.database.clone());
    assert_eq!(
        result(fixture.request("user-20", "after").await).await["disposition"],
        "accepted"
    );
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; mock auth/provider against isolated PostgreSQL"]
async fn one_user_can_make_50_full_ceiling_requests_inside_the_daily_budget() {
    let mut fixture = Fixture::new().await;
    fixture.use_production_limits(2).await;
    // Without usage each request keeps the most it can ever be charged.
    *fixture.remote.mode.lock().unwrap() = "missing_usage".into();
    for index in 1..=50 {
        assert_eq!(
            result(fixture.request("user-0", "full").await).await["disposition"],
            "accepted",
            "request {index}"
        );
    }
    assert_eq!(
        fixture.request("user-0", "full").await.status(),
        StatusCode::TOO_MANY_REQUESTS
    );
    assert_eq!(fixture.charged_and_started().await, (50 * 28_192, 50));
    assert!(50 * 28_192 < fixture.config.daily_limit);
    assert_eq!(
        result(fixture.request("user-1", "another").await).await["disposition"],
        "accepted"
    );
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; mock auth/provider against isolated PostgreSQL"]
async fn full_slots_wait_then_run_or_refuse_and_a_disconnected_waiter_reserves_nothing() {
    let mut fixture = Fixture::new().await;
    fixture.use_production_limits(11).await;
    fixture.config.slot_wait = std::time::Duration::from_millis(100);
    fixture.app = super::router(Some(fixture.config.clone()), fixture.database.clone());
    // An unread response keeps its slot and reservation.
    let mut active = Vec::new();
    for index in 0..8 {
        let response = fixture.request(&format!("user-{index}"), "active").await;
        assert_eq!(response.status(), StatusCode::OK);
        active.push(response);
    }
    assert_eq!(
        fixture.request("user-8", "refused").await.status(),
        StatusCode::SERVICE_UNAVAILABLE
    );
    assert_eq!(fixture.charged_and_started().await.1, 8);
    fixture
        .config
        .rejections()
        .flush(&fixture.database)
        .await
        .unwrap();
    assert_eq!(fixture.rejections().await, json!({"capacity": 1}));
    for response in active.drain(..) {
        assert_eq!(result(response).await["disposition"], "accepted");
    }

    fixture.config.slot_wait = std::time::Duration::from_secs(30);
    let server = Arc::new(super::Server {
        admission: super::admission::Admission::new(fixture.config.slot_wait),
        reports: super::reports::DailyReports::default(),
        config: fixture.config.clone(),
        database: fixture.database.clone(),
    });
    fixture.app = super::routes(server.clone());
    for index in 0..8 {
        active.push(fixture.request(&format!("user-{index}"), "active").await);
    }
    let waiters = async |count: usize| {
        tokio::time::timeout(std::time::Duration::from_secs(10), async {
            while server.admission.waiters() != count {
                tokio::time::sleep(std::time::Duration::from_millis(5)).await;
            }
        })
        .await
        .unwrap_or_else(|_| panic!("never reached {count} waiters"));
    };
    // A real connection proves that Hyper drops the waiting handler on disconnect.
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}/v1/suggestions", listener.local_addr().unwrap());
    let app = fixture.app.clone();
    let http = tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
    let input: serde_json::Value =
        serde_json::from_str(include_str!("../../examples/development-ai-input.json")).unwrap();
    let disconnected = tokio::spawn(
        reqwest::Client::new()
            .post(url)
            .bearer_auth(token("user-9"))
            .json(&json!({"state_key":"disconnected","input":input}))
            .send(),
    );
    waiters(1).await;
    disconnected.abort();
    waiters(0).await;
    let user_delay = &fixture.remote.user_delay_ms;
    user_delay.store(100, Ordering::SeqCst);
    let (waited, ()) = tokio::join!(fixture.request("user-10", "waited"), async {
        waiters(1).await;
        assert_eq!(fixture.charged_and_started().await.1, 16);
        tokio::time::sleep(std::time::Duration::from_millis(20)).await;
        user_delay.store(400, Ordering::SeqCst);
        drop(active.pop());
    });
    user_delay.store(0, Ordering::SeqCst);
    assert_eq!(result(waited).await["disposition"], "accepted");
    assert_eq!(fixture.charged_and_started().await.1, 17);
    // The wait for a slot is visible, apart from the model calls.
    let waited = fixture.latest().await;
    let queue_ms = waited["queue_ms"].as_i64().unwrap();
    assert!((20..400).contains(&queue_ms), "{waited}");
    // Both identity checks count as authentication, and the second one not as waiting.
    assert!(waited["auth_ms"].as_i64().unwrap() >= 500, "{waited}");
    assert_eq!(fixture.usage_rows("user-9").await, 0);

    // A session that ends in the queue reserves and sends nothing once a slot frees up.
    active.push(fixture.request("user-7", "active").await);
    let calls = fixture.remote.calls.lock().unwrap().len();
    let (ended, ()) = tokio::join!(fixture.request("user-9", "ended"), async {
        waiters(1).await;
        sqlx::query("UPDATE fixture_sessions SET active=FALSE WHERE user_id=$1")
            .bind(identity("user-9"))
            .execute(&fixture.database)
            .await
            .unwrap();
        drop(active.pop());
    });
    assert_eq!(ended.status(), StatusCode::UNAUTHORIZED);
    assert_eq!(fixture.remote.calls.lock().unwrap().len(), calls);
    assert_eq!(fixture.charged_and_started().await.1, 18);
    assert_eq!(fixture.usage_rows("user-9").await, 0);
    let rejections = fixture.config.rejections();
    rejections.flush(&fixture.database).await.unwrap();
    let mut expected = json!({"capacity": 1, "auth_invalid": 1});
    assert_eq!(fixture.rejections().await, expected);

    // The check after the queue gets what is left of the shared limit.
    user_delay.store(5_000, Ordering::SeqCst);
    let mut headers = axum::http::HeaderMap::new();
    let bearer = format!("Bearer {}", token("user-8"));
    headers.insert("Authorization", bearer.parse().unwrap());
    let left = std::time::Duration::from_millis(50);
    let trace = super::metrics::Trace::default();
    assert_eq!(
        super::authenticate(&server, &headers, &trace, left).await,
        Err(StatusCode::GATEWAY_TIMEOUT)
    );
    rejections.flush(&fixture.database).await.unwrap();
    expected["auth_timeout"] = json!(1);
    assert_eq!(fixture.rejections().await, expected);
    drop(active);
    http.abort();
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; mock auth/provider against isolated PostgreSQL"]
async fn full_slots_and_waiters_settle_within_the_production_connection_pool() {
    let mut fixture = Fixture::new().await;
    fixture.use_production_limits(24).await;
    let url = std::env::var("TEST_DATABASE_URL").unwrap();
    let options: sqlx::postgres::PgConnectOptions = url.parse().unwrap();
    let pool = PgPoolOptions::new()
        .max_connections(super::DATABASE_CONNECTIONS)
        .acquire_timeout(std::time::Duration::from_secs(5))
        .connect_with(options.options([("search_path", fixture.schema.as_str())]))
        .await
        .unwrap();
    fixture.app = super::router(Some(fixture.config.clone()), pool.clone());
    fixture.remote.delay_ms.store(50, Ordering::SeqCst);
    let fixture = Arc::new(fixture);
    // 8 run and 16 wait.
    let requests: Vec<_> = (0..24)
        .map(|index| {
            let fixture = fixture.clone();
            tokio::spawn(async move {
                result(fixture.request(&format!("user-{index}"), "burst").await).await
            })
        })
        .collect();
    for request in requests {
        assert_eq!(request.await.unwrap()["disposition"], "accepted");
    }
    let (charged, started) = fixture.charged_and_started().await;
    assert_eq!(started, 24);
    // Every reservation was settled down to its observed usage.
    assert!(charged < 28_192, "{charged}");
    pool.close().await;
    let Ok(fixture) = Arc::try_unwrap(fixture) else {
        panic!("requests ended");
    };
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; mock auth/provider against isolated PostgreSQL"]
async fn input_that_expands_under_nfkc_is_refused_unsent_and_leaves_the_month_open() {
    let mut fixture = Fixture::new().await;
    fixture.use_production_limits(1).await;
    let mut input: serde_json::Value =
        serde_json::from_str(include_str!("../../examples/development-ai-input.json")).unwrap();
    // About 30 KB as sent and ten times that after NFKC.
    input["available"] = json!(["\u{FDFA}".repeat(10_000)]);
    let body = result(fixture.request_input("user-0", "expanding", input).await).await;
    assert_eq!(body["disposition"], "failed");
    assert!(body["proposal"].is_null());
    assert_eq!(body["usage"][0]["cost_micro_usd"], 0);
    assert!(fixture.remote.calls.lock().unwrap().is_empty());
    let row = fixture.latest().await;
    assert_eq!(
        (&row["failed_role"], &row["failure"]),
        (&json!("generate"), &json!("input_too_large"))
    );
    assert!(row["generate_input_tokens"].is_null());
    // The whole reservation is returned.
    let budget: (i64, i64, bool) =
        sqlx::query_as("SELECT charged_micro_usd, day_charged_micro_usd, blocked FROM ai_budget")
            .fetch_one(&fixture.database)
            .await
            .unwrap();
    assert_eq!(budget, (0, 0, false));
    assert_eq!(
        result(fixture.request("user-0", "after").await).await["disposition"],
        "accepted"
    );
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; mock auth/provider against isolated PostgreSQL"]
async fn refused_checker_call_settles_to_the_generate_call_only() {
    let mut fixture = Fixture::new().await;
    fixture.use_production_limits(1).await;
    *fixture.remote.mode.lock().unwrap() = "long_action".into();
    let body = result(fixture.request("user-0", "long").await).await;
    assert_eq!(body["disposition"], "failed");
    assert_eq!(fixture.remote.calls.lock().unwrap().len(), 1);
    let spent = body["usage"][0]["cost_micro_usd"].as_i64().unwrap();
    assert!(spent > 0);
    let row = fixture.latest().await;
    assert_eq!(
        (&row["failed_role"], &row["failure"]),
        (&json!("check"), &json!("input_too_large"))
    );
    assert_eq!(row["generate_input_tokens"], 11);
    assert!(row["check_input_tokens"].is_null());
    assert_eq!(body["usage"][1]["cost_micro_usd"], 0);
    let budget: (i64, bool) = sqlx::query_as("SELECT charged_micro_usd, blocked FROM ai_budget")
        .fetch_one(&fixture.database)
        .await
        .unwrap();
    assert_eq!(budget, (spent, false));
    fixture.close().await;
}
