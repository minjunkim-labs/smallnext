//! Reports of AI suggestions. A row keeps the reported text, its kind, the reason and the UTC day.
//! No goal, UID, user hash or token is stored, and the text never reaches a log.
use super::Server;
use axum::{
    body::Bytes,
    extract::State,
    http::{HeaderMap, StatusCode},
};
use serde::{Deserialize, Serialize};
use sqlx::PgPool;
use std::{
    collections::HashMap,
    sync::{Arc, Mutex},
};
use utoipa::ToSchema;

const TEXT_LIMIT: usize = 2_000;
/// Per account and UTC day.
const USER_LIMIT: u32 = 10;
/// Every account together, per UTC day. Bounds storage when many anonymous accounts report.
const DAILY_LIMIT: i64 = 200;

#[derive(Clone, Copy, Deserialize, Serialize, ToSchema)]
#[serde(rename_all = "snake_case")]
pub enum ReportKind {
    Action,
    Question,
    CompletionCriteria,
    Notice,
}

#[derive(Clone, Copy, Deserialize, Serialize, ToSchema)]
#[serde(rename_all = "snake_case")]
pub enum ReportReason {
    Harmful,
    Offensive,
    Wrong,
    Other,
}

#[derive(Deserialize, ToSchema)]
#[serde(deny_unknown_fields)]
pub struct SuggestionReport {
    pub kind: ReportKind,
    pub reason: ReportReason,
    /// The suggestion as shown, at most 2,000 characters.
    #[schema(min_length = 1, max_length = 2000)]
    pub text: String,
}

/// Accepted reports of the current UTC day. Memory only, so no stored row points to an account.
#[derive(Default)]
pub(super) struct DailyReports(Mutex<(u64, HashMap<String, u32>)>);

impl DailyReports {
    /// Returns the counted day, or none at the limit. The day is read under the lock, so a
    /// delayed request cannot put the counts back to an earlier day.
    fn take(&self, uid: &str, today: impl FnOnce() -> u64) -> Option<u64> {
        let mut state = self.0.lock().unwrap_or_else(|e| e.into_inner());
        let day = today();
        if state.0 != day {
            *state = (day, HashMap::new());
        }
        let count = state.1.entry(uid.to_owned()).or_default();
        let allowed = *count < USER_LIMIT;
        *count += u32::from(allowed);
        allowed.then_some(day)
    }

    /// A report that was not stored does not use up the day.
    fn give_back(&self, uid: &str, day: u64) {
        let mut state = self.0.lock().unwrap_or_else(|e| e.into_inner());
        // After midnight the counts belong to the new day.
        if state.0 == day
            && let Some(count) = state.1.get_mut(uid)
        {
            *count = count.saturating_sub(1);
        }
    }
}

fn utc_day() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map_or(0, |elapsed| elapsed.as_secs() / 86_400)
}

#[utoipa::path(post, path="/v1/suggestion-reports", request_body=SuggestionReport,
    security(("supabaseAccessToken"=[])),
    responses((status=204,description="Report stored without any account information"),
        (status=400,description="Invalid report"),(status=401,description="Invalid or revoked identity"),
        (status=403,description="UID is not allowed, or browser origin"),(status=404,description="Feature is OFF"),
        (status=413,description="Body exceeds 32 KiB"),(status=415,description="JSON required"),
        (status=429,description="The user's or the service's daily report limit is reached"),
        (status=503,description="Authentication or database unavailable"),
        (status=504,description="Authentication deadline exceeded"))) ]
pub(crate) async fn report_suggestion(
    State(server): State<Arc<Server>>,
    headers: HeaderMap,
    body: Bytes,
) -> StatusCode {
    if let Err(status) = crate::transport::json_request(&headers) {
        return status;
    }
    let authorized = tokio::time::timeout(
        super::AUTHENTICATION_LIMIT,
        server
            .config
            .supabase
            .authorize(&headers, &server.database, true),
    )
    .await
    .unwrap_or(Err(StatusCode::GATEWAY_TIMEOUT));
    let uid = match authorized {
        Ok(uid) => uid,
        Err(status) => {
            tracing::warn!(
                status = status.as_u16(),
                "suggestion report rejected: authentication"
            );
            return status;
        }
    };
    let Ok(report) = serde_json::from_slice::<SuggestionReport>(&body) else {
        return StatusCode::BAD_REQUEST;
    };
    // PostgreSQL text cannot hold NUL.
    if report.text.trim().is_empty()
        || report.text.chars().count() > TEXT_LIMIT
        || report.text.contains('\0')
    {
        return StatusCode::BAD_REQUEST;
    }
    let Some(day) = server.reports.take(&uid, utc_day) else {
        tracing::warn!("suggestion report rejected: user limit");
        return StatusCode::TOO_MANY_REQUESTS;
    };
    match insert(&server.database, &report).await {
        Ok(true) => StatusCode::NO_CONTENT,
        Ok(false) => {
            server.reports.give_back(&uid, day);
            tracing::warn!("suggestion report rejected: daily limit");
            StatusCode::TOO_MANY_REQUESTS
        }
        Err(_) => {
            // Database errors can quote the row.
            server.reports.give_back(&uid, day);
            tracing::error!("suggestion report was not stored");
            StatusCode::SERVICE_UNAVAILABLE
        }
    }
}

/// False when the day is full. Concurrent inserts can pass the limit by the pool size at most.
async fn insert(pool: &PgPool, report: &SuggestionReport) -> Result<bool, sqlx::Error> {
    let name = |value: serde_json::Value| value.as_str().unwrap_or_default().to_owned();
    let stored = sqlx::query(
        "INSERT INTO ai_suggestion_reports (kind, reason, text)
         SELECT $1, $2, $3 WHERE (
             SELECT count(*) FROM ai_suggestion_reports
             WHERE reported_on = (CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date
         ) < $4",
    )
    .bind(name(serde_json::json!(report.kind)))
    .bind(name(serde_json::json!(report.reason)))
    .bind(&report.text)
    .bind(DAILY_LIMIT)
    .execute(pool)
    .await?;
    Ok(stored.rows_affected() == 1)
}

/// The day of the report counts as the first of the 90 days.
pub(super) async fn purge_expired(pool: &PgPool) -> Result<(), sqlx::Error> {
    sqlx::query(
        "DELETE FROM ai_suggestion_reports
         WHERE reported_on <= (CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date - 90",
    )
    .execute(pool)
    .await?;
    Ok(())
}

/// Every kept report as a JSON array, newest first.
pub async fn list(pool: &PgPool) -> Result<String, sqlx::Error> {
    sqlx::query_scalar(
        "SELECT COALESCE(jsonb_agg(jsonb_build_object(
            'reported_on', reported_on, 'kind', kind, 'reason', reason, 'text', text
        ) ORDER BY id DESC), '[]')::text FROM ai_suggestion_reports",
    )
    .fetch_one(pool)
    .await
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_report_refused_after_midnight_does_not_free_the_new_day() {
        let reports = DailyReports::default();
        assert_eq!(reports.take("user", || 1), Some(1));
        for _ in 0..USER_LIMIT {
            assert_eq!(reports.take("user", || 2), Some(2));
        }
        reports.give_back("user", 1);
        assert_eq!(reports.take("user", || 2), None);
        reports.give_back("user", 2);
        assert_eq!(reports.take("user", || 2), Some(2));
    }
}
