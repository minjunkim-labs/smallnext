//! User API. The registered flag is OFF until a separate release decision.
mod admission;
mod auth;
pub mod budget;
pub mod metrics;
pub(crate) mod provider;
pub mod report;
pub mod reports;
use crate::suggestion::{AiInput, Disposition, Proposal, validate_input};
use axum::{
    Router,
    body::Bytes,
    extract::{DefaultBodyLimit, State, rejection::BytesRejection},
    http::{HeaderMap, StatusCode},
    response::{IntoResponse, Response},
    routing::{delete, post},
};
use metrics::{Failure, Rejection, Stage};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use sqlx::PgPool;
use std::{
    sync::Arc,
    time::{Duration, Instant},
};
use utoipa::ToSchema;

/// Each running request holds one connection for its advisory lock. The spare ones serve
/// reservation, settlement, authentication, metrics and the purge.
pub const DATABASE_CONNECTIONS: u32 = admission::MAX_ACTIVE as u32 + 4;

// #237 beta ceilings were 30 USD a month, 3 USD a day and 20 requests per user a day. On
// 2026-12-23 the owner raised the month to 100 USD and the user to 50 requests; the day keeps
// headroom over 100/30 for a busy day.
const MONTHLY_CEILING_MICRO_USD: u64 = 100_000_000;
const DAILY_CEILING_MICRO_USD: u64 = 5_000_000;
const USER_DAILY_CEILING: u64 = 50;

// Both identity checks of one request share this limit.
const AUTHENTICATION_LIMIT: Duration = Duration::from_secs(20);

// Authentication 20 s + this wait + evaluation 120 s stay under the app's 160 s timeout.
const SLOT_WAIT: Duration = Duration::from_secs(10);

#[derive(Clone)]
pub struct Config {
    supabase: auth::Supabase,
    provider: provider::Provider,
    slot_wait: Duration,
    evaluation_timeout: Duration,
    budget_limit: i64,
    daily_limit: i64,
    user_daily_requests: i64,
    usage_key: Vec<u8>,
    rejections: metrics::Rejections,
}

#[derive(Deserialize, ToSchema)]
#[serde(deny_unknown_fields)]
pub struct SuggestionRequest {
    pub state_key: String,
    pub input: AiInput,
}

#[derive(Serialize, ToSchema)]
pub struct SuggestionResponse {
    pub disposition: String,
    pub proposal: Option<Proposal>,
    pub usage: Vec<provider::Usage>,
    pub elapsed_ms: u64,
}

pub(crate) struct Server {
    config: Config,
    database: PgPool,
    admission: admission::Admission,
    reports: reports::DailyReports,
}

impl Config {
    pub fn from_environment() -> Result<Option<Self>, &'static str> {
        let enabled = crate::transport::flag_default("user_server_ai");
        let enabled = match std::env::var("USER_SERVER_AI") {
            Ok(value) => value == "1",
            Err(std::env::VarError::NotPresent) => enabled,
            Err(_) => false,
        };
        if !enabled {
            return Ok(None);
        }
        let url = required("SUPABASE_URL")?;
        let publishable_key = required("SUPABASE_PUBLISHABLE_KEY")?;
        // Public access is explicit; any other value keeps the UID allowlist mandatory.
        let allowed = if std::env::var("AI_PUBLIC_ACCESS").as_deref() == Ok("1") {
            None
        } else {
            Some(
                required("AI_ALLOWED_SUPABASE_UIDS")?
                    .split(',')
                    .map(|v| v.trim().to_owned())
                    .collect(),
            )
        };
        let usage_key = required("AI_USAGE_HASH_KEY")?;
        if usage_key.len() < 32 {
            return Err("AI_USAGE_HASH_KEY must be a random value of at least 32 characters");
        }
        let provider = provider::Provider::from_environment()?;
        let budget_limit =
            provider::number("AI_BUDGET_MICRO_USD", MONTHLY_CEILING_MICRO_USD)? as i64;
        if provider.role_ceiling() * 2 > budget_limit {
            return Err("two full model calls exceed the approved evaluation budget");
        }
        Ok(Some(Self {
            supabase: auth::Supabase::new(url, publishable_key, allowed)?,
            provider,
            slot_wait: SLOT_WAIT,
            evaluation_timeout: Duration::from_secs(120),
            budget_limit,
            daily_limit: provider::number("AI_DAILY_BUDGET_MICRO_USD", DAILY_CEILING_MICRO_USD)?
                as i64,
            user_daily_requests: provider::number("AI_USER_DAILY_REQUESTS", USER_DAILY_CEILING)?
                as i64,
            usage_key: usage_key.into_bytes(),
            rejections: metrics::Rejections::default(),
        }))
    }

    /// The router's rejection counts, for the caller that flushes them.
    pub fn rejections(&self) -> metrics::Rejections {
        self.rejections.clone()
    }
}

