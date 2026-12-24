//! Operator report over the anonymous metrics: where the time went, what failed, what to change.
use super::metrics::REJECTION_BUCKET_SECONDS;
use serde_json::{Value, json};
use sqlx::PgPool;

/// Every finding threshold. docs/PRODUCTION.md explains the matching operator actions.
mod threshold {
    /// Ratios and percentiles need this many requests.
    pub const MIN_SAMPLES: i64 = 5;
    /// No single request can cause a finding, even in a small sample.
    pub const MIN_EVENTS: i64 = 2;
    pub const FAILURE_SHARE: f64 = 0.10;
    pub const CHECK_REFUSED_SHARE: f64 = 0.30;
    pub const CANCELLED_SHARE: f64 = 0.20;
    /// #47 accepts a p90 of 30 seconds from tap to screen for a normal answer.
    pub const TOTAL_MS: i64 = 30_000;
    pub const QUEUE_MS: i64 = 2_000;
    pub const AUTH_MS: i64 = 2_000;
    pub const RESERVE_MS: i64 = 1_000;
    pub const BUDGET_SHARE: f64 = 0.80;
    /// Rejected identities in one five-minute bucket.
    pub const AUTH_BURST: i64 = 20;
}

pub enum Window {
    /// `[from, to)` UTC days as `YYYY-MM-DD`.
    Days { from: String, to: String },
    /// The last minutes until now.
    Recent { minutes: u32 },
}

/// Configured ceilings in micro-USD. None when the operator did not set them.
#[derive(Clone, Copy, Default)]
pub struct BudgetLimits {
    pub month: Option<i64>,
    pub day: Option<i64>,
}

const STAGES: [&str; 6] = ["auth", "queue", "reserve", "generate", "check", "other"];

/// `r` holds the requests and `x` the rejections of the window.
/// A recent window also takes requests that started earlier and finished inside it, and starts
/// rejections one flush (60 s) earlier at a bucket boundary. Consecutive runs then miss nothing;
/// a rejection near the boundary can appear in both.
macro_rules! windowed {
    ($select:expr) => {
        concat!(
            "WITH b AS (
                SELECT $1::text::timestamptz AS lo, $2::text::timestamptz AS hi,
                    to_timestamp(floor((extract(epoch FROM $1::text::timestamptz)
                        - CASE WHEN $3 THEN 60 ELSE 0 END) / $4) * $4) AS rejected_lo
            ), r AS (
                SELECT m.*,
                    -- Settlement and the delay before the response body runs.
                    CASE WHEN auth_ms IS NOT NULL THEN GREATEST(0, elapsed_ms - auth_ms
                        - COALESCE(queue_ms, 0) - COALESCE(reserve_ms, 0)
                        - COALESCE(generate_ms, 0) - COALESCE(check_ms, 0)) END AS other_ms
                FROM ai_request_metrics m, b
                WHERE started_at < hi AND (started_at >= lo OR ($3
                    AND started_at >= lo - INTERVAL '10 minutes'
                    AND started_at + elapsed_ms * INTERVAL '1 millisecond' >= lo))
            ), x AS (
                SELECT j.* FROM ai_rejections j, b
                WHERE bucket_start >= rejected_lo AND bucket_start < hi
            ), u AS (
                SELECT d.* FROM ai_daily_usage d, b
                WHERE day >= (lo AT TIME ZONE 'UTC')::date
                    AND day < hi AT TIME ZONE 'UTC'
            ), s AS (
                SELECT outcome, stage, ms FROM r CROSS JOIN LATERAL (VALUES
                    ('auth', auth_ms), ('queue', queue_ms), ('reserve', reserve_ms),
                    ('generate', generate_ms), ('check', check_ms), ('other', other_ms)
                ) v(stage, ms) WHERE ms IS NOT NULL
            ), t AS (
                SELECT role, part, n FROM r CROSS JOIN LATERAL (VALUES
                    ('generate', 'input', generate_input_tokens),
                    ('generate', 'output', generate_output_tokens),
                    ('generate', 'thinking', generate_thinking_tokens),
                    ('check', 'input', check_input_tokens),
                    ('check', 'output', check_output_tokens),
                    ('check', 'thinking', check_thinking_tokens)
                ) v(role, part, n) WHERE n IS NOT NULL
            ) ",
            $select
        )
    };
}

