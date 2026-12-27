//! Sends the kind and code location of server errors to Sentry.
//!
//! The SDK adds its own name and version, and how many events it dropped. Panic messages, log messages and log fields can quote goals, tokens or addresses, so they are
//! never read here. The container log keeps them as before.
use sentry::{
    ClientInitGuard, ClientOptions, Hub, Transport, TransportFactory, TransportOptions,
    protocol::{Event, Exception, Frame, Level, Mechanism, Stacktrace},
    transports::ReqwestHttpTransportOptions,
    types::Dsn,
};
use std::{
    borrow::Cow,
    collections::HashMap,
    sync::{Arc, Mutex, PoisonError},
    time::{Duration, Instant},
};
use tracing::Subscriber;
use tracing_subscriber::{
    Layer,
    filter::{LevelFilter, Targets},
    layer::Context,
    registry::LookupSpan,
};

/// One place that keeps failing must not use up the monthly event quota.
const REPEAT_AFTER: Duration = Duration::from_secs(60 * 60);

/// The SDK sets no limit and waits for the running request when the process ends.
const SEND_TIMEOUT: Duration = Duration::from_secs(5);

/// Starts Sentry when `SENTRY_DSN` is set. Without it nothing is installed or sent.
pub fn from_environment() -> Option<ClientInitGuard> {
    let value = |name: &str| std::env::var(name).ok().filter(|v| !v.trim().is_empty());
    start(&value("SENTRY_DSN")?, value("SENTRY_RELEASE"))
}

/// Call it once, before the async runtime starts, and keep the guard until the process ends.
pub fn start(dsn: &str, release: Option<String>) -> Option<ClientInitGuard> {
    let Ok(dsn) = dsn.trim().parse::<Dsn>() else {
        // The value itself stays out of the log.
        tracing::warn!("SENTRY_DSN is invalid; server errors are not sent to Sentry");
        return None;
    };
    let Ok(http) = reqwest::Client::builder().timeout(SEND_TIMEOUT).build() else {
        tracing::warn!("cannot initialize HTTPS client; server errors are not sent to Sentry");
        return None;
    };
    let mut options = ClientOptions::new()
        .transport(HttpTransport(http))
        .maybe_release(release)
        // The defaults add the host name, OS, thread names and the panic message.
        .default_integrations(false)
        .send_default_pii(false)
        .before_send(only_kind_and_location(REPEAT_AFTER));
    options.dsn = Some(dsn);
    let guard = sentry::init(options);

    let log_panic = std::panic::take_hook();
    std::panic::set_hook(Box::new(move |panic| {
        log_panic(panic);
        let location = panic.location().map(|at| (at.file(), at.line()));
        capture("panic", Level::Fatal, location);
    }));
    Some(guard)
}

struct HttpTransport(reqwest::Client);

impl TransportFactory for HttpTransport {
    fn create_transport_with_options(&self, options: TransportOptions) -> Arc<dyn Transport> {
        let options = ReqwestHttpTransportOptions::from(options).with_client(self.0.clone());
        Arc::new(options.build())
    }
}

/// Reports this crate's `tracing::error!` calls. It does nothing until Sentry has started.
pub fn layer<S>() -> impl Layer<S>
where
    S: Subscriber + for<'a> LookupSpan<'a>,
{
    ErrorLayer.with_filter(Targets::new().with_target("smallnext_api", LevelFilter::ERROR))
}

struct ErrorLayer;

impl<S: Subscriber> Layer<S> for ErrorLayer {
    fn on_event(&self, event: &tracing::Event<'_>, _: Context<'_, S>) {
        let metadata = event.metadata();
        let location = metadata.file().zip(metadata.line());
        capture("server error", Level::Error, location);
    }
}

fn capture(kind: &str, level: Level, location: Option<(&str, u32)>) {
    let Some(client) = Hub::main().client() else {
        return;
    };
    let frame = location.map(|(file, line)| Frame {
        filename: Some(source_path(file).into()),
        lineno: Some(line.into()),
        in_app: Some(!file.starts_with('/')),
        ..Default::default()
    });
    let event = Event {
        level,
        exception: vec![Exception {
            ty: kind.into(),
            mechanism: Some(Mechanism {
                ty: "generic".into(),
                handled: Some(level != Level::Fatal),
                ..Default::default()
            }),
            stacktrace: frame.map(|frame| Stacktrace {
                frames: vec![frame],
                ..Default::default()
            }),
            ..Default::default()
        }]
        .into(),
        ..Default::default()
    };
    // Without a scope, users, breadcrumbs and attachments set elsewhere cannot join the event.
    client.capture_event(event, None);
}

