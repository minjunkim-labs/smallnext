use super::metrics::Rejection;
use axum::http::StatusCode;
use sqlx::{PgConnection, PgPool, Postgres, Transaction};

pub(super) struct Reservation {
    // A transaction-scoped advisory lock disappears on connection loss/rollback.
    // No per-request identity is written to PostgreSQL.
    active: Transaction<'static, Postgres>,
    month: String,
    day: String,
    amount: i64,
    pub(super) metric: i64,
}

#[derive(Clone, Copy)]
pub(super) struct Limits {
    pub month: i64,
    pub day: i64,
    pub user_requests: i64,
}

pub(super) async fn reserve(
    pool: &PgPool,
    uid: &str,
    user_hash: &[u8],
    kind: &str,
    amount: i64,
    limits: Limits,
) -> Result<Reservation, Rejection> {
    let mut active = pool
        .begin()
        .await
        .map_err(|_| Rejection::DatabaseUnavailable)?;
    // One active request per user: other goals or kinds cannot take the shared slots.
    let identity = serde_json::to_string(&("user", uid)).map_err(|_| Rejection::InvalidRequest)?;
    let locked: bool = sqlx::query_scalar(
        "SELECT pg_try_advisory_xact_lock(hashtextextended(current_schema() || ':' || $1, 0))",
    )
    .bind(identity)
    .fetch_one(&mut *active)
    .await
    .map_err(|_| Rejection::DatabaseUnavailable)?;
    if !locked {
        tracing::warn!("AI request rejected: duplicate active request");
        return Err(Rejection::Duplicate);
    }
    match charge_reservation(pool, user_hash, kind, amount, limits).await {
        Ok((month, day, metric)) => Ok(Reservation {
            active,
            month,
            day,
            amount,
            metric,
        }),
        Err(reason) => {
            release(active).await;
            Err(reason)
        }
    }
}

/// Ends the advisory-lock transaction before the response completes. Drop only queues
/// its ROLLBACK until the pooled connection is used again, so the same user's next
/// request could still find the lock held.
async fn release(active: Transaction<'static, Postgres>) {
    if active.rollback().await.is_err() {
        // Drop queues another ROLLBACK; the pool's ping sends it or closes a broken connection.
        tracing::warn!("AI request lock release failed");
    }
}

enum Charged {
    Reserved(String, String, i64),
    UserLimited(String),
}

async fn charge_reservation(
    pool: &PgPool,
    user_hash: &[u8],
    kind: &str,
    amount: i64,
    limits: Limits,
) -> Result<(String, String, i64), Rejection> {
    let mut transaction = pool
        .begin()
        .await
        .map_err(|_| Rejection::DatabaseUnavailable)?;
    let day = match charge(&mut transaction, user_hash, kind, amount, limits).await {
        Ok(Charged::Reserved(month, day, metric)) => {
            transaction
                .commit()
                .await
                .map_err(|_| Rejection::DatabaseUnavailable)?;
            return Ok((month, day, metric));
        }
        Ok(Charged::UserLimited(day)) => day,
        Err(reason) => {
            // Drop would only queue the ROLLBACK and keep the budget row locked.
            let _ = transaction.rollback().await;
            return Err(reason);
        }
    };
    // Release the budget row lock before recording the block outside the reservation.
    let _ = transaction.rollback().await;
    let recorded = sqlx::query(
        "INSERT INTO ai_daily_usage(day, user_hash, limited) VALUES($1::date, $2, 1) ON CONFLICT(day, user_hash) DO UPDATE SET limited=ai_daily_usage.limited+1",
    )
    .bind(&day)
    .bind(user_hash)
    .execute(pool)
    .await;
    if recorded.is_err() {
        tracing::error!("AI request limit count failed");
    }
    tracing::warn!("AI request rejected: user daily limit");
    Err(Rejection::UserDailyLimit)
}

