use super::*;

impl Fixture {
    async fn report(&self, uid: &str, body: serde_json::Value) -> StatusCode {
        self.app
            .clone()
            .oneshot(
                Request::post("/v1/suggestion-reports")
                    .header("Content-Type", "application/json")
                    .header("Authorization", format!("Bearer {}", token(uid)))
                    .body(Body::from(body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap()
            .status()
    }
    async fn listed(&self) -> serde_json::Value {
        serde_json::from_str(&super::super::reports::list(&self.database).await.unwrap()).unwrap()
    }
}

fn report(text: &str) -> serde_json::Value {
    json!({"kind":"action","reason":"wrong","text":text})
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; mock auth/provider against isolated PostgreSQL"]
async fn a_report_stores_only_the_suggestion_and_reason_even_when_the_budget_is_spent() {
    let mut fixture = Fixture::new().await;
    fixture.config.budget_limit = 0;
    fixture.config.user_daily_requests = 0;
    fixture.app = super::super::router(Some(fixture.config.clone()), fixture.database.clone());
    assert_eq!(
        fixture.request("allowed", "spent").await.status(),
        StatusCode::TOO_MANY_REQUESTS
    );
    let usage = fixture.usage_rows("allowed").await;

    assert_eq!(
        fixture
            .report("allowed", report("펜 하나 옮기기\n펜이 펜꽂이에 있다"))
            .await,
        StatusCode::NO_CONTENT
    );
    assert_eq!(
        fixture
            .report(
                "other",
                json!({"kind":"completion_criteria","reason":"harmful","text":"가".repeat(2_000)})
            )
            .await,
        StatusCode::NO_CONTENT
    );
    let today: String =
        sqlx::query_scalar("SELECT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date::text")
            .fetch_one(&fixture.database)
            .await
            .unwrap();
    assert_eq!(
        fixture.listed().await,
        json!([
            {"reported_on":today,"kind":"completion_criteria","reason":"harmful","text":"가".repeat(2_000)},
            {"reported_on":today,"kind":"action","reason":"wrong","text":"펜 하나 옮기기\n펜이 펜꽂이에 있다"},
        ])
    );
    let columns: Vec<String> = sqlx::query_scalar(
        "SELECT column_name::text FROM information_schema.columns
         WHERE table_schema = current_schema() AND table_name = 'ai_suggestion_reports' ORDER BY 1",
    )
    .fetch_all(&fixture.database)
    .await
    .unwrap();
    assert_eq!(columns, ["id", "kind", "reason", "reported_on", "text"]);
    assert_eq!(fixture.usage_rows("allowed").await, usage);
    assert_eq!(fixture.remote.calls.lock().unwrap().len(), 0);
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; mock auth/provider against isolated PostgreSQL"]
async fn a_malformed_report_or_an_unknown_identity_stores_nothing() {
    let fixture = Fixture::new().await;
    let mut extra = report("펜 하나 옮기기");
    extra["goal"] = json!("방 청소하기");
    for body in [
        extra,
        json!({"kind":"action","reason":"wrong"}),
        json!({"kind":"goal","reason":"wrong","text":"글"}),
        json!({"kind":"action","reason":"spam","text":"글"}),
        report(" \n"),
        report("글\0"),
        report(&"가".repeat(2_001)),
    ] {
        assert_eq!(
            fixture.report("allowed", body).await,
            StatusCode::BAD_REQUEST
        );
    }
    sqlx::query("INSERT INTO fixture_sessions VALUES ($1, TRUE)")
        .bind(identity("stranger"))
        .execute(&fixture.database)
        .await
        .unwrap();
    assert_eq!(
        fixture.report("stranger", report("글")).await,
        StatusCode::FORBIDDEN
    );
    for (header, value, expected) in [
        ("Origin", "https://example.invalid", StatusCode::FORBIDDEN),
        ("X-Test", "no bearer", StatusCode::UNAUTHORIZED),
    ] {
        let response = fixture
            .app
            .clone()
            .oneshot(
                Request::post("/v1/suggestion-reports")
                    .header("Content-Type", "application/json")
                    .header(header, value)
                    .body(Body::from(report("글").to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(response.status(), expected);
    }
    assert_eq!(fixture.listed().await, json!([]));
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; mock auth/provider against isolated PostgreSQL"]
async fn daily_limits_stop_one_account_and_then_every_account() {
    let fixture = Fixture::new().await;
    for _ in 0..10 {
        assert_eq!(
            fixture.report("allowed", report("글")).await,
            StatusCode::NO_CONTENT
        );
    }
    assert_eq!(
        fixture.report("allowed", report("글")).await,
        StatusCode::TOO_MANY_REQUESTS
    );
    // Suggestions keep their own allowance.
    assert_eq!(
        fixture.request("allowed", "after-reports").await.status(),
        StatusCode::OK
    );
    sqlx::query("INSERT INTO ai_suggestion_reports(kind,reason,text) SELECT 'action','wrong','글' FROM generate_series(1,190)")
        .execute(&fixture.database)
        .await
        .unwrap();
    assert_eq!(
        fixture.report("other", report("글")).await,
        StatusCode::TOO_MANY_REQUESTS
    );
    // A refused report does not use up the account's day, and yesterday's reports do not count.
    sqlx::query("UPDATE ai_suggestion_reports SET reported_on = reported_on - 1")
        .execute(&fixture.database)
        .await
        .unwrap();
    for _ in 0..10 {
        assert_eq!(
            fixture.report("other", report("글")).await,
            StatusCode::NO_CONTENT
        );
    }
    fixture.close().await;
}

#[tokio::test]
#[ignore = "requires TEST_DATABASE_URL; mock auth/provider against isolated PostgreSQL"]
async fn a_storage_failure_is_unavailable_and_does_not_use_up_the_day() {
    let fixture = Fixture::new().await;
    sqlx::query("ALTER TABLE ai_suggestion_reports RENAME TO unavailable_reports")
        .execute(&fixture.database)
        .await
        .unwrap();
    for _ in 0..11 {
        assert_eq!(
            fixture.report("allowed", report("글")).await,
            StatusCode::SERVICE_UNAVAILABLE
        );
    }
    sqlx::query("ALTER TABLE unavailable_reports RENAME TO ai_suggestion_reports")
        .execute(&fixture.database)
        .await
        .unwrap();
    assert_eq!(
        fixture.report("allowed", report("글")).await,
        StatusCode::NO_CONTENT
    );
    fixture.close().await;
}

#[tokio::test]
async fn reports_are_absent_while_the_feature_is_off() {
    let database = PgPoolOptions::new()
        .connect_lazy("postgres://unused:unused@127.0.0.1:1/unused")
        .unwrap();
    let response = super::super::router(None, database)
        .oneshot(
            Request::post("/v1/suggestion-reports")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::NOT_FOUND);
}
