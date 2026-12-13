#[cfg(unix)]
#[test]
fn missing_codex_logs_spawn_error_kind_to_stderr() {
    use std::{fs::File, path::Path, process::Command};

    let input = Path::new(env!("CARGO_MANIFEST_DIR")).join("examples/development-ai-input.json");
    let output = Command::new(env!("CARGO_BIN_EXE_development-ai"))
        .arg("--enable-local-ai")
        .env("PATH", "")
        .stdin(File::open(input).unwrap())
        .output()
        .unwrap();

    assert!(output.status.success());
    let result: serde_json::Value = serde_json::from_slice(&output.stdout).unwrap();
    assert_eq!(result["disposition"], "failed");
    assert_eq!(result["applied"], false);

    let warning = String::from_utf8(output.stderr).unwrap();
    assert!(
        warning.contains("development AI CLI did not start"),
        "{warning:?}"
    );
    assert!(warning.contains("NotFound"), "{warning:?}");
}
