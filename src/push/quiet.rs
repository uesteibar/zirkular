//! Quiet hours: when a human's pushes wait.

use crate::error::{Error, Result};
use crate::model::QuietHours;

/// A time of day as minutes after midnight, from `HH:MM` on a 24-hour clock.
pub fn minutes(time: &str) -> Option<u32> {
    let (h, m) = time.split_once(':')?;
    let two_digits = |part: &str| part.len() == 2 && part.bytes().all(|b| b.is_ascii_digit());
    if !two_digits(h) || !two_digits(m) {
        return None;
    }
    let (h, m): (u32, u32) = (h.parse().ok()?, m.parse().ok()?);
    (h < 24 && m < 60).then_some(h * 60 + m)
}

/// The rules settings must keep, each told the way to fix it.
pub fn check(quiet: &QuietHours) -> Result<()> {
    for (field, time) in [("from", &quiet.from), ("to", &quiet.to)] {
        if minutes(time).is_none() {
            return Err(Error::Invalid(format!(
                "quiet.{field} is {time:?}: a time is HH:MM on a 24-hour clock, from 00:00 to \
                 23:59, such as \"22:00\""
            )));
        }
    }
    if quiet.enabled && quiet.from == quiet.to {
        return Err(Error::Invalid(format!(
            "quiet.from and quiet.to are both {:?}: while quiet hours are enabled they need a \
             window, such as from \"22:00\" to \"08:00\"; to keep none, set quiet.enabled to false",
            quiet.from
        )));
    }
    if jiff::tz::TimeZone::get(&quiet.tz).is_err() {
        return Err(Error::Invalid(format!(
            "quiet.tz {:?} is not a time zone: give an IANA name, such as \"Europe/Madrid\" or \
             \"America/New_York\"",
            quiet.tz
        )));
    }
    Ok(())
}
