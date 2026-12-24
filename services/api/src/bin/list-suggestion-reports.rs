//! Operator list: prints every kept report of an AI suggestion as a JSON array, newest first.
#[tokio::main]
async fn main() -> std::process::ExitCode {
    match list().await {
        Ok(json) => {
            println!("{json}");
            std::process::ExitCode::SUCCESS
        }
        Err(_) => {
            // Database errors can contain connection details; keep host logs value-free.
            eprintln!("suggestion report list failed");
            std::process::ExitCode::FAILURE
        }
    }
}

async fn list() -> Result<String, Box<dyn std::error::Error>> {
    let pool = sqlx::postgres::PgPoolOptions::new()
        .max_connections(1)
        .connect(&std::env::var("DATABASE_URL")?)
        .await?;
    Ok(smallnext_api::user_ai::reports::list(&pool).await?)
}