const REPORT: &str = windowed!(
    "SELECT jsonb_build_object(
        'requests', (SELECT count(*) FROM r),
        'outcomes', (SELECT COALESCE(jsonb_object_agg(outcome, n), '{}')
            FROM (SELECT outcome, count(*) AS n FROM r GROUP BY outcome) o),
        'latency_ms', (SELECT jsonb_build_object('samples', count(elapsed_ms),
            'p50', percentile_disc(0.5) WITHIN GROUP (ORDER BY elapsed_ms),
            'p95', percentile_disc(0.95) WITHIN GROUP (ORDER BY elapsed_ms),
            'p99', percentile_disc(0.99) WITHIN GROUP (ORDER BY elapsed_ms))
            FROM r WHERE outcome <> 'cancelled' AND elapsed_ms IS NOT NULL),
        'stages_ms', (SELECT COALESCE(jsonb_object_agg(stage, value), '{}')
            FROM (SELECT stage, jsonb_build_object('samples', count(*),
                'p50', percentile_disc(0.5) WITHIN GROUP (ORDER BY ms),
                'p95', percentile_disc(0.95) WITHIN GROUP (ORDER BY ms),
                'max', max(ms)) AS value FROM s GROUP BY stage) p),
        'failures', (SELECT COALESCE(jsonb_object_agg(role, reasons), '{}')
            FROM (SELECT role, jsonb_object_agg(failure, n) AS reasons
                FROM (SELECT COALESCE(failed_role, 'none') AS role, failure, count(*) AS n
                    FROM r WHERE failure IS NOT NULL GROUP BY 1, 2) f GROUP BY role) g),
        'tokens', (SELECT COALESCE(jsonb_object_agg(role, parts), '{}')
            FROM (SELECT role, jsonb_object_agg(part, value) AS parts
                FROM (SELECT role, part, jsonb_build_object('samples', count(*),
                    'p50', percentile_disc(0.5) WITHIN GROUP (ORDER BY n),
                    'p95', percentile_disc(0.95) WITHIN GROUP (ORDER BY n),
                    'max', max(n)) AS value FROM t GROUP BY role, part) k GROUP BY role) g),
        'cancelled', (SELECT jsonb_build_object('count', count(*),
            'elapsed_ms_p50', percentile_disc(0.5) WITHIN GROUP (ORDER BY elapsed_ms),
            'running_role', jsonb_build_object(
                'generate', count(*) FILTER (WHERE failed_role = 'generate'),
                'check', count(*) FILTER (WHERE failed_role = 'check'),
                'none', count(*) FILTER (WHERE failed_role IS NULL)))
            FROM r WHERE outcome = 'cancelled'),
        'rejections', (SELECT COALESCE(jsonb_object_agg(reason, n), '{}')
            FROM (SELECT reason, sum(count) AS n FROM x GROUP BY reason) j),
        'rejections_from', (SELECT to_char(rejected_lo AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') FROM b),
        'cost_micro_usd', (SELECT jsonb_build_object('settled_requests', count(cost_micro_usd),
            'total', COALESCE(sum(cost_micro_usd), 0), 'per_request', round(avg(cost_micro_usd)))
            FROM r),
        'users', (SELECT jsonb_build_object('distinct', count(DISTINCT user_hash),
            'limited_requests', COALESCE(sum(limited), 0)) FROM u),
        'daily_users', (SELECT COALESCE(jsonb_object_agg(day, n), '{}')
            FROM (SELECT day::text AS day, count(*) AS n FROM u GROUP BY day) d)
    )::text"
);

/// Counts the findings need beyond the report. Slow-request counts keep one outlier silent.
const EVIDENCE: &str = windowed!(
    "SELECT jsonb_build_object(
        'accepted', (SELECT jsonb_build_object('samples', count(elapsed_ms),
            'p95', percentile_disc(0.95) WITHIN GROUP (ORDER BY elapsed_ms),
            'slow', count(*) FILTER (WHERE elapsed_ms > $5)) FROM r WHERE outcome = 'accepted'),
        'accepted_stages', (SELECT COALESCE(jsonb_object_agg(stage, p95), '{}')
            FROM (SELECT stage, percentile_disc(0.95) WITHIN GROUP (ORDER BY ms) AS p95
                FROM s WHERE outcome = 'accepted' GROUP BY stage) p),
        'slow_queue', (SELECT count(*) FROM r WHERE queue_ms > $6),
        'slow_auth', (SELECT count(*) FROM r WHERE auth_ms > $7),
        'slow_reserve', (SELECT count(*) FROM r WHERE reserve_ms > $8),
        -- `failure` keeps the first cause, so it can hide a failed settlement. Only that leaves
        -- a 'failed' request without a cost; an elapsed deadline is 'timed_out'.
        'unsettled', (SELECT count(*) FROM r WHERE outcome = 'failed' AND cost_micro_usd IS NULL),
        'auth_burst', (SELECT COALESCE(max(n), 0) FROM (SELECT sum(count) AS n FROM x
            WHERE reason IN ('auth_invalid', 'auth_forbidden') GROUP BY bucket_start) a)
    )::text"
);

