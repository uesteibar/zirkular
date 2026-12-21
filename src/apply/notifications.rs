//! A human's push settings (law 28), kept as their own private events.

use super::{Decision, Who};
use crate::error::{Error, Result};
use crate::events;
use crate::model::{Kind, NotificationsPatch};
use crate::push::quiet;
use crate::store::Tx;

/// The whole settings after the patch go in the event, so a reader folds the
/// newest one alone. A patch that changes nothing writes nothing.
pub(super) fn update(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    patch: &NotificationsPatch,
) -> Result<Decision> {
    match who.kind {
        Some(Kind::Human) => {}
        Some(Kind::Agent) => return Err(Error::HumanOnly),
        None => {
            return Err(Error::Invalid(
                "notification settings belong to a human: act as that member".into(),
            ))
        }
    }
    let current = tx.notification_settings(&who.id)?;
    let next = current.patched(patch);
    quiet::check(&next.quiet)?;
    if next == current {
        return Ok(Decision::default());
    }
    Ok(Decision {
        events: vec![who.event(now, events::NOTIFICATIONS_UPDATED, &next)?],
        ..Decision::default()
    })
}
