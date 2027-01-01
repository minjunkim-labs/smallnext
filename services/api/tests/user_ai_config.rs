//! Spending ceilings checked by the real binary before it connects to anything.
use std::process::Command;

fn start(overrides: &[(&str, &str)]) -> String {
    stderr(configured().envs(overrides.iter().copied()))
}

fn stderr(command: &mut Command) -> String {
    let output = command.output().unwrap();
    assert!(!output.status.success());
    String::from_utf8(output.stderr).unwrap()
}

fn configured() -> Command {
    let mut command = Command::new(env!("CARGO_BIN_EXE_smallnext-api"));
    for (key, value) in [
        ("API_BIND_ADDRESS", "127.0.0.1:0"),
        ("DEVELOPMENT_SUBSCRIPTION_AI", "0"),
        // Unparseable, so an accepted AI configuration stops here without any connection.
        ("DATABASE_URL", "synthetic-invalid-url"),
        ("USER_SERVER_AI", "1"),
        ("SUPABASE_URL", "https://test-project.supabase.co"),
        ("SUPABASE_PUBLISHABLE_KEY", "sb_publishable_synthetic"),
        ("AI_PUBLIC_ACCESS", "1"),
        (
            "AI_USAGE_HASH_KEY",
            "synthetic-usage-key-of-at-least-32-chars",
        ),
        ("ANTHROPIC_API_KEY", "synthetic-provider"),
        ("AI_MODEL_CONFIRMED", "1"),
    ] {
        command.env(key, value);
    }
    // The committed example must itself be an accepted configuration.
    for line in include_str!("../../../.env.example").lines() {
        if let Some((key, value)) = line.split_once('=')
            && [
                "AI_MODEL_CONTEXT_TOKENS",
                "AI_MAX_OUTPUT_TOKENS",
                "AI_INPUT_MICRO_USD_PER_MILLION",
                "AI_OUTPUT_MICRO_USD_PER_MILLION",
                "AI_BUDGET_MICRO_USD",
                "AI_DAILY_BUDGET_MICRO_USD",
                "AI_USER_DAILY_REQUESTS",
            ]
            .contains(&key)
        {
            command.env(key, value);
        }
    }
    command
}

#[test]
fn only_an_explicit_one_turns_server_ai_on() {
    let missing = ("SUPABASE_URL", "");
    // ON reads the AI settings and refuses the missing one.
    let error = start(&[missing]);
    assert!(
        error.contains("missing or invalid user AI configuration"),
        "{error}"
    );
    // OFF never reads them, so only the database URL is left to reject.
    for value in ["0", "", "true", " 1"] {
        let error = start(&[missing, ("USER_SERVER_AI", value)]);
        assert!(
            error.contains("RelativeUrlWithoutBase"),
            "{value:?}: {error}"
        );
    }
    let error = stderr(configured().envs([missing]).env_remove("USER_SERVER_AI"));
    assert!(error.contains("RelativeUrlWithoutBase"), "{error}");
}

#[test]
fn approved_ceilings_start_and_one_above_is_refused() {
    let approved = [
        ("AI_BUDGET_MICRO_USD", "100000000"),
        ("AI_DAILY_BUDGET_MICRO_USD", "5000000"),
        ("AI_USER_DAILY_REQUESTS", "50"),
    ];
    for accepted in [&[][..], &approved[..]] {
        let error = start(accepted);
        // Only the database URL is left to reject.
        assert!(error.contains("RelativeUrlWithoutBase"), "{error}");
    }
    for above in [
        ("AI_BUDGET_MICRO_USD", "100000001"),
        ("AI_DAILY_BUDGET_MICRO_USD", "5000001"),
        ("AI_USER_DAILY_REQUESTS", "51"),
        ("AI_MODEL_CONTEXT_TOKENS", "100001"),
    ] {
        let error = start(&[above]);
        assert!(
            error.contains("AI configuration exceeds approved limit"),
            "{above:?}: {error}"
        );
    }
}