/// The budget row is the current UTC month and day, whatever window the report covers.
const BUDGET: &str = "SELECT jsonb_build_object(
        'month_used_micro_usd', COALESCE(max(charged_micro_usd) FILTER (WHERE month = this_month), 0),
        'day_used_micro_usd', COALESCE(max(day_charged_micro_usd) FILTER (WHERE day = today), 0),
        'blocked', COALESCE(bool_or(blocked) FILTER (WHERE month = this_month), FALSE),
        'includes_in_flight_reservations', TRUE,
        'in_flight_requests', (SELECT count(*) FROM ai_request_metrics
            WHERE outcome = 'started' AND started_at >= CURRENT_TIMESTAMP - INTERVAL '5 minutes')
    )::text
    FROM ai_budget, (SELECT to_char(n, 'YYYY-MM') AS this_month, to_char(n, 'YYYY-MM-DD') AS today
        FROM (SELECT CURRENT_TIMESTAMP AT TIME ZONE 'UTC' AS n) c) now";

/// Aggregates one window as JSON. Percentiles are observed values.
pub async fn report(
    pool: &PgPool,
    window: &Window,
    limits: BudgetLimits,
) -> Result<Value, sqlx::Error> {
    let (from, to, recent) = match window {
        Window::Days { from, to } => (from.clone(), to.clone(), false),
        Window::Recent { minutes } => {
            let (from, to) = sqlx::query_as(
                "SELECT to_char(n - $1 * INTERVAL '1 minute', f), to_char(n, f)
                 FROM (SELECT CURRENT_TIMESTAMP AT TIME ZONE 'UTC' AS n, 'YYYY-MM-DD\"T\"HH24:MI:SS.US\"Z\"' AS f) c",
            )
            .bind(i64::from(*minutes))
            .fetch_one(pool)
            .await?;
            (from, to, true)
        }
    };
    let bound = |day: &str| {
        if recent {
            day.to_owned()
        } else {
            format!("{day}T00:00:00Z")
        }
    };
    let (lo, hi) = (bound(&from), bound(&to));
    let mut report = parse(
        sqlx::query_scalar(REPORT)
            .bind(&lo)
            .bind(&hi)
            .bind(recent)
            .bind(REJECTION_BUCKET_SECONDS)
            .fetch_one(pool)
            .await?,
    )?;
    let evidence = parse(
        sqlx::query_scalar(EVIDENCE)
            .bind(&lo)
            .bind(&hi)
            .bind(recent)
            .bind(REJECTION_BUCKET_SECONDS)
            .bind(threshold::TOTAL_MS)
            .bind(threshold::QUEUE_MS)
            .bind(threshold::AUTH_MS)
            .bind(threshold::RESERVE_MS)
            .fetch_one(pool)
            .await?,
    )?;
    let mut budget = parse(sqlx::query_scalar(BUDGET).fetch_one(pool).await?)?;
    budget["month_limit_micro_usd"] = json!(limits.month);
    budget["day_limit_micro_usd"] = json!(limits.day);
    report["from"] = json!(from);
    report["to"] = json!(to);
    report["budget"] = budget;
    report["findings"] = json!(findings(&report, &evidence));
    Ok(report)
}

