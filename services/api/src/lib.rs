use axum::{Json, Router, extract::State, http::StatusCode, routing::get};
use serde::{Deserialize, Serialize};
use sqlx::PgPool;
use utoipa::{OpenApi, ToSchema};

pub mod development_ai;
pub mod error_reports;
pub mod suggestion;
mod timing;
mod transport;
pub mod user_ai;

#[derive(Clone)]
pub struct AppState {
    pub database: PgPool,
}

#[derive(Debug, Serialize, Deserialize, ToSchema, PartialEq)]
pub struct HealthResponse {
    pub status: String,
}

#[utoipa::path(
    get, path = "/health",
    responses((status = 200, description = "API process is running", body = HealthResponse))
)]
async fn health() -> Json<HealthResponse> {
    Json(HealthResponse {
        status: "ok".into(),
    })
}

#[utoipa::path(
    get, path = "/ready",
    responses(
        (status = 200, description = "Database is reachable", body = HealthResponse),
        (status = 503, description = "Database is unavailable", body = HealthResponse)
    )
)]
async fn ready(State(state): State<AppState>) -> (StatusCode, Json<HealthResponse>) {
    match sqlx::query("SELECT 1").execute(&state.database).await {
        Ok(_) => (
            StatusCode::OK,
            Json(HealthResponse {
                status: "ok".into(),
            }),
        ),
        Err(error) => {
            tracing::warn!(%error, "database readiness check failed");
            (
                StatusCode::SERVICE_UNAVAILABLE,
                Json(HealthResponse {
                    status: "unavailable".into(),
                }),
            )
        }
    }
}

#[derive(OpenApi)]
#[openapi(
    info(title = "Smallnext API", version = "0.1.0"),
    paths(
        health,
        ready,
        user_ai::suggest,
        user_ai::reports::report_suggestion,
        user_ai::delete_account
    ),
    components(schemas(
        HealthResponse,
        user_ai::SuggestionRequest,
        user_ai::SuggestionResponse,
        user_ai::reports::SuggestionReport,
        user_ai::reports::ReportKind,
        user_ai::reports::ReportReason,
        suggestion::AiInput,
        suggestion::Proposal,
        suggestion::ProposalStatus,
        user_ai::provider::Usage
    ))
)]
pub struct ApiDoc;

pub fn api_document() -> utoipa::openapi::OpenApi {
    let mut document = ApiDoc::openapi();
    // The project has not selected a public license yet.
    document.info.license = None;
    use utoipa::openapi::security::{HttpAuthScheme, HttpBuilder, SecurityScheme};
    document
        .components
        .as_mut()
        .expect("declared schemas")
        .add_security_scheme(
            "supabaseAccessToken",
            SecurityScheme::Http(
                HttpBuilder::new()
                    .scheme(HttpAuthScheme::Bearer)
                    .bearer_format("Supabase access token")
                    .build(),
            ),
        );
    document
}

pub fn router(database: PgPool) -> Router {
    Router::new()
        .route("/health", get(health))
        .route("/ready", get(ready))
        .route("/openapi.json", get(|| async { Json(api_document()) }))
        .with_state(AppState { database })
}

pub async fn migrate(database: &PgPool) -> Result<(), sqlx::migrate::MigrateError> {
    let mut migrator = sqlx::migrate!();
    // A rollback runs an earlier image after a later migration, so unknown versions are allowed.
    // A changed checksum or a half-applied migration still fails.
    migrator.set_ignore_missing(true);
    migrator.run(database).await
}
