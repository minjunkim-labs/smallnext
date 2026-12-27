//! Anonymous operating metrics for the open beta (#238). No UID, goal, response or token.
//! Every stored string is a fixed name from an enum in this file or the request contract.
use super::provider::Usage;
use crate::suggestion::Role;
use axum::http::StatusCode;
use hmac::{Hmac, KeyInit, Mac};
use sqlx::PgPool;
use std::{
    collections::BTreeMap,
    future::Future,
    sync::{Arc, Mutex, MutexGuard, PoisonError},
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};

pub(super) fn user_hash(key: &[u8], uid: &str) -> [u8; 32] {
    let mut mac = Hmac::<sha2::Sha256>::new_from_slice(key).expect("HMAC accepts any key length");
    mac.update(uid.as_bytes());
    mac.finalize().into_bytes().into()
}

/// Metrics must never fail a request, so a poisoned lock is still usable.
fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

fn millis(duration: Duration) -> i64 {
    i64::try_from(duration.as_millis()).unwrap_or(i64::MAX)
}

#[derive(Clone, Copy)]
pub(super) enum Stage {
    Auth,
    Queue,
    Reserve,
    Generate,
    Check,
}

impl From<Role> for Stage {
    fn from(role: Role) -> Self {
        match role {
            Role::Generate => Stage::Generate,
            Role::Check => Stage::Check,
        }
    }
}

/// Why a reserved request produced no proposal. The public disposition is less specific.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum Failure {
    /// Our own input bound refused the call before it was sent.
    InputTooLarge,
    Timeout,
    Connection,
    RateLimited,
    Overloaded,
    ProviderError,
    ProviderRejected,
    OutputLimit,
    Refusal,
    ModelMismatch,
    UsageOverrun,
    InvalidResponse,
    InvalidProposal,
    InvalidCheck,
    CheckRejected,
    CheckUncertain,
    SettlementFailed,
}

impl Failure {
    pub(super) fn as_str(self) -> &'static str {
        match self {
            Failure::InputTooLarge => "input_too_large",
            Failure::Timeout => "timeout",
            Failure::Connection => "connection",
            Failure::RateLimited => "rate_limited",
            Failure::Overloaded => "overloaded",
            Failure::ProviderError => "provider_error",
            Failure::ProviderRejected => "provider_rejected",
            Failure::OutputLimit => "output_limit",
            Failure::Refusal => "refusal",
            Failure::ModelMismatch => "model_mismatch",
            Failure::UsageOverrun => "usage_overrun",
            Failure::InvalidResponse => "invalid_response",
            Failure::InvalidProposal => "invalid_proposal",
            Failure::InvalidCheck => "invalid_check",
            Failure::CheckRejected => "check_rejected",
            Failure::CheckUncertain => "check_uncertain",
            Failure::SettlementFailed => "settlement_failed",
        }
    }
}

#[derive(Clone, Copy, Default)]
struct Tokens {
    input: Option<i64>,
    output: Option<i64>,
    thinking: Option<i64>,
}

#[derive(Clone, Default)]
struct Observed {
    stages: [Option<i64>; 5],
    running: Option<(Stage, Instant)>,
    failed: Option<(Option<Role>, Failure)>,
    generate: Tokens,
    check: Tokens,
    cost: Option<i64>,
}

/// What one request has done so far. It outlives a dropped stage, so a timeout or a client
/// disconnect still shows which stage was running and for how long.
#[derive(Default)]
pub(super) struct Trace(Mutex<Observed>);

impl Trace {
    pub(super) async fn time<T>(&self, stage: Stage, future: impl Future<Output = T>) -> T {
        lock(&self.0).running = Some((stage, Instant::now()));
        let result = future.await;
        self.stop();
        result
    }

    /// Closes the running stage and returns it. A stage that ran before adds up: a request that
    /// queued checks its identity twice.
    fn stop(&self) -> Option<Stage> {
        let mut observed = lock(&self.0);
        let (stage, started) = observed.running.take()?;
        let total = &mut observed.stages[stage as usize];
        *total = Some(total.unwrap_or(0).saturating_add(millis(started.elapsed())));
        Some(stage)
    }

    pub(super) fn usage(&self, role: Role, usage: &Usage) {
        let count = |n: u64| i64::try_from(n).ok();
        let tokens = Tokens {
            input: count(usage.input_tokens),
            output: count(usage.output_tokens),
            thinking: usage.reasoning_tokens.and_then(count),
        };
        let mut observed = lock(&self.0);
        match role {
            Role::Generate => observed.generate = tokens,
            Role::Check => observed.check = tokens,
        }
    }