#[cfg(test)]
impl Config {
    fn test_config() -> Self {
        Self {
            supabase: auth::Supabase::new(
                "https://test-project.supabase.co".into(),
                "sb_publishable_test".into(),
                Some([tests::identity("allowed"), tests::identity("other")].into()),
            )
            .unwrap(),
            provider: provider::Provider::test_provider(),
            slot_wait: SLOT_WAIT,
            evaluation_timeout: Duration::from_secs(120),
            budget_limit: 100_000,
            daily_limit: 100_000,
            user_daily_requests: 1_000,
            usage_key: b"test-usage-key-with-at-least-32-bytes".to_vec(),
            rejections: metrics::Rejections::default(),
        }
    }
    fn with_test_server(mut self, url: String) -> Self {
        self.supabase.endpoints = auth::Endpoints {
            keys: format!("{url}/keys"),
            user: format!("{url}/user"),
        };
        self.provider.endpoint = format!("{url}/messages");
        self
    }
}

pub fn router(config: Option<Config>, database: PgPool) -> Router {
    let Some(config) = config else {
        return Router::new();
    };
    routes(Arc::new(Server {
        admission: admission::Admission::new(config.slot_wait),
        reports: reports::DailyReports::default(),
        config,
        database,
    }))
}

fn routes(server: Arc<Server>) -> Router {
    Router::new()
        .route("/v1/suggestions", post(suggest))
        .route("/v1/suggestion-reports", post(reports::report_suggestion))
        .route("/v1/account", delete(delete_account))
        .layer(DefaultBodyLimit::max(32 * 1024))
        .with_state(server)
}

#[utoipa::path(post, path="/v1/suggestions", request_body=SuggestionRequest,
    security(("supabaseAccessToken"=[])),
    responses((status=200,description="Checked disposition; only accepted includes a proposal",body=SuggestionResponse),
        (status=400,description="Invalid input"),(status=401,description="Invalid or revoked identity"),
        (status=403,description="UID is not allowed, or browser origin"),(status=404,description="Feature is OFF"),
        (status=409,description="The same user already has an active request"),
        (status=413,description="Body exceeds 32 KiB"),(status=415,description="JSON required"),
        (status=429,description="Monthly or daily budget, or the user's daily request limit, is reached"),
        (status=503,description="Authentication, database or request capacity unavailable"),
        (status=504,description="Authentication deadline exceeded"))) ]
