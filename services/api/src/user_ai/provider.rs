use super::{
    ReadError, client,
    metrics::{Failure, Trace},
    read_json, required,
};
use crate::suggestion::{self, AiInput, Disposition, Model, Proposal, Role, compact};
use serde::Serialize;
use serde_json::{Value, json};
use std::time::Duration;
use unicode_normalization::UnicodeNormalization;
use utoipa::ToSchema;

const MODEL: &str = "claude-haiku-5-5";
// Short-prompt price tier, official pricing checked 2026-12-23. Reverify before API activation.
// This is the input ceiling we reserve and send, not the model's 1M context window. Longer
// prompts cost five times more, so `call` refuses them and an observed one blocks the month.
const PRICE_TIER_INPUT_TOKENS: u64 = 100_000;
const INPUT_RATE_FLOOR: u64 = 100_000;
const OUTPUT_RATE_FLOOR: u64 = 500_000;
// Allowance for message framing and the provider's own structured-output instructions.
const PROVIDER_OVERHEAD_TOKENS: u64 = 2_000;
// Single xhigh CLI calls took up to 72 s; the real API is unverified. The 120 s evaluation
// timeout still bounds both calls together.
const REQUEST_TIMEOUT: Duration = Duration::from_secs(100);

#[derive(Clone)]
pub(super) struct Provider {
    http: reqwest::Client,
    key: String,
    pub(super) endpoint: String,
    pub(super) context_tokens: u64,
    pub(super) output_tokens: u64,
    input_rate: u64,
    output_rate: u64,
}

#[derive(Clone, Serialize, ToSchema)]
pub struct Usage {
    role: String,
    pub(super) input_tokens: u64,
    pub(super) output_tokens: u64,
    cached_tokens: u64,
    cache_write_tokens: u64,
    pub(super) reasoning_tokens: Option<u64>,
    cost_micro_usd: i64,
}

pub(super) struct Bill {
    usage: Option<Usage>,
    overrun: bool,
}

pub(super) struct Evaluation {
    pub result: Result<Proposal, Disposition>,
    pub usage: Vec<Usage>,
    pub charged: i64,
    pub overrun: bool,
}