    /// The first failure is the cause; later ones follow from it.
    pub(super) fn fail(&self, role: Option<Role>, failure: Failure) {
        lock(&self.0).failed.get_or_insert((role, failure));
    }

    pub(super) fn time_out(&self) {
        self.fail(self.running_role(), Failure::Timeout);
    }

    /// Stops the running stage; None when no model call was running.
    fn running_role(&self) -> Option<Role> {
        match self.stop()? {
            Stage::Generate => Some(Role::Generate),
            Stage::Check => Some(Role::Check),
            Stage::Auth | Stage::Queue | Stage::Reserve => None,
        }
    }

    /// Unset when the reservation was not settled; the budget then keeps its ceiling.
    pub(super) fn settled(&self, cost: i64) {
        lock(&self.0).cost = Some(cost);
    }
}

/// The metric row of one reserved request. Dropping it before `finish` records a cancellation.
pub(super) struct Recorder {
    pool: PgPool,
    metric: i64,
    kind: String,
    started: Instant,
    pub(super) trace: Trace,
    finished: bool,
}

impl Recorder {
    pub(super) fn new(
        pool: PgPool,
        metric: i64,
        kind: String,
        started: Instant,
        trace: Trace,
    ) -> Self {
        Self {
            pool,
            metric,
            kind,
            started,
            trace,
            finished: false,
        }
    }

    pub(super) async fn finish(mut self, outcome: &str, elapsed_ms: u64) {
        let elapsed_ms = i64::try_from(elapsed_ms).unwrap_or(i64::MAX);
        // A disconnect while this UPDATE runs still reaches Drop.
        self.update(outcome, elapsed_ms, None).await;
        self.finished = true;
    }

    fn update(
        &self,
        outcome: &str,
        elapsed_ms: i64,
        running: Option<Role>,
    ) -> impl Future<Output = ()> + Send + use<> {
        let observed = lock(&self.trace.0).clone();
        let role = observed.failed.map_or(running, |(role, _)| role);
        let failure = observed.failed.map(|(_, failure)| failure.as_str());
        let [auth, queue, reserve, generate, check] = observed.stages;
        let (pool, metric, kind) = (self.pool.clone(), self.metric, self.kind.clone());
        let outcome = outcome.to_owned();
        async move {
            // Only the first writer wins: a cancellation cannot replace a recorded outcome.
            let result = sqlx::query(
                "UPDATE ai_request_metrics SET outcome=$2, elapsed_ms=$3, cost_micro_usd=$4,
                    auth_ms=$5, queue_ms=$6, reserve_ms=$7, generate_ms=$8, check_ms=$9,
                    failed_role=$10, failure=$11,
                    generate_input_tokens=$12, generate_output_tokens=$13, generate_thinking_tokens=$14,
                    check_input_tokens=$15, check_output_tokens=$16, check_thinking_tokens=$17
                 WHERE id=$1 AND outcome='started'",
            )
            .bind(metric)
            .bind(&outcome)
            .bind(elapsed_ms)
            .bind(observed.cost)
            .bind(auth)
            .bind(queue)
            .bind(reserve)
            .bind(generate)
            .bind(check)
            .bind(role.map(Role::as_str))
            .bind(failure)
            .bind(observed.generate.input)
            .bind(observed.generate.output)
            .bind(observed.generate.thinking)
            .bind(observed.check.input)
            .bind(observed.check.output)
            .bind(observed.check.thinking)
            .execute(&pool)
            .await;
            if result.is_err() {
                tracing::error!("AI request metric update failed");
            }
            tracing::info!(
                metric,
                kind,
                outcome,
                failure,
                auth_ms = auth,
                queue_ms = queue,
                reserve_ms = reserve,
                generate_ms = generate,
                check_ms = check,
                "AI request finished"
            );
        }
    }
}

impl Drop for Recorder {
    fn drop(&mut self) {
        if self.finished {
            return;
        }
        let running = self.trace.running_role();
        let elapsed_ms = millis(self.started.elapsed());
        // Best effort: Drop cannot wait, and the budget keeps the reservation either way.
        if let Ok(runtime) = tokio::runtime::Handle::try_current() {
            runtime.spawn(self.update("cancelled", elapsed_ms, running));
        }
    }
}

