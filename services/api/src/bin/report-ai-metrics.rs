//! Operator report over anonymous metrics, printed as JSON.
//! `report-ai-metrics FROM TO` covers [FROM, TO) UTC days.
//! `report-ai-metrics --recent MINUTES` covers the last minutes and exits 2 when a finding is urgent.
use smallnext_api::user_ai::report::{BudgetLimits, Window, report};
use std::process::ExitCode;

const USAGE: &str = "usage: report-ai-metrics FROM TO (YYYY-MM-DD, FROM before TO)
       report-ai-metrics --recent MINUTES (1 to 1440)";
const URGENT: u8 = 2;

#[tokio::main]
async fn main() -> ExitCode {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let Some(window) = window(&args) else {
        eprintln!("{USAGE}");
        return ExitCode::FAILURE;
    };
    match run(&window).await {
        Ok(json) => {
            println!("{json}");
            let urgent = json["findings"]
                .as_array()
                .is_some_and(|findings| findings.iter().any(|f| f["urgent"] == true));
            if urgent && matches!(window, Window::Recent { .. }) {
                ExitCode::from(URGENT)
            } else {
                ExitCode::SUCCESS
            }
        }
        Err(_) => {
            // Database errors can contain connection details; keep host logs value-free.
            eprintln!("AI metrics report failed");
            ExitCode::FAILURE
        }
    }
}

fn window(args: &[String]) -> Option<Window> {
    let [first, second] = args else {
        return None;
    };
    if first == "--recent" {
        let minutes = second.parse().ok().filter(|m| (1..=1440).contains(m))?;
        return Some(Window::Recent { minutes });
    }
    let date = |v: &str| {
        v.len() == 10
            && v.bytes().enumerate().all(|(i, b)| {
                matches!(i, 4 | 7) == (b == b'-') && (b == b'-' || b.is_ascii_digit())
            })
    };
    (date(first) && date(second) && first < second).then(|| Window::Days {
        from: first.clone(),
        to: second.clone(),
    })
}

/// An unset or empty limit is unknown; an invalid one must not silently disable its check.
fn limit(name: &str) -> Result<Option<i64>, std::num::ParseIntError> {
    match std::env::var(name) {
        Ok(value) if !value.trim().is_empty() => value.parse().map(Some),
        _ => Ok(None),
    }
}

async fn run(window: &Window) -> Result<serde_json::Value, Box<dyn std::error::Error>> {
    let limits = BudgetLimits {
        month: limit("AI_BUDGET_MICRO_USD")?,
        day: limit("AI_DAILY_BUDGET_MICRO_USD")?,
    };
    let pool = sqlx::postgres::PgPoolOptions::new()
        .max_connections(1)
        .connect(&std::env::var("DATABASE_URL")?)
        .await?;
    Ok(report(&pool, window, limits).await?)
}