async fn charge(
    transaction: &mut PgConnection,
    user_hash: &[u8],
    kind: &str,
    amount: i64,
    limits: Limits,
) -> Result<Charged, Rejection> {
    let (month, day): (String, String) = sqlx::query_as(
        "SELECT to_char(t, 'YYYY-MM'), to_char(t, 'YYYY-MM-DD') FROM (SELECT CURRENT_TIMESTAMP AT TIME ZONE 'UTC' AS t) now",
    )
    .fetch_one(&mut *transaction)
    .await
    .map_err(|_| Rejection::DatabaseUnavailable)?;
    sqlx::query("INSERT INTO ai_budget(singleton, month, charged_micro_usd) VALUES(TRUE, $1, 0) ON CONFLICT DO NOTHING")
        .bind(&month).execute(&mut *transaction).await.map_err(|_| Rejection::DatabaseUnavailable)?;
    let (previous, mut charged, mut blocked, previous_day, mut day_charged): (
        String,
        i64,
        bool,
        String,
        i64,
    ) = sqlx::query_as(
        "SELECT month, charged_micro_usd, blocked, day, day_charged_micro_usd FROM ai_budget WHERE singleton FOR UPDATE",
    )
    .fetch_one(&mut *transaction)
    .await
    .map_err(|_| Rejection::DatabaseUnavailable)?;
    if previous > month || previous_day > day {
        return Err(Rejection::DatabaseUnavailable);
    }
    if previous != month {
        charged = 0;
        blocked = false;
    }
    if previous_day != day {
        day_charged = 0;
    }
    // The daily cap counts settled spend plus in-flight reservations, so it stops new work only.
    if blocked || day_charged >= limits.day {
        tracing::warn!("AI request rejected: budget limit");
        return Err(if blocked {
            Rejection::BudgetBlocked
        } else {
            Rejection::BudgetDay
        });
    }
    let total = charged
        .checked_add(amount)
        .filter(|n| amount > 0 && *n <= limits.month)
        .ok_or(Rejection::BudgetMonth)
        .inspect_err(|_| tracing::warn!("AI request rejected: budget limit"))?;
    let counted: Option<i32> = sqlx::query_scalar(
        "INSERT INTO ai_daily_usage(day, user_hash, requests) VALUES($1::date, $2, 1) ON CONFLICT(day, user_hash) DO UPDATE SET requests=ai_daily_usage.requests+1 WHERE ai_daily_usage.requests < $3 RETURNING requests",
    )
    .bind(&day)
    .bind(user_hash)
    .bind(limits.user_requests)
    .fetch_optional(&mut *transaction)
    .await
    .map_err(|_| Rejection::DatabaseUnavailable)?;
    if counted.is_none() {
        return Ok(Charged::UserLimited(day));
    }
    let metric: i64 =
        sqlx::query_scalar("INSERT INTO ai_request_metrics(kind) VALUES($1) RETURNING id")
            .bind(kind)
            .fetch_one(&mut *transaction)
            .await
            .map_err(|_| Rejection::DatabaseUnavailable)?;
    sqlx::query(
        "UPDATE ai_budget SET month=$1, charged_micro_usd=$2, blocked=FALSE, day=$3, day_charged_micro_usd=$4 WHERE singleton",
    )
    .bind(&month)
    .bind(total)
    .bind(&day)
    .bind(day_charged + amount)
    .execute(&mut *transaction)
    .await
    .map_err(|_| Rejection::DatabaseUnavailable)?;
    Ok(Charged::Reserved(month, day, metric))
}

impl Reservation {
    pub(super) async fn release(self) {
        release(self.active).await;
    }

    pub(super) async fn settle(
        self,
        pool: &PgPool,
        actual: i64,
        overrun: bool,
        limit: i64,
    ) -> Result<(), StatusCode> {
        let charged = self.charge(pool, actual, overrun, limit).await;
        self.release().await;
        charged
    }

    async fn charge(
        &self,
        pool: &PgPool,
        actual: i64,
        overrun: bool,
        limit: i64,
    ) -> Result<(), StatusCode> {
        if actual < 0 || actual > self.amount {
            return Err(StatusCode::SERVICE_UNAVAILABLE);
        }
        if overrun {
            // A violated or unconfirmed ceiling exhausts the budget; never refund it.
            sqlx::query("UPDATE ai_budget SET charged_micro_usd=GREATEST(charged_micro_usd,$1), blocked=TRUE WHERE singleton AND month=$2")
                .bind(limit).bind(&self.month).execute(pool).await.map_err(|_| StatusCode::SERVICE_UNAVAILABLE)?;
        } else {
            sqlx::query("UPDATE ai_budget SET charged_micro_usd=charged_micro_usd-$1, day_charged_micro_usd=CASE WHEN day=$3 THEN day_charged_micro_usd-$1 ELSE day_charged_micro_usd END WHERE singleton AND month=$2 AND NOT blocked")
                .bind(self.amount-actual).bind(&self.month).bind(&self.day).execute(pool).await.map_err(|_| StatusCode::SERVICE_UNAVAILABLE)?;
        }
        Ok(())
    }
}

/// Required also while the feature is OFF. Deployment must run this when the API is stopped.
/// Also expires daily usage after 30 days and request metrics and rejection counts after 90 days.
pub async fn purge_expired(pool: &PgPool) -> Result<(), sqlx::Error> {
    sqlx::query("DELETE FROM ai_budget WHERE month < to_char(CURRENT_TIMESTAMP AT TIME ZONE 'UTC', 'YYYY-MM')")
        .execute(pool).await?;
    sqlx::query(
        "DELETE FROM ai_daily_usage WHERE day < (CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date - 30",
    )
    .execute(pool)
    .await?;
    sqlx::query(
        "DELETE FROM ai_request_metrics WHERE started_at < CURRENT_TIMESTAMP - INTERVAL '90 days'",
    )
    .execute(pool)
    .await?;
    sqlx::query(
        "DELETE FROM ai_rejections WHERE bucket_start < CURRENT_TIMESTAMP - INTERVAL '90 days'",
    )
    .execute(pool)
    .await?;
    super::reports::purge_expired(pool).await
}

/// Deletes anonymous accounts unused for 180 days, at most 1,000 per call in batches of 100.
/// Separate from `purge_expired`: a failure here must not stop startup or the other purges.
/// Returns 0 on ordinary PostgreSQL without the managed Auth tables.
pub async fn purge_unused_accounts(pool: &PgPool) -> Result<i64, sqlx::Error> {
    let mut total = 0;
    for _ in 0..10 {
        let deleted: i64 = sqlx::query_scalar("SELECT smallnext_purge_unused_anonymous_users()")
            .fetch_one(pool)
            .await?;
        if deleted == 0 {
            break;
        }
        total += deleted;
    }
    Ok(total)
}