pub(crate) async fn suggest(
    State(server): State<Arc<Server>>,
    headers: HeaderMap,
    body: Result<Bytes, BytesRejection>,
) -> Response {
    let started = Instant::now();
    let timing_id = crate::timing::run_id(&headers);
    let trace = metrics::Trace::default();
    let reject = |reason: Rejection| {
        server.config.rejections.count(reason);
        reason.status().into_response()
    };
    let body = match body {
        Ok(body) => body,
        Err(error) => {
            server.config.rejections.count(Rejection::InvalidRequest);
            return error.into_response();
        }
    };
    if let Err(status) = crate::transport::json_request(&headers) {
        server.config.rejections.count(Rejection::InvalidRequest);
        return status.into_response();
    }
    let uid = match authenticate(&server, &headers, &trace, AUTHENTICATION_LIMIT).await {
        Ok(uid) => uid,
        Err(status) => return status.into_response(),
    };
    let authentication_left = AUTHENTICATION_LIMIT.saturating_sub(started.elapsed());
    let Ok(request) = serde_json::from_slice::<SuggestionRequest>(&body) else {
        return reject(Rejection::InvalidRequest);
    };
    if !crate::transport::valid_state_key(&request.state_key) {
        return reject(Rejection::InvalidRequest);
    }
    if validate_input(&request.input).is_err() {
        return reject(Rejection::InvalidRequest);
    }
    // Hyper drops this handler when the client disconnects, which also leaves the queue.
    let queued = trace.time(Stage::Queue, server.admission.enter(&uid));
    let permit = match queued.await {
        Ok(permit) => permit,
        Err(status) => return reject(Rejection::from_admission(status)),
    };
    // The session can end while a request queues. Check again before anything is reserved or sent.
    if permit.waited
        && let Err(status) = authenticate(&server, &headers, &trace, authentication_left).await
    {
        return status.into_response();
    }
    let kind = request
        .input
        .request_kind
        .clone()
        .unwrap_or_else(|| "first_action".into());
    let reservation = match trace
        .time(
            Stage::Reserve,
            budget::reserve(
                &server.database,
                &uid,
                &metrics::user_hash(&server.config.usage_key, &uid),
                &kind,
                server.config.provider.role_ceiling() * 2,
                budget::Limits {
                    month: server.config.budget_limit,
                    day: server.config.daily_limit,
                    user_requests: server.config.user_daily_requests,
                },
            ),
        )
        .await
    {
        Ok(value) => value,
        Err(reason) => {
            if matches!(reason, Rejection::DatabaseUnavailable) {
                tracing::error!("AI request reservation failed");
            }
            return reject(reason);
        }
    };
    let recorder = metrics::Recorder::new(
        server.database.clone(),
        reservation.metric,
        kind,
        started,
        trace,
    );
    // Hyper owns the future. Drop aborts auth/provider I/O and rolls back the active lock.
    // The committed reservation remains charged if cancellation prevents settlement.
    // Dropping the recorder, polled or not, records the cancellation.
    let future = async move {
        let _permit = permit;
        let trace = &recorder.trace;
        let (disposition, proposal, usage) = match tokio::time::timeout(
            server.config.evaluation_timeout,
            server.config.provider.evaluate(&request.input, trace),
        )
        .await
        {
            Err(_) => {
                trace.time_out();
                reservation.release().await;
                (Disposition::TimedOut, None, Vec::new())
            }
            Ok(evaluation) => {
                if reservation
                    .settle(
                        &server.database,
                        evaluation.charged,
                        evaluation.overrun,
                        server.config.budget_limit,
                    )
                    .await
                    .is_err()
                {
                    tracing::error!("AI request settlement failed");
                    trace.fail(None, Failure::SettlementFailed);
                    (Disposition::Failed, None, evaluation.usage)
                } else {
                    trace.settled(evaluation.charged);
                    match evaluation.result {
                        Ok(proposal) => (Disposition::Accepted, Some(proposal), evaluation.usage),
                        Err(reason) => (reason, None, evaluation.usage),
                    }
                }
            }
        };
        let disposition: String = serde_json::to_value(disposition)
            .unwrap()
            .as_str()
            .unwrap()
            .into();
        let elapsed_ms = started.elapsed().as_millis().min(u64::MAX as u128) as u64;
        recorder.finish(&disposition, elapsed_ms).await;
        let response = SuggestionResponse {
            disposition,
            proposal,
            usage,
            elapsed_ms,
        };
        Bytes::from(serde_json::to_vec(&response).expect("finite checked response"))
    };
    crate::transport::deferred_response(crate::timing::response(timing_id, started, future))
}

/// Times one identity check and counts its rejection once.
async fn authenticate(
    server: &Server,
    headers: &HeaderMap,
    trace: &metrics::Trace,
    limit: Duration,
) -> Result<String, StatusCode> {
    let authorized = server
        .config
        .supabase
        .authorize(headers, &server.database, true);
    let authorized = trace.time(Stage::Auth, tokio::time::timeout(limit, authorized));
    let (status, reason) = match authorized.await {
        Ok(Ok(uid)) => return Ok(uid),
        Ok(Err(status)) => (status, Rejection::from_auth(status)),
        Err(_) => (StatusCode::GATEWAY_TIMEOUT, Rejection::AuthTimeout),
    };
    // Fixed text and status only: operators count rejected identities from host logs.
    tracing::warn!(
        status = status.as_u16(),
        "AI request rejected: authentication"
    );
    server.config.rejections.count(reason);
    Err(status)
}