impl Provider {
    pub(super) fn from_environment() -> Result<Self, &'static str> {
        // This gate does not prove availability. #242 records the operator's evidence.
        if required("AI_MODEL_CONFIRMED")? != "1" {
            return Err(
                "verify API model availability, price tier and pricing before enabling user AI",
            );
        }
        let context_tokens = number("AI_MODEL_CONTEXT_TOKENS", PRICE_TIER_INPUT_TOKENS)?;
        let input_rate = number("AI_INPUT_MICRO_USD_PER_MILLION", 1_000_000_000)?;
        let output_rate = number("AI_OUTPUT_MICRO_USD_PER_MILLION", 1_000_000_000)?;
        verify_limits(context_tokens, input_rate, output_rate)?;
        Ok(Self {
            http: client(REQUEST_TIMEOUT)?,
            key: required("ANTHROPIC_API_KEY")?,
            endpoint: "https://api.anthropic.com/v1/messages".into(),
            context_tokens,
            output_tokens: number("AI_MAX_OUTPUT_TOKENS", 128_000)?,
            input_rate,
            output_rate,
        })
    }

    pub(super) fn role_ceiling(&self) -> i64 {
        // Reserve the VERIFIED price-tier ceiling, not an unproven tokenizer estimate.
        self.cost(self.context_tokens, self.output_tokens)
    }

    fn cost(&self, input: u64, output: u64) -> i64 {
        (input * self.input_rate + output * self.output_rate).div_ceil(1_000_000) as i64
    }

    pub(super) async fn evaluate(&self, input: &AiInput, trace: &Trace) -> Evaluation {
        let evaluation = suggestion::evaluate(
            &Traced {
                provider: self,
                trace,
            },
            input,
        )
        .await;
        if let Err(disposition) = &evaluation.result {
            // Calls that failed already named their cause; what is left failed after a good reply.
            let role = match evaluation.bills.len() {
                0 => None,
                1 => Some(Role::Generate),
                _ => Some(Role::Check),
            };
            trace.fail(
                role,
                match disposition {
                    Disposition::Rejected => Failure::CheckRejected,
                    Disposition::Uncertain => Failure::CheckUncertain,
                    _ if role == Some(Role::Check) => Failure::InvalidCheck,
                    _ => Failure::InvalidProposal,
                },
            );
        }
        Evaluation {
            result: evaluation.result,
            // Missing usage remains charged at the verified model's ceiling.
            charged: evaluation
                .bills
                .iter()
                .map(|b| {
                    b.usage
                        .as_ref()
                        .map_or(self.role_ceiling(), |u| u.cost_micro_usd)
                })
                .sum(),
            overrun: evaluation.bills.iter().any(|b| b.overrun),
            usage: evaluation
                .bills
                .into_iter()
                .filter_map(|b| b.usage)
                .collect(),
        }
    }

    async fn send(
        &self,
        role: Role,
        payload: &Value,
    ) -> (Result<Value, (Disposition, Failure)>, Option<Usage>, bool) {
        let (instructions, schema) = compact::request(role, payload);
        let body = json!({"model":MODEL,"system":instructions,
            "messages":[{"role":"user","content":payload.to_string()}],
            "thinking":{"type":"adaptive"},"max_tokens":self.output_tokens,
            "stream":false,"tools":[],"service_tier":"standard_only",
            "output_config":{"effort":"xhigh","format":{"type":"json_schema","schema":schema}}});
        let response = self
            .http
            .post(&self.endpoint)
            .header("x-api-key", &self.key)
            .header("anthropic-version", "2023-06-01")
            .json(&body)
            .send()
            .await;
        let response = match response {
            Err(error) => {
                return (
                    Err(if error.is_timeout() {
                        (Disposition::TimedOut, Failure::Timeout)
                    } else {
                        (Disposition::ConnectionLost, Failure::Connection)
                    }),
                    None,
                    false,
                );
            }
            Ok(response) => response,
        };
        if response.status() == reqwest::StatusCode::TOO_MANY_REQUESTS {
            return (
                Err((Disposition::BudgetLimit, Failure::RateLimited)),
                None,
                false,
            );
        }
        let value = match read_json(response, 256 * 1024).await {
            Ok(value) => value,
            Err(error) => {
                let failure = match error {
                    ReadError::Status(529) => Failure::Overloaded,
                    ReadError::Status(500..=599) => Failure::ProviderError,
                    ReadError::Status(400..=499) => Failure::ProviderRejected,
                    ReadError::Timeout => Failure::Timeout,
                    ReadError::Connection => Failure::Connection,
                    ReadError::Status(_) | ReadError::Invalid => Failure::InvalidResponse,
                };
                return (Err((Disposition::Failed, failure)), None, false);
            }
        };
        if value["model"] != MODEL {
            // An unconfirmed model has no verified price or ceiling. Block this month.
            return (
                Err((Disposition::Failed, Failure::ModelMismatch)),
                None,
                true,
            );
        }
        let overrun = input_tokens(&value["usage"]).is_some_and(|n| n > self.context_tokens)
            || [
                "input_tokens",
                "cache_read_input_tokens",
                "cache_creation_input_tokens",
            ]
            .iter()
            .any(|key| {
                value["usage"][key]
                    .as_u64()
                    .is_some_and(|n| n > self.context_tokens)
            })
            || value["usage"]["output_tokens"]
                .as_u64()
                .is_some_and(|n| n > self.output_tokens)
            || value["usage"]["server_tool_use"]
                .as_object()
                .is_some_and(|counts| {
                    counts
                        .values()
                        .any(|count| count.as_u64().is_none_or(|n| n != 0))
                });
        let usage = self.usage(role, &value["usage"]);
        // Missing usage remains charged at the verified model's ceiling.
        if overrun
            || value["type"] != "message"
            || value["stop_reason"] != "end_turn"
            || !value["error"].is_null()
        {
            let failure = if overrun {
                Failure::UsageOverrun
            } else {
                match value["stop_reason"].as_str() {
                    Some("max_tokens") => Failure::OutputLimit,
                    Some("refusal") => Failure::Refusal,
                    _ => Failure::InvalidResponse,
                }
            };
            return (Err((Disposition::Failed, failure)), usage, overrun);
        }
        let Some(content) = value["content"].as_array() else {
            return (
                Err((Disposition::Failed, Failure::InvalidResponse)),
                usage,
                false,
            );
        };
        let texts: Vec<_> = content
            .iter()
            .filter(|item| item["type"] == "text")
            .collect();
        if value["role"] != "assistant"
            || !value["stop_details"].is_null()
            || content.iter().any(|item| {
                item["type"] != "text"
                    && item["type"] != "thinking"
                    && item["type"] != "redacted_thinking"
            })
            || texts.len() != 1
        {
            let failure = if value["stop_details"]["type"] == "refusal" {
                Failure::Refusal
            } else {
                Failure::InvalidResponse
            };
            return (Err((Disposition::Rejected, failure)), usage, false);
        }
        let result =
            compact::read(role, texts[0]["text"].as_str(), payload).map_err(|disposition| {
                let failure = match role {
                    Role::Generate => Failure::InvalidProposal,
                    Role::Check => Failure::InvalidCheck,
                };
                (disposition, failure)
            });
        (result, usage, false)
    }

    async fn call(
        &self,
        role: Role,
        payload: &Value,
    ) -> (Result<Value, (Disposition, Failure)>, Bill) {
        if input_bound(role, payload) > PRICE_TIER_INPUT_TOKENS {
            tracing::warn!(role = role.as_str(), "AI call refused: input bound");
            // Nothing was sent, so this call costs nothing.
            let usage = Usage {
                role: role.as_str().into(),
                input_tokens: 0,
                output_tokens: 0,
                cached_tokens: 0,
                cache_write_tokens: 0,
                reasoning_tokens: None,
                cost_micro_usd: 0,
            };
            return (
                Err((Disposition::Failed, Failure::InputTooLarge)),
                Bill {
                    usage: Some(usage),
                    overrun: false,
                },
            );
        }
        let (result, usage, overrun) = self.send(role, payload).await;
        if usage
            .as_ref()
            .is_some_and(|usage| usage.cost_micro_usd > self.role_ceiling())
        {
            // Only unrequested cache writes can do this. The reservation no longer covers the
            // call: keep the ceiling charged and block the month.
            return (
                Err((Disposition::Failed, Failure::UsageOverrun)),
                Bill {
                    usage: None,
                    overrun: true,
                },
            );
        }
        (result, Bill { usage, overrun })
    }

    fn usage(&self, role: Role, value: &Value) -> Option<Usage> {
        let input = input_tokens(value)?;
        let output = value["output_tokens"].as_u64()?;
        let cached = optional_tokens(value, "cache_read_input_tokens")?;
        let written = optional_tokens(value, "cache_creation_input_tokens")?;
        let reasoning = value["output_tokens_details"]["thinking_tokens"].as_u64();
        if input > self.context_tokens
            || output > self.output_tokens
            || cached > input
            || written > input
            || reasoning.is_some_and(|n| n > output)
        {
            return None;
        }
        Some(Usage {
            role: role.as_str().into(),
            input_tokens: input,
            output_tokens: output,
            cached_tokens: cached,
            cache_write_tokens: written,
            reasoning_tokens: reasoning,
            // We send no cache_control. If the provider still reports a cache write, count it
            // twice: a 1h write, the dearest kind, costs double the input rate.
            cost_micro_usd: self.cost(input + written, output),
        })
    }

    #[cfg(test)]
    pub(super) fn test_provider() -> Self {
        Self {
            http: client(REQUEST_TIMEOUT).unwrap(),
            key: "test-provider".into(),
            endpoint: "https://api.anthropic.com/v1/messages".into(),
            context_tokens: 20_000,
            output_tokens: 1_000,
            input_rate: 1_000_000,
            output_rate: 1_000_000,
        }
    }

    /// The approved production numbers with the test key and endpoint.
    #[cfg(test)]
    pub(super) fn production_limits() -> Self {
        Self {
            context_tokens: PRICE_TIER_INPUT_TOKENS,
            output_tokens: 8192,
            input_rate: INPUT_RATE_FLOOR,
            output_rate: OUTPUT_RATE_FLOOR,
            ..Self::test_provider()
        }
    }
}

