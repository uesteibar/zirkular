//! Who connected each agent that was there before this was written down.
//!
//! `codes` is not made from the log, so what it says is written as events: a
//! replay then knows it too.

use rusqlite::{params, Connection};

use super::{append_event, NewEvent};
use crate::error::Result;
use crate::events::{self, Change, MemberUpdated};
use crate::model::{CodeKind, Kind, SYSTEM_ACTOR};

/// An agent joined in the same write that used its connect code, so both carry
/// one time. Only a single such code, made by a member, says who.
pub fn backfill(conn: &Connection, now: i64) -> Result<()> {
    let certain = {
        let mut stmt = conn.prepare(
            "SELECT json_extract(e.payload, '$.id'), MIN(c.created_by)
             FROM events e JOIN codes c ON c.kind = ?1 AND c.used_at = e.at
             WHERE e.kind = ?2 AND json_extract(e.payload, '$.kind') = ?3
             GROUP BY e.seq
             HAVING COUNT(*) = 1 AND MIN(c.created_by) IN (SELECT id FROM members)
             ORDER BY e.seq",
        )?;
        let found = stmt.query_map(
            params![
                CodeKind::Connect.as_str(),
                events::MEMBER_JOINED,
                Kind::Agent.as_str()
            ],
            |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)),
        )?;
        found.collect::<rusqlite::Result<Vec<_>>>()?
    };
    for (agent, maker) in certain {
        let payload = MemberUpdated {
            id: agent.clone(),
            name: None,
            short: None,
            avatar: None,
            avatar_image: None,
            connected_by: Some(Change {
                from: String::new(),
                to: maker.clone(),
            }),
        };
        append_event(
            conn,
            NewEvent {
                at: now,
                actor: SYSTEM_ACTOR.into(),
                kind: events::MEMBER_UPDATED.into(),
                issue: None,
                payload: serde_json::to_value(payload)?,
                workspace_id: None,
            },
        )?;
        // Written here and not by the projection, which may know later columns.
        conn.execute(
            "UPDATE members SET connected_by = ?1 WHERE id = ?2",
            params![maker, agent],
        )?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use rusqlite::{params, Connection};
    use serde_json::{json, Value};

    use super::super::SqliteStore;
    use crate::store::Store;

    /// The version that brought `members.connected_by`.
    const CONNECTED_BY_VERSION: i64 = 37;

    fn member(conn: &Connection, at: i64, id: &str, kind: &str) {
        conn.execute(
            "INSERT INTO members (id, kind, name, short, avatar, created_at)
             VALUES (?1, ?2, ?1, ?1, 'orbit', ?3)",
            params![id, kind, at],
        )
        .unwrap();
        let joined = json!({ "id": id, "kind": kind, "name": id, "short": id, "avatar": "orbit",
                             "email": null, "role": null });
        conn.execute(
            "INSERT INTO events (at, actor, kind, payload) VALUES (?1, 'system', 'member.joined', ?2)",
            params![at, joined.to_string()],
        )
        .unwrap();
    }

    fn used_code(conn: &Connection, hash: &str, kind: &str, maker: &str, used_at: i64) {
        conn.execute(
            "INSERT INTO codes (code_hash, kind, created_by, created_at, expires_at, used_at)
             VALUES (?1, ?2, ?3, 0, 100, ?4)",
            params![hash, kind, maker, used_at],
        )
        .unwrap();
    }

    fn log(conn: &Connection) -> Vec<(i64, String, String, String)> {
        let mut stmt = conn
            .prepare("SELECT seq, actor, kind, payload FROM events ORDER BY seq")
            .unwrap();
        let rows = stmt
            .query_map([], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)))
            .unwrap();
        rows.collect::<rusqlite::Result<_>>().unwrap()
    }

    fn connected(store: &SqliteStore) -> Vec<(String, Option<String>)> {
        let mut members: Vec<_> = (store.members().unwrap().into_iter())
            .map(|m| (m.id, m.connected_by))
            .collect();
        members.sort();
        members
    }

    /// An agent gets its human only when exactly one used connect code was
    /// used the moment it joined, and a member made that code.
    #[test]
    fn agents_from_before_get_who_connected_them_when_it_is_certain() {
        let conn = SqliteStore::before_version(CONNECTED_BY_VERSION);
        member(&conn, 1, "m_ana", "human");
        member(&conn, 2, "m_bo", "human");
        member(&conn, 10, "m_known", "agent");
        member(&conn, 20, "m_no_code", "agent");
        member(&conn, 30, "m_two_codes", "agent");
        member(&conn, 40, "m_from_cli", "agent");
        member(&conn, 50, "m_maker_unknown", "agent");
        used_code(&conn, "known", "connect", "m_ana", 10);
        used_code(&conn, "an invite", "invite", "m_bo", 10);
        used_code(&conn, "one", "connect", "m_ana", 30);
        used_code(&conn, "other", "connect", "m_bo", 30);
        used_code(&conn, "cli", "connect", "system", 40);
        used_code(&conn, "gone", "connect", "m_nobody", 50);
        let before = log(&conn);

        let store = SqliteStore::init(conn, crate::attachments::Files::memory()).unwrap();

        let after = log(&store.conn());
        assert_eq!(after[..before.len()], before[..], "no old event changes");
        let written: Vec<(&str, Value)> = (after[before.len()..].iter())
            .filter(|(_, _, kind, _)| kind == "member.updated")
            .map(|(_, actor, _, p)| (actor.as_str(), serde_json::from_str(p).unwrap()))
            .collect();
        let change = json!({ "id": "m_known", "connected_by": { "from": "", "to": "m_ana" } });
        assert_eq!(written, [("system", change)]);

        let live = connected(&store);
        let known: Vec<_> = live.iter().filter(|(_, by)| by.is_some()).collect();
        assert_eq!(known, [&("m_known".to_string(), Some("m_ana".to_string()))]);
        store.rebuild_projections().unwrap();
        assert_eq!(connected(&store), live, "the log says the same");
    }
}