/// Why a request was refused before a reservation.
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub(super) enum Rejection {
    AuthInvalid,
    AuthForbidden,
    AuthUnavailable,
    AuthTimeout,
    InvalidRequest,
    Duplicate,
    Capacity,
    BudgetMonth,
    BudgetDay,
    BudgetBlocked,
    UserDailyLimit,
    DatabaseUnavailable,
}

impl Rejection {
    pub(super) fn from_auth(status: StatusCode) -> Self {
        match status {
            StatusCode::UNAUTHORIZED => Rejection::AuthInvalid,
            StatusCode::FORBIDDEN => Rejection::AuthForbidden,
            _ => Rejection::AuthUnavailable,
        }
    }

    pub(super) fn from_admission(status: StatusCode) -> Self {
        match status {
            StatusCode::CONFLICT => Rejection::Duplicate,
            _ => Rejection::Capacity,
        }
    }

    /// The unchanged public status of each reason.
    pub(super) fn status(self) -> StatusCode {
        match self {
            Rejection::AuthInvalid => StatusCode::UNAUTHORIZED,
            Rejection::AuthForbidden => StatusCode::FORBIDDEN,
            Rejection::AuthTimeout => StatusCode::GATEWAY_TIMEOUT,
            Rejection::InvalidRequest => StatusCode::BAD_REQUEST,
            Rejection::Duplicate => StatusCode::CONFLICT,
            Rejection::BudgetMonth
            | Rejection::BudgetDay
            | Rejection::BudgetBlocked
            | Rejection::UserDailyLimit => StatusCode::TOO_MANY_REQUESTS,
            Rejection::AuthUnavailable | Rejection::Capacity | Rejection::DatabaseUnavailable => {
                StatusCode::SERVICE_UNAVAILABLE
            }
        }
    }

    fn as_str(self) -> &'static str {
        match self {
            Rejection::AuthInvalid => "auth_invalid",
            Rejection::AuthForbidden => "auth_forbidden",
            Rejection::AuthUnavailable => "auth_unavailable",
            Rejection::AuthTimeout => "auth_timeout",
            Rejection::InvalidRequest => "invalid_request",
            Rejection::Duplicate => "duplicate",
            Rejection::Capacity => "capacity",
            Rejection::BudgetMonth => "budget_month",
            Rejection::BudgetDay => "budget_day",
            Rejection::BudgetBlocked => "budget_blocked",
            Rejection::UserDailyLimit => "user_daily_limit",
            Rejection::DatabaseUnavailable => "database_unavailable",
        }
    }
}

/// Five minutes is the finest window `report-ai-metrics --recent` needs.
pub(super) const REJECTION_BUCKET_SECONDS: i64 = 300;

/// Rejection counts wait in memory, so an unauthenticated request never causes a write.
#[derive(Clone, Default)]
pub struct Rejections(Arc<Mutex<BTreeMap<(i64, Rejection), i64>>>);

impl Rejections {
    pub(super) fn count(&self, reason: Rejection) {
        let now = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map_or(0, |d| i64::try_from(d.as_secs()).unwrap_or(0));
        let bucket = now - now % REJECTION_BUCKET_SECONDS;
        *lock(&self.0).entry((bucket, reason)).or_insert(0) += 1;
    }

    /// Adds the waiting counts to `ai_rejections`. A failed flush keeps them for the next one.
    pub async fn flush(&self, pool: &PgPool) -> Result<(), sqlx::Error> {
        let waiting = std::mem::take(&mut *lock(&self.0));
        if waiting.is_empty() {
            return Ok(());
        }
        let (mut buckets, mut reasons, mut counts) = (Vec::new(), Vec::new(), Vec::new());
        for ((bucket, reason), count) in &waiting {
            buckets.push(*bucket);
            reasons.push(reason.as_str());
            counts.push(*count);
        }
        let result = sqlx::query(
            "INSERT INTO ai_rejections(bucket_start, reason, count)
             SELECT to_timestamp(b), r, c FROM unnest($1::bigint[], $2::text[], $3::bigint[]) AS t(b, r, c)
             ON CONFLICT(bucket_start, reason) DO UPDATE SET count=ai_rejections.count+excluded.count",
        )
        .bind(buckets)
        .bind(reasons)
        .bind(counts)
        .execute(pool)
        .await;
        if let Err(error) = result {
            let mut current = lock(&self.0);
            for (key, count) in waiting {
                *current.entry(key).or_insert(0) += count;
            }
            return Err(error);
        }
        Ok(())
    }
}