/// The provider for one request; it records each call's duration, tokens and failure.
struct Traced<'a> {
    provider: &'a Provider,
    trace: &'a Trace,
}

impl Model for Traced<'_> {
    type Bill = Bill;
    async fn call(&self, role: Role, payload: &Value) -> (Result<Value, Disposition>, Bill) {
        let (result, bill) = self
            .trace
            .time(role.into(), self.provider.call(role, payload))
            .await;
        // A call that was never sent has no tokens to report.
        if let Some(usage) = &bill.usage
            && !matches!(result, Err((_, Failure::InputTooLarge)))
        {
            self.trace.usage(role, usage);
        }
        let result = result.map_err(|(disposition, failure)| {
            self.trace.fail(Some(role), failure);
            disposition
        });
        (result, bill)
    }
}

/// Conservative input bound: a token covers at least one UTF-8 byte of the decoded text.
/// A tokenizer may apply NFKC first, which can grow one character from 3 to 33 bytes.
fn input_bound(role: Role, payload: &Value) -> u64 {
    let (instructions, schema) = compact::request(role, payload);
    let bytes: usize = [instructions, schema.to_string(), payload.to_string()]
        .iter()
        .map(|text| text.len().max(text.nfkc().map(char::len_utf8).sum()))
        .sum();
    bytes as u64 + PROVIDER_OVERHEAD_TOKENS
}