/// Dependencies compile with absolute paths. Keep the crate and file, not the build machine's folders.
fn source_path(file: &str) -> &str {
    if !file.starts_with('/') {
        return file;
    }
    if let Some((_, path)) = file.split_once("/registry/src/") {
        return path.split_once('/').map_or(path, |(_, path)| path);
    }
    if let Some((_, path)) = file.split_once("/library/") {
        return path;
    }
    file.rsplit('/').next().unwrap_or(file)
}

/// The last step before sending. It builds a new event from an allowlist, so data that the SDK
/// adds or other code puts in its own events is dropped. It also holds back repeats from one place.
fn only_kind_and_location(
    repeat_after: Duration,
) -> impl Fn(Event<'static>) -> Option<Event<'static>> + Send + Sync + 'static {
    let sent = Mutex::new(HashMap::<String, Instant>::new());
    move |event| {
        let exception: Vec<_> = event.exception.into_iter().map(allowed).collect();
        let first = exception.first()?;
        let location = first.value.as_deref().unwrap_or("unknown location");
        let place = format!("{} {location}", first.ty);
        {
            // A panic inside the panic hook would abort the process.
            let mut sent = sent.lock().unwrap_or_else(PoisonError::into_inner);
            if sent
                .get(&place)
                .is_some_and(|at| at.elapsed() < repeat_after)
            {
                return None;
            }
            sent.insert(place.clone(), Instant::now());
        }
        Some(Event {
            event_id: event.event_id,
            timestamp: event.timestamp,
            level: event.level,
            platform: event.platform,
            release: event.release.filter(|release| !release.is_empty()),
            environment: event.environment,
            sdk: event.sdk,
            fingerprint: Cow::Owned(vec![place.into()]),
            exception: exception.into(),
            ..Default::default()
        })
    }
}

/// The value repeats the location because Sentry shows it in the issue title and the email.
fn allowed(exception: Exception) -> Exception {
    let frames = exception.stacktrace.map(|trace| trace.frames);
    let frame = frames.and_then(|frames| frames.into_iter().next_back());
    let frame = frame.map(|frame| Frame {
        filename: frame.filename,
        lineno: frame.lineno,
        in_app: frame.in_app,
        ..Default::default()
    });
    Exception {
        ty: exception.ty,
        value: frame.as_ref().and_then(|frame| {
            let (file, line) = (frame.filename.as_ref()?, frame.lineno?);
            Some(format!("{file}:{line}"))
        }),
        mechanism: exception.mechanism.map(|mechanism| Mechanism {
            ty: mechanism.ty,
            handled: mechanism.handled,
            ..Default::default()
        }),
        stacktrace: frame.map(|frame| Stacktrace {
            frames: vec![frame],
            ..Default::default()
        }),
        ..Default::default()
    }
}

#[cfg(test)]
mod tests {
    use super::{Event, Exception, only_kind_and_location, source_path};
    use std::time::Duration;

    #[test]
    fn a_repeated_error_is_sent_again_after_the_interval() {
        let event = || Event {
            exception: vec![Exception::default()].into(),
            ..Default::default()
        };
        let within = only_kind_and_location(Duration::from_secs(60));
        assert!(within(event()).is_some());
        assert!(within(event()).is_none());
        let after = only_kind_and_location(Duration::ZERO);
        assert!(after(event()).is_some());
        assert!(after(event()).is_some());
    }

    #[test]
    fn dependency_locations_lose_the_folders_of_the_build_machine() {
        for (file, expected) in [
            ("src/user_ai/mod.rs", "src/user_ai/mod.rs"),
            (
                "/home/someone/.cargo/registry/src/index.crates.io-1949cf8c6b5b557f/sqlx-core-0.9.1/src/pool/mod.rs",
                "sqlx-core-0.9.1/src/pool/mod.rs",
            ),
            (
                "/rustc/20ddd01716/library/core/src/option.rs",
                "core/src/option.rs",
            ),
            ("/home/someone/checkout/build.rs", "build.rs"),
        ] {
            assert_eq!(source_path(file), expected);
        }
    }
}
