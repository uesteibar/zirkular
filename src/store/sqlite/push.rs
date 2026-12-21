//! Push subscriptions (law 28): where each human's pushes go. Kept beside the
//! log like devices and sessions, which they belong to.

use rusqlite::{params, Connection, OptionalExtension, Row};

use crate::error::Result;
use crate::model::{NewPushSubscription, NotificationSettings, PushSubscription};

const COLUMNS: &str =
    "p.id, p.member_id, p.endpoint, p.p256dh, p.auth, p.device_id, p.name, p.created_at";

fn from_row(r: &Row) -> rusqlite::Result<PushSubscription> {
    Ok(PushSubscription {
        id: r.get(0)?,
        member_id: r.get(1)?,
        endpoint: r.get(2)?,
        p256dh: r.get(3)?,
        auth: r.get(4)?,
        device_id: r.get(5)?,
        name: r.get(6)?,
        created_at: r.get(7)?,
    })
}

fn by_endpoint(conn: &Connection, endpoint: &str) -> Result<PushSubscription> {
    Ok(conn.query_row(
        &format!("SELECT {COLUMNS} FROM push_subscriptions p WHERE p.endpoint = ?1"),
        [endpoint],
        from_row,
    )?)
}

/// The device's row keeps its id and time while the endpoint stays the same;
/// a new endpoint is a new subscription.
pub fn put_for_device(
    conn: &Connection,
    member_id: &str,
    device_id: &str,
    sub: &NewPushSubscription,
    now: i64,
) -> Result<PushSubscription> {
    let kept: Option<String> = conn
        .query_row(
            "SELECT id FROM push_subscriptions WHERE device_id = ?1 AND endpoint = ?2",
            params![device_id, sub.endpoint],
            |r| r.get(0),
        )
        .optional()?;
    match kept {
        Some(id) => {
            conn.execute(
                "UPDATE push_subscriptions SET p256dh = ?2, auth = ?3 WHERE id = ?1",
                params![id, sub.p256dh, sub.auth],
            )?;
        }
        None => {
            conn.execute(
                "DELETE FROM push_subscriptions WHERE device_id = ?1 OR endpoint = ?2",
                params![device_id, sub.endpoint],
            )?;
            conn.execute(
                "INSERT INTO push_subscriptions
                   (id, member_id, endpoint, p256dh, auth, device_id, created_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
                params![
                    format!(
                        "{}{}",
                        crate::push::DEVICE_PUSH_ID_PREFIX,
                        crate::auth::random_hex(6)
                    ),
                    member_id,
                    sub.endpoint,
                    sub.p256dh,
                    sub.auth,
                    device_id,
                    now
                ],
            )?;
        }
    }
    by_endpoint(conn, &sub.endpoint)
}

pub fn put_for_browser(
    conn: &Connection,
    id: &str,
    member_id: &str,
    session_hash: &str,
    sub: &NewPushSubscription,
    name: &str,
    now: i64,
) -> Result<PushSubscription> {
    conn.execute(
        "INSERT INTO push_subscriptions
           (id, member_id, endpoint, p256dh, auth, session_hash, name, created_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
         ON CONFLICT (endpoint) DO UPDATE SET
           member_id = excluded.member_id, p256dh = excluded.p256dh, auth = excluded.auth,
           device_id = NULL, session_hash = excluded.session_hash, name = excluded.name",
        params![
            id,
            member_id,
            sub.endpoint,
            sub.p256dh,
            sub.auth,
            session_hash,
            name,
            now
        ],
    )?;
    by_endpoint(conn, &sub.endpoint)
}

pub fn delete_for_device(conn: &Connection, device_id: &str) -> Result<()> {
    conn.execute(
        "DELETE FROM push_subscriptions WHERE device_id = ?1",
        [device_id],
    )?;
    Ok(())
}

pub fn delete_for_browser(conn: &Connection, member_id: &str, endpoint: &str) -> Result<()> {
    conn.execute(
        "DELETE FROM push_subscriptions
         WHERE member_id = ?1 AND endpoint = ?2 AND session_hash IS NOT NULL",
        params![member_id, endpoint],
    )?;
    Ok(())
}

pub fn delete_for_member(conn: &Connection, member_id: &str) -> Result<()> {
    conn.execute(
        "DELETE FROM push_subscriptions WHERE member_id = ?1",
        [member_id],
    )?;
    Ok(())
}

pub fn delete(conn: &Connection, id: &str) -> Result<()> {
    conn.execute("DELETE FROM push_subscriptions WHERE id = ?1", [id])?;
    Ok(())
}

pub fn live(conn: &Connection, member_id: &str, now: i64) -> Result<Vec<PushSubscription>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {COLUMNS} FROM push_subscriptions p
         LEFT JOIN devices d ON d.id = p.device_id
         LEFT JOIN sessions s ON s.secret_hash = p.session_hash
         WHERE p.member_id = ?1
           AND (d.revoked_at IS NULL AND d.id IS NOT NULL OR s.expires_at > ?2)
         ORDER BY p.created_at, p.id"
    ))?;
    let rows = stmt.query_map(params![member_id, now], from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

pub fn settings(conn: &Connection, member_id: &str) -> Result<NotificationSettings> {
    let saved: Option<String> = conn
        .query_row(
            "SELECT settings FROM notification_settings WHERE member_id = ?1",
            [member_id],
            |r| r.get(0),
        )
        .optional()?;
    Ok(match saved {
        Some(json) => serde_json::from_str(&json)?,
        None => NotificationSettings::default(),
    })
}