#[utoipa::path(delete, path="/v1/account", security(("supabaseAccessToken"=[])),
    responses((status=204,description="The anonymous account, its sessions and its daily usage rows are deleted"),
        (status=401,description="Invalid or revoked identity"),(status=403,description="Browser origin"),
        (status=404,description="Feature is OFF"),
        (status=503,description="Authentication or database unavailable"),
        (status=504,description="Authentication deadline exceeded"))) ]
pub(crate) async fn delete_account(
    State(server): State<Arc<Server>>,
    headers: HeaderMap,
) -> StatusCode {
    if headers.contains_key(axum::http::header::ORIGIN) {
        return StatusCode::FORBIDDEN;
    }
    let uid = match tokio::time::timeout(
        Duration::from_secs(20),
        server
            .config
            .supabase
            .authorize(&headers, &server.database, false),
    )
    .await
    {
        Ok(Ok(uid)) => uid,
        Ok(Err(status)) => {
            tracing::warn!(
                status = status.as_u16(),
                "account deletion rejected: authentication"
            );
            return status;
        }
        Err(_) => {
            tracing::warn!(status = 504, "account deletion rejected: authentication");
            return StatusCode::GATEWAY_TIMEOUT;
        }
    };
    let user_hash = metrics::user_hash(&server.config.usage_key, &uid);
    // Usage rows and the account go together; a failed account deletion keeps both.
    let deleted = async {
        let mut transaction = server.database.begin().await?;
        sqlx::query("DELETE FROM ai_daily_usage WHERE user_hash = $1")
            .bind(&user_hash[..])
            .execute(&mut *transaction)
            .await?;
        let deleted: bool = sqlx::query_scalar("SELECT smallnext_delete_anonymous_user($1)")
            .bind(&uid)
            .fetch_one(&mut *transaction)
            .await?;
        if deleted {
            transaction.commit().await?;
        }
        Ok::<_, sqlx::Error>(deleted)
    }
    .await;
    if matches!(deleted, Ok(true)) {
        tracing::info!("anonymous account deleted");
        StatusCode::NO_CONTENT
    } else {
        tracing::error!("account deletion failed");
        StatusCode::SERVICE_UNAVAILABLE
    }
}

fn required(name: &str) -> Result<String, &'static str> {
    std::env::var(name)
        .ok()
        .filter(|v| !v.trim().is_empty() && !v.contains(['\r', '\n']))
        .ok_or("missing or invalid user AI configuration; see docs/SERVER_AI.md")
}

fn client(timeout: Duration) -> Result<reqwest::Client, &'static str> {
    reqwest::Client::builder()
        .redirect(reqwest::redirect::Policy::none())
        .retry(reqwest::retry::never())
        .timeout(timeout)
        .connect_timeout(Duration::from_secs(5))
        .build()
        .map_err(|_| "cannot initialize HTTPS client")
}

/// Why a remote JSON body was not read. The body itself never leaves `read_json`.
enum ReadError {
    Status(u16),
    Timeout,
    Connection,
    Invalid,
}

async fn read_json(mut response: reqwest::Response, limit: usize) -> Result<Value, ReadError> {
    if !response.status().is_success() {
        return Err(ReadError::Status(response.status().as_u16()));
    }
    if response.content_length().is_some_and(|n| n > limit as u64) {
        return Err(ReadError::Invalid);
    }
    let mut bytes = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(|error| {
        if error.is_timeout() {
            ReadError::Timeout
        } else {
            ReadError::Connection
        }
    })? {
        if bytes.len().saturating_add(chunk.len()) > limit {
            return Err(ReadError::Invalid);
        }
        bytes.extend_from_slice(&chunk);
    }
    serde_json::from_slice(&bytes).map_err(|_| ReadError::Invalid)
}

#[cfg(test)]
mod test_key;
#[cfg(test)]
mod tests;