fn optional_tokens(value: &Value, key: &str) -> Option<u64> {
    if value[key].is_null() {
        Some(0)
    } else {
        value[key].as_u64()
    }
}

fn verify_limits(context: u64, input_rate: u64, output_rate: u64) -> Result<(), &'static str> {
    if context != PRICE_TIER_INPUT_TOKENS
        || input_rate < INPUT_RATE_FLOOR
        || output_rate < OUTPUT_RATE_FLOOR
    {
        return Err("the verified Haiku price-tier ceiling and pricing floors are required");
    }
    Ok(())
}

fn input_tokens(value: &Value) -> Option<u64> {
    value["input_tokens"]
        .as_u64()?
        .checked_add(optional_tokens(value, "cache_read_input_tokens")?)?
        .checked_add(optional_tokens(value, "cache_creation_input_tokens")?)
}

pub(super) fn number(name: &str, ceiling: u64) -> Result<u64, &'static str> {
    let value = required(name)?
        .parse::<u64>()
        .map_err(|_| "invalid numeric AI configuration")?;
    if value == 0 || value > ceiling {
        return Err("AI configuration exceeds approved limit");
    }
    Ok(value)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn anthropic_usage_includes_all_input_and_thinking_without_inventing_unknown_counts() {
        let provider = Provider::test_provider();
        let mut value = json!({"input_tokens":7,"cache_read_input_tokens":3,
            "cache_creation_input_tokens":1,"output_tokens":7,
            "output_tokens_details":{"thinking_tokens":2}});
        let usage = provider
            .usage(Role::Generate, &value)
            .expect("Messages usage");
        assert_eq!(usage.input_tokens, 11);
        // The cache write counts twice.
        assert_eq!(usage.cost_micro_usd, 19);
        assert_eq!(serde_json::to_value(&usage).unwrap()["reasoning_tokens"], 2);
        value
            .as_object_mut()
            .unwrap()
            .remove("output_tokens_details");
        assert!(serde_json::to_value(provider.usage(Role::Generate, &value).unwrap()).unwrap()["reasoning_tokens"].is_null());
        value["cache_read_input_tokens"] = json!(20_001);
        assert!(provider.usage(Role::Generate, &value).is_none());
        value["cache_read_input_tokens"] = json!(u64::MAX);
        assert!(provider.usage(Role::Generate, &value).is_none());
    }

    #[test]
    fn verified_haiku_reservation_uses_the_short_prompt_price_tier() {
        let (tier, input, output) = (PRICE_TIER_INPUT_TOKENS, INPUT_RATE_FLOOR, OUTPUT_RATE_FLOOR);
        assert!(verify_limits(tier, input, output).is_ok());
        assert!(verify_limits(tier - 1, input, output).is_err());
        assert!(verify_limits(tier + 1, input, output).is_err());
        assert!(verify_limits(tier, input - 1, output).is_err());
        assert!(verify_limits(tier, input, output - 1).is_err());
        assert_eq!(Provider::production_limits().role_ceiling() * 2, 28_192);
    }

    /// An input of exactly the accepted size whose bytes sit in one text or in the owned
    /// list that the checker payload repeats inside the candidate.
    fn largest_input(filler: &str, repeated: bool) -> Value {
        let mut input: Value =
            serde_json::from_str(include_str!("../../examples/development-ai-input.json")).unwrap();
        let unit = json!(filler).to_string().len() - 2;
        let field = if repeated {
            "remaining_work"
        } else {
            "available"
        };
        input[field] = json!([""]);
        let accepted: AiInput = serde_json::from_value(input.clone()).unwrap();
        input = suggestion::validate_input(&accepted).unwrap();
        let room = suggestion::INPUT_LIMIT - input.to_string().len();
        input[field] = json!([format!(
            "{}{}",
            filler.repeat(room / unit),
            "a".repeat(room % unit)
        )]);
        assert_eq!(input.to_string().len(), suggestion::INPUT_LIMIT);
        suggestion::validate_input(&serde_json::from_value(input).unwrap()).unwrap()
    }

    fn checker_payload(original: &Value, text: String) -> Value {
        json!({"original_request": original, "candidate": {
            "status":"action","action":text,"completion_condition":"완료","estimated_minutes":1.0,
            "reason":"이유","remaining_work":original["remaining_work"],"goal_completed":false,
            "current_action_completed":false,"preserved_completed_ids":original["completed_ids"],
            "facts":[],"reduction":""}})
    }

    #[test]
    fn full_size_inputs_without_expanding_characters_stay_inside_the_price_tier() {
        // Quotes and control characters grow when the payload is encoded as JSON.
        for filler in ["가", "a", "\"", "\u{1}", "😀"] {
            for repeated in [false, true] {
                let input = largest_input(filler, repeated);
                assert!(input_bound(Role::Generate, &input) <= PRICE_TIER_INPUT_TOKENS);
                // The checker adds the candidate: 12 KiB of text fits even when it repeats
                // a full-size remaining_work.
                let payload = checker_payload(&input, "가".repeat(4 * 1024));
                let bound = input_bound(Role::Check, &payload);
                assert!(
                    bound <= PRICE_TIER_INPUT_TOKENS,
                    "{filler:?} {repeated}: {bound}"
                );
            }
        }
    }

    #[tokio::test]
    async fn checker_payload_beyond_the_price_tier_is_never_sent_or_charged() {
        let mut provider = Provider::production_limits();
        // An attempted connection would fail as ConnectionLost with unknown usage.
        provider.endpoint = "http://127.0.0.1:1/messages".into();
        let input = largest_input("가", true);
        let payload = checker_payload(&input, "가".repeat(12 * 1024));
        assert!(input_bound(Role::Check, &payload) > PRICE_TIER_INPUT_TOKENS);
        let (result, bill) = provider.call(Role::Check, &payload).await;
        assert_eq!(
            result.unwrap_err(),
            (Disposition::Failed, Failure::InputTooLarge)
        );
        assert!(!bill.overrun);
        assert_eq!(bill.usage.unwrap().cost_micro_usd, 0);
        let (result, bill) = provider.call(Role::Generate, &input).await;
        assert_eq!(
            result.unwrap_err(),
            (Disposition::ConnectionLost, Failure::Connection)
        );
        assert!(bill.usage.is_none());
    }

    #[tokio::test]
    async fn a_silent_provider_times_out_after_100_seconds_and_auth_keeps_30() {
        // Connections stay in the backlog and never get an answer.
        let silent = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}", silent.local_addr().unwrap());
        for (timeout, seconds) in [
            (REQUEST_TIMEOUT, 100),
            (super::super::auth::REQUEST_TIMEOUT, 30),
        ] {
            let http = client(timeout).unwrap();
            tokio::time::pause();
            let started = tokio::time::Instant::now();
            let error = http.get(&url).send().await.unwrap_err();
            assert!(error.is_timeout() && !error.is_connect(), "{error:?}");
            assert_eq!(started.elapsed().as_secs(), seconds);
            tokio::time::resume();
        }
    }

    #[test]
    fn unrequested_cache_writes_are_charged_at_the_dearest_write_rate() {
        let usage = Provider::production_limits()
            .usage(
                Role::Generate,
                &json!({"input_tokens":10_000,"cache_creation_input_tokens":20_000,"output_tokens":1_000}),
            )
            .unwrap();
        // 10,000 x $0.10 + 20,000 x $0.20 + 1,000 x $0.50 per MTok.
        assert_eq!(usage.cost_micro_usd, 5_500);
    }
}