fn parse(text: String) -> Result<Value, sqlx::Error> {
    serde_json::from_str(&text).map_err(|error| sqlx::Error::Decode(error.into()))
}

fn number(value: &Value, pointer: &str) -> i64 {
    value.pointer(pointer).and_then(Value::as_i64).unwrap_or(0)
}

fn rejected(report: &Value, reasons: &[&str]) -> i64 {
    reasons
        .iter()
        .map(|reason| number(report, &format!("/rejections/{reason}")))
        .sum()
}

/// Conditions to tune over time. Every other finding is broken now or about to stop service.
const NOT_URGENT: [&str; 6] = [
    "slow_total",
    "check_refused",
    "cancelled",
    "input_too_large",
    "invalid_output",
    "model_refused",
];

fn finding(code: &str, evidence: Value, threshold: Value, action: &str) -> Value {
    json!({"code": code, "urgent": !NOT_URGENT.contains(&code), "evidence": evidence, "threshold": threshold, "action": action})
}

/// Every problem the numbers support, each with the one change to try first.
fn findings(report: &Value, evidence: &Value) -> Vec<Value> {
    use threshold::*;
    let mut found = Vec::new();
    let cancelled = number(report, "/outcomes/cancelled");
    let finished = number(report, "/requests") - number(report, "/outcomes/started");
    let answered = finished - cancelled;
    let failed = |reasons: &[&str]| -> i64 {
        ["generate", "check", "none"]
            .iter()
            .flat_map(|role| {
                reasons
                    .iter()
                    .map(move |reason| format!("/failures/{role}/{reason}"))
            })
            .map(|pointer| number(report, &pointer))
            .sum()
    };
    let enough = |count: i64, samples: i64, share: f64| {
        samples >= MIN_SAMPLES && count >= MIN_EVENTS && count as f64 >= share * samples as f64
    };
    let share_threshold =
        |share: f64| json!({"share": share, "min_samples": MIN_SAMPLES, "min_events": MIN_EVENTS});
    for (code, reasons, action) in [
        (
            "output_limit",
            &["output_limit"][..],
            "AI_MAX_OUTPUT_TOKENS를 올리거나 추론 강도(effort)를 낮추십시오.",
        ),
        (
            "provider_timeout",
            &["timeout"],
            "추론 강도(effort)나 출력량을 줄이십시오. 호출 1회 제한은 100초, 두 호출 전체 제한은 120초입니다.",
        ),
        (
            "provider_rate_limited",
            &["rate_limited"],
            "Anthropic Console에서 사용 등급과 속도 한도를 올리십시오.",
        ),
        (
            "provider_overloaded",
            &["overloaded"],
            "Anthropic 상태 페이지를 확인하고 회복될 때까지 새 사용자 초대를 멈추십시오.",
        ),
        (
            "provider_errors",
            &[
                "provider_rejected",
                "provider_error",
                "connection",
                "invalid_response",
            ],
            "provider_rejected면 API 키·잔액·요청 형식을, 그 밖이면 제공사 상태와 서버 네트워크를 확인하십시오.",
        ),
        (
            "input_too_large",
            &["input_too_large"],
            "보낼 입력이 100,000 토큰 상한을 넘을 수 있어 호출하지 않았습니다. generate면 앱이 보내는 자료를, check면 생성 답의 길이를 줄이십시오.",
        ),
        (
            "invalid_output",
            &["invalid_proposal", "invalid_check"],
            "invalid_ai_decision 로그의 역할과 항목을 보고 그 역할의 지침이나 schema를 고치십시오.",
        ),
        (
            "model_refused",
            &["refusal"],
            "모델이 안전 정책으로 답을 거절했습니다. failures에서 역할을 보고 그 역할의 지침을 확인하십시오.",
        ),
    ] {
        let count = failed(reasons);
        if enough(count, answered, FAILURE_SHARE) {
            let by_reason: serde_json::Map<_, _> = reasons
                .iter()
                .map(|reason| ((*reason).to_owned(), json!(failed(&[reason]))))
                .collect();
            found.push(finding(
                code,
                json!({"failures": by_reason, "requests": answered}),
                share_threshold(FAILURE_SHARE),
                action,
            ));
        }
    }

    let slow_threshold =
        |ms: i64| json!({"p95_ms": ms, "min_samples": MIN_SAMPLES, "min_events": MIN_EVENTS});
    let slow = |p95: i64, samples: i64, count: i64, limit: i64| {
        samples >= MIN_SAMPLES && count >= MIN_EVENTS && p95 > limit
    };
    let (samples, p95, count) = (
        number(evidence, "/accepted/samples"),
        number(evidence, "/accepted/p95"),
        number(evidence, "/accepted/slow"),
    );
    if slow(p95, samples, count, TOTAL_MS) {
        let stage_p95 = |stage: &&str| number(evidence, &format!("/accepted_stages/{stage}"));
        let slowest = STAGES.iter().copied().max_by_key(|s| stage_p95(s));
        let action = match slowest {
            Some("auth") => {
                "가장 느린 단계는 auth입니다. Supabase 상태와 서버까지의 지역 거리를 확인하십시오."
            }
            Some("queue") => {
                "가장 느린 단계는 queue입니다. admission.rs의 MAX_ACTIVE를 올리십시오. DB 연결 수도 함께 늘어나므로 DB의 연결 한도를 먼저 확인하십시오."
            }
            Some("reserve") => {
                "가장 느린 단계는 reserve입니다. DB 상태와 연결 수, 지역 거리를 확인하십시오."
            }
            Some("check") => {
                "가장 느린 단계는 check입니다. 검사의 추론 강도(effort)와 출력 토큰을 줄이십시오."
            }
            Some("generate") => {
                "가장 느린 단계는 generate입니다. 생성의 추론 강도(effort)와 출력 토큰을 줄이십시오."
            }
            _ => "가장 느린 단계는 other(정산)입니다. DB 상태와 연결 수를 확인하십시오.",
        };
        found.push(finding(
            "slow_total",
            json!({"accepted": samples, "p95_ms": p95, "slow_requests": count,
                "slowest_stage": slowest, "stage_p95_ms": evidence["accepted_stages"]}),
            slow_threshold(TOTAL_MS),
            action,
        ));
    }
    for (code, stage, limit, slow_key, reasons, action) in [
        (
            "capacity",
            "queue",
            QUEUE_MS,
            "/slow_queue",
            &["capacity"][..],
            "admission.rs의 MAX_ACTIVE를 올리십시오. DB 연결 수도 함께 늘어나므로 DB의 연결 한도를 먼저 확인하십시오.",
        ),
        (
            "slow_auth",
            "auth",
            AUTH_MS,
            "/slow_auth",
            &["auth_unavailable", "auth_timeout"],
            "Supabase Auth 상태와 서버와 Supabase의 지역 거리를 확인하십시오.",
        ),
        (
            "slow_database",
            "reserve",
            RESERVE_MS,
            "/slow_reserve",
            &["database_unavailable"],
            "DB 상태와 연결 수, 서버와 DB의 지역 거리를 확인하십시오.",
        ),
    ] {
        let samples = number(report, &format!("/stages_ms/{stage}/samples"));
        let p95 = number(report, &format!("/stages_ms/{stage}/p95"));
        let count = number(evidence, slow_key);
        let rejections = rejected(report, reasons);
        // An unsettled request already ran, so it is not a rejection, but the database failed it.
        let unsettled = if stage == "reserve" {
            number(evidence, "/unsettled")
        } else {
            0
        };
        if slow(p95, samples, count, limit) || rejections + unsettled >= MIN_EVENTS {
            let mut threshold = slow_threshold(limit);
            threshold["rejections"] = json!(MIN_EVENTS);
            let mut evidence = json!({"samples": samples, "p95_ms": p95,
                "slow_requests": count, "rejections": rejections});
            if stage == "reserve" {
                evidence["settlement_failed"] = json!(unsettled);
            }
            found.push(finding(code, evidence, threshold, action));
        }
    }

    let refused = failed(&["check_rejected", "check_uncertain"]);
    let checked = refused + number(report, "/outcomes/accepted");
    if enough(refused, checked, CHECK_REFUSED_SHARE) {
        found.push(finding(
            "check_refused",
            json!({"check_rejected": failed(&["check_rejected"]),
                "check_uncertain": failed(&["check_uncertain"]), "checked": checked}),
            share_threshold(CHECK_REFUSED_SHARE),
            "생성 지침을 고치십시오. 거부된 요청도 두 호출의 비용을 씁니다.",
        ));
    }
    if enough(cancelled, finished, CANCELLED_SHARE) {
        found.push(finding(
            "cancelled",
            json!({"cancelled": cancelled, "requests": finished,
                "elapsed_ms_p50": report["cancelled"]["elapsed_ms_p50"]}),
            share_threshold(CANCELLED_SHARE),
            "취소까지 걸린 시간과 그때 실행 중이던 단계를 보고 그 단계를 줄이십시오.",
        ));
    }

    for (code, used, limit, reason, action) in [
        (
            "budget_month",
            "month_used_micro_usd",
            "month_limit_micro_usd",
            "budget_month",
            "요청당 비용과 사용량을 먼저 확인하고, 월 상한은 소유자가 승인한 뒤 올리십시오.",
        ),
        (
            "budget_day",
            "day_used_micro_usd",
            "day_limit_micro_usd",
            "budget_day",
            "요청당 비용과 사용량을 먼저 확인하고, 하루 상한은 소유자가 승인한 뒤 올리십시오.",
        ),
    ] {
        let budget = &report["budget"];
        let spent = number(&budget[used], "");
        let near = budget[limit]
            .as_i64()
            .is_some_and(|limit| spent as f64 >= BUDGET_SHARE * limit as f64);
        let rejections = rejected(report, &[reason]);
        if near || rejections >= MIN_EVENTS {
            found.push(finding(
                code,
                json!({"used_micro_usd": spent, "limit_micro_usd": budget[limit],
                    "in_flight_requests": budget["in_flight_requests"], "rejections": rejections}),
                json!({"share": BUDGET_SHARE, "rejections": MIN_EVENTS}),
                action,
            ));
        }
    }
    let blocked = rejected(report, &["budget_blocked"]);
    if report["budget"]["blocked"] == true || blocked >= MIN_EVENTS {
        found.push(finding(
            "budget_blocked",
            json!({"blocked_now": report["budget"]["blocked"], "rejections": blocked,
                "model_mismatch": failed(&["model_mismatch"]), "usage_overrun": failed(&["usage_overrun"])}),
            json!({"blocked_now": true, "rejections": MIN_EVENTS}),
            "제공사의 실제 모델과 토큰 상한을 확인하십시오. 이 달의 차단은 자동으로 풀리지 않습니다.",
        ));
    }
    let burst = number(evidence, "/auth_burst");
    if burst >= AUTH_BURST {
        found.push(finding(
            "auth_burst",
            json!({"max_in_five_minutes": burst,
                "auth_invalid": rejected(report, &["auth_invalid"]),
                "auth_forbidden": rejected(report, &["auth_forbidden"])}),
            json!({"max_in_five_minutes": AUTH_BURST}),
            "auth_forbidden이 많으면 허용 UID 목록을, auth_invalid가 많으면 앱 버전과 공격 여부를 확인하십시오.",
        ));
    }
    found
}
