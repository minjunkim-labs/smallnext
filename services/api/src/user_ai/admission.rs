//! Process-wide admission: running slots, a short bounded wait and one place per user.
use axum::http::StatusCode;
use std::{
    collections::HashSet,
    sync::{Arc, Mutex},
    time::Duration,
};
use tokio::sync::{OwnedSemaphorePermit, Semaphore};

pub(super) const MAX_ACTIVE: usize = 8;
const MAX_WAITING: usize = 16;

pub(super) struct Admission {
    slots: Arc<Semaphore>,
    waiting: Semaphore,
    users: Arc<Mutex<HashSet<String>>>,
    wait: Duration,
}

/// Held from admission until the request ends; dropping it frees the slot and the user.
pub(super) struct Permit {
    /// The request queued first, so an earlier identity check may be stale.
    pub(super) waited: bool,
    _slot: OwnedSemaphorePermit,
    _user: UserPlace,
}

struct UserPlace {
    users: Arc<Mutex<HashSet<String>>>,
    uid: String,
}
impl Drop for UserPlace {
    fn drop(&mut self) {
        self.users.lock().expect("user places").remove(&self.uid);
    }
}

impl Admission {
    pub(super) fn new(wait: Duration) -> Self {
        Self {
            slots: Arc::new(Semaphore::new(MAX_ACTIVE)),
            waiting: Semaphore::new(MAX_WAITING),
            users: Arc::default(),
            wait,
        }
    }

    /// Waits without a database connection or reservation, so dropping the future costs nothing.
    pub(super) async fn enter(&self, uid: &str) -> Result<Permit, StatusCode> {
        // The PostgreSQL lock still covers other instances. This one keeps parallel requests
        // of one user out of the shared queue.
        if !self.users.lock().expect("user places").insert(uid.into()) {
            tracing::warn!("AI request rejected: duplicate active request");
            return Err(StatusCode::CONFLICT);
        }
        let user = UserPlace {
            users: self.users.clone(),
            uid: uid.into(),
        };
        // Semaphore permits go to waiters first, so this cannot overtake the queue.
        let (slot, waited) = match self.slots.clone().try_acquire_owned() {
            Ok(slot) => (Some(slot), false),
            Err(_) => (self.wait_for_slot().await, true),
        };
        let Some(slot) = slot else {
            tracing::warn!("AI request rejected: capacity");
            return Err(StatusCode::SERVICE_UNAVAILABLE);
        };
        Ok(Permit {
            waited,
            _slot: slot,
            _user: user,
        })
    }

    async fn wait_for_slot(&self) -> Option<OwnedSemaphorePermit> {
        let _place = self.waiting.try_acquire().ok()?;
        tokio::time::timeout(self.wait, self.slots.clone().acquire_owned())
            .await
            .ok()?
            .ok()
    }

    #[cfg(test)]
    pub(super) fn waiters(&self) -> usize {
        MAX_WAITING - self.waiting.available_permits()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::time::{Instant, advance};

    const WAIT: Duration = Duration::from_secs(10);

    async fn full() -> (Arc<Admission>, Vec<Permit>) {
        let admission = Arc::new(Admission::new(WAIT));
        let mut active = Vec::new();
        for index in 0..MAX_ACTIVE {
            active.push(admission.enter(&format!("active-{index}")).await.unwrap());
        }
        (admission, active)
    }

    fn start(
        admission: &Arc<Admission>,
        uid: String,
    ) -> tokio::task::JoinHandle<Result<Permit, StatusCode>> {
        let admission = admission.clone();
        tokio::spawn(async move { admission.enter(&uid).await })
    }

    #[tokio::test(start_paused = true)]
    async fn waiting_request_gets_a_freed_slot() {
        let (admission, mut active) = full().await;
        let waiting = start(&admission, "waiting".into());
        tokio::task::yield_now().await;
        advance(WAIT - Duration::from_secs(1)).await;
        assert_eq!(admission.waiters(), 1);
        active.pop();
        assert!(waiting.await.unwrap().is_ok());
        assert_eq!(admission.waiters(), 0);
    }

    #[tokio::test(start_paused = true)]
    async fn wait_ends_in_service_unavailable_and_frees_the_user() {
        let (admission, mut active) = full().await;
        let started = Instant::now();
        assert_eq!(
            admission.enter("waiting").await.err(),
            Some(StatusCode::SERVICE_UNAVAILABLE)
        );
        assert_eq!(started.elapsed().as_secs(), WAIT.as_secs());
        assert_eq!(admission.waiters(), 0);
        active.pop();
        assert!(admission.enter("waiting").await.is_ok());
    }

    #[tokio::test(start_paused = true)]
    async fn cancelled_waiter_leaves_its_place_and_the_next_slot_to_others() {
        let (admission, mut active) = full().await;
        let cancelled = start(&admission, "cancelled".into());
        let next = start(&admission, "next".into());
        tokio::task::yield_now().await;
        assert_eq!(admission.waiters(), 2);
        cancelled.abort();
        assert!(cancelled.await.is_err());
        assert_eq!(admission.waiters(), 1);
        active.pop();
        assert!(next.await.unwrap().is_ok());
        assert!(admission.enter("cancelled").await.is_ok());
    }

    #[tokio::test(start_paused = true)]
    async fn queue_is_bounded_and_one_user_takes_one_place() {
        let (admission, _active) = full().await;
        let waiting: Vec<_> = (0..MAX_WAITING)
            .map(|index| start(&admission, format!("waiting-{index}")))
            .collect();
        tokio::task::yield_now().await;
        assert_eq!(admission.waiters(), MAX_WAITING);
        let started = Instant::now();
        assert_eq!(
            admission.enter("waiting-0").await.err(),
            Some(StatusCode::CONFLICT)
        );
        assert_eq!(
            admission.enter("active-0").await.err(),
            Some(StatusCode::CONFLICT)
        );
        assert_eq!(
            admission.enter("overflow").await.err(),
            Some(StatusCode::SERVICE_UNAVAILABLE)
        );
        assert_eq!(started.elapsed(), Duration::ZERO);
        waiting.iter().for_each(|task| task.abort());
    }
}
