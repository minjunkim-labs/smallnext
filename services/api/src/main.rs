use sqlx::postgres::PgPoolOptions;
use std::{env, net::SocketAddr, time::Duration};
use tracing_subscriber::{EnvFilter, Layer, layer::SubscriberExt, util::SubscriberInitExt};

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let log_filter =
        EnvFilter::try_from_default_env().unwrap_or_else(|_| "smallnext_api=info".into());
    tracing_subscriber::registry()
        .with(tracing_subscriber::fmt::layer().with_filter(log_filter))
        .with(smallnext_api::error_reports::layer())
        .init();
    // Sentry must start before the runtime. Dropping the guard sends what is still queued.
    let error_reports = smallnext_api::error_reports::from_environment();
    if env::args().nth(1).as_deref() == Some("--test-error-report") {
        if error_reports.is_none() {
            return Err("set a valid SENTRY_DSN before the test".into());
        }
        tracing::error!("error report test");
        return Ok(());
    }
    tokio::runtime::Builder::new_multi_thread()
        .enable_all()
        .build()?
        .block_on(serve())
}

async fn serve() -> Result<(), Box<dyn std::error::Error>> {
    let database_url = env::var("DATABASE_URL")?;
    let address: SocketAddr = env::var("API_BIND_ADDRESS")
        .unwrap_or_else(|_| "127.0.0.1:8080".into())
        .parse()?;
    let development = smallnext_api::development_ai::http::from_environment(address)?;
    let user_ai = smallnext_api::user_ai::Config::from_environment()?;
    let database = PgPoolOptions::new()
        .max_connections(smallnext_api::user_ai::DATABASE_CONNECTIONS)
        .acquire_timeout(Duration::from_secs(5))
        .connect(&database_url)
        .await?;
    if env::var("API_AUTO_MIGRATE").as_deref() != Ok("0") {
        smallnext_api::migrate(&database).await?;
    }
    smallnext_api::user_ai::budget::purge_expired(&database).await?;
    let maintenance_database = database.clone();
    let rejections = user_ai.as_ref().map(|config| config.rejections());
    let maintenance_rejections = rejections.clone();
    let stopping = std::sync::Arc::new(tokio::sync::Notify::new());
    let maintenance_stopping = stopping.clone();
    let maintenance = tokio::spawn(async move {
        let mut interval = tokio::time::interval(Duration::from_secs(60));
        for round in 0u64.. {
            // Stop only between rounds: an aborted flush would lose its counts.
            tokio::select! {
                _ = interval.tick() => {},
                _ = maintenance_stopping.notified() => break,
            }
            if smallnext_api::user_ai::budget::purge_expired(&maintenance_database)
                .await
                .is_err()
            {
                tracing::error!("expired AI budget purge failed");
            }
            // 180 days does not need minute precision; the first round and then once an hour.
            if round % 60 == 0
                && smallnext_api::user_ai::budget::purge_unused_accounts(&maintenance_database)
                    .await
                    .is_err()
            {
                tracing::error!("unused anonymous account purge failed");
            }
            flush(maintenance_rejections.as_ref(), &maintenance_database).await;
        }
    });
    let listener = tokio::net::TcpListener::bind(address).await?;
    tracing::info!(%address, "API listening");
    let final_database = database.clone();
    let user_ai = smallnext_api::user_ai::router(user_ai, database.clone());
    axum::serve(
        listener,
        smallnext_api::router(database)
            .merge(development)
            .merge(user_ai),
    )
    .with_graceful_shutdown(shutdown())
    .await?;
    stopping.notify_one();
    // Best effort: a stuck database must not hold the shutdown.
    let _ = tokio::time::timeout(Duration::from_secs(5), async {
        let _ = maintenance.await;
        flush(rejections.as_ref(), &final_database).await;
    })
    .await;
    Ok(())
}

async fn flush(
    rejections: Option<&smallnext_api::user_ai::metrics::Rejections>,
    database: &sqlx::PgPool,
) {
    if let Some(rejections) = rejections
        && rejections.flush(database).await.is_err()
    {
        tracing::error!("AI rejection count flush failed");
    }
}

async fn shutdown() {
    #[cfg(unix)]
    {
        let mut terminate =
            tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate())
                .expect("could not install SIGTERM handler");
        tokio::select! {
            _ = tokio::signal::ctrl_c() => {},
            _ = terminate.recv() => {},
        }
    }
    #[cfg(not(unix))]
    let _ = tokio::signal::ctrl_c().await;
}
