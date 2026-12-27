//! Reads the bytes that the real Sentry transport sends to a local server.
use axum::{Router, extract::Request, http::StatusCode, routing::post};
use serde_json::Value;
use std::{
    net::TcpListener,
    process::Command,
    sync::mpsc,
    time::{Duration, Instant},
};
use tracing_subscriber::layer::SubscriberExt;

const GOAL: &str = "see a doctor about my secret goal";
const TOKEN: &str = "synthetic-access-token";
const ALLOWED: [&str; 9] = [
    "environment",
    "event_id",
    "exception",
    "fingerprint",
    "level",
    "platform",
    "release",
    "sdk",
    "timestamp",
];

/// Returns a DSN and every request it receives, as headers and body in one string.
fn fake_sentry() -> (String, mpsc::Receiver<String>) {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    listener.set_nonblocking(true).unwrap();
    let dsn = format!("http://public@{}/1", listener.local_addr().unwrap());
    let (sender, received) = mpsc::channel();
    let app = Router::new().fallback(move |request: Request| {
        let sender = sender.clone();
        async move {
            let headers = format!("{:?}", request.headers());
            let body = axum::body::to_bytes(request.into_body(), usize::MAX)
                .await
                .unwrap();
            let body = String::from_utf8(body.to_vec()).unwrap();
            sender.send(format!("{headers}\n{body}")).unwrap();
            "{}"
        }
    });
    std::thread::spawn(move || {
        tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap()
            .block_on(async {
                let listener = tokio::net::TcpListener::from_std(listener).unwrap();
                axum::serve(listener, app).await.unwrap();
            });
    });
    (dsn, received)
}

fn events(requests: &[String]) -> Vec<Value> {
    let mut events = Vec::new();
    for request in requests {
        let mut lines = request.lines();
        while let Some(line) = lines.next() {
            let header: Value = serde_json::from_str(line).unwrap_or_default();
            if header["type"] == "event" {
                events.push(serde_json::from_str(lines.next().unwrap()).unwrap());
            }
        }
    }
    events
}

fn only_exception(event: &Value) -> &Value {
    let exceptions = event["exception"]["values"].as_array().unwrap();
    assert_eq!(exceptions.len(), 1);
    &exceptions[0]
}

async fn fails(body: String) -> StatusCode {
    panic!("could not read {body}")
}

#[test]
fn events_hold_only_the_kind_and_the_code_location() {
    let (dsn, received) = fake_sentry();
    let guard = smallnext_api::error_reports::start(&dsn, Some("test-commit".into())).unwrap();

    tokio::runtime::Builder::new_multi_thread()
        .enable_all()
        .build()
        .unwrap()
        .block_on(async {
            let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
            let url = format!("http://{}/", listener.local_addr().unwrap());
            let app = Router::new().route("/", post(fails));
            tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
            let client = reqwest::Client::builder().no_proxy().build().unwrap();
            for _ in 0..2 {
                let request = client.post(&url).bearer_auth(TOKEN).body(GOAL);
                assert!(request.send().await.is_err());
            }
            let background = tokio::spawn(async { panic!("maintenance stopped: {GOAL}") });
            assert!(background.await.unwrap_err().is_panic());
        });

    // Anything that other code adds to the Sentry scope must be dropped as well.
    sentry::configure_scope(|scope| {
        scope.set_user(Some(sentry::User {
            id: Some(TOKEN.into()),
            ..Default::default()
        }));
        scope.set_extra("goal", GOAL.into());
        scope.add_attachment(sentry::protocol::Attachment {
            buffer: GOAL.into(),
            filename: "goal.txt".into(),
            ..Default::default()
        });
    });
    sentry::add_breadcrumb(sentry::Breadcrumb {
        message: Some(GOAL.into()),
        ..Default::default()
    });
    let subscriber = tracing_subscriber::registry().with(smallnext_api::error_reports::layer());
    tracing::subscriber::with_default(subscriber, || {
        tracing::error!(target: "smallnext_api::test", token = TOKEN, "could not save {GOAL}");
        tracing::warn!(target: "smallnext_api::test", "expected rejection");
        tracing::error!(target: "dependency", "not ours");
    });
    drop(guard);

    let requests: Vec<_> = received.try_iter().collect();
    for request in &requests {
        assert!(!request.contains(GOAL), "{request}");
        assert!(!request.contains(TOKEN), "{request}");
    }
    let events = events(&requests);
    // The second identical panic is held back.
    let kinds: Vec<_> = events
        .iter()
        .map(|event| only_exception(event)["type"].as_str().unwrap())
        .collect();
    assert_eq!(kinds, ["panic", "panic", "server error"]);
    for event in &events {
        for key in event.as_object().unwrap().keys() {
            assert!(ALLOWED.contains(&key.as_str()), "unexpected {key}");
        }
        assert_eq!(event["release"], "test-commit");
        let exception = only_exception(event);
        let frame = &exception["stacktrace"]["frames"][0];
        assert_eq!(frame["filename"], "tests/error_reports.rs");
        assert_eq!(
            exception["value"],
            format!("tests/error_reports.rs:{}", frame["lineno"])
        );
    }
}

fn test_command(dsn: Option<&str>) -> std::process::Output {
    let mut command = Command::new(env!("CARGO_BIN_EXE_smallnext-api"));
    command.arg("--test-error-report").env_remove("SENTRY_DSN");
    if let Some(dsn) = dsn {
        command.env("SENTRY_DSN", dsn);
    }
    command.output().unwrap()
}

#[test]
fn the_operator_test_sends_one_event() {
    let (dsn, received) = fake_sentry();
    assert!(test_command(Some(&dsn)).status.success());
    let events = events(&received.try_iter().collect::<Vec<_>>());
    assert_eq!(events.len(), 1);
    let exception = only_exception(&events[0]);
    assert_eq!(exception["type"], "server error");
    assert!(
        exception["value"]
            .as_str()
            .unwrap()
            .starts_with("src/main.rs:")
    );
}

#[test]
fn the_operator_test_fails_without_a_usable_dsn() {
    for dsn in [None, Some(""), Some("not-a-dsn")] {
        let output = test_command(dsn);
        assert!(!output.status.success());
        let output = [output.stdout, output.stderr].concat();
        assert!(!String::from_utf8(output).unwrap().contains("not-a-dsn"));
    }
}

#[test]
fn a_silent_sentry_does_not_hold_the_process() {
    // Accepts the connection and never answers.
    let silent = TcpListener::bind("127.0.0.1:0").unwrap();
    let dsn = format!("http://public@{}/1", silent.local_addr().unwrap());
    let started = Instant::now();
    assert!(test_command(Some(&dsn)).status.success());
    assert!(started.elapsed() < Duration::from_secs(15));
}
