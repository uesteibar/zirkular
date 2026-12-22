//! Who a request comes from, the workspaces they are in, and the one the
//! request names.

use std::ops::Deref;

use axum::extract::Request;
use axum::http::uri::PathAndQuery;
use axum::http::Uri;
use axum::middleware::Next;
use axum::response::{IntoResponse, Response};

use crate::error::{Error, Result};
use crate::model::{Member, MyWorkspace};
use crate::store::{Store, Viewer};
use crate::workspace;

/// The query parameter that names a workspace, by slug.
pub const WORKSPACE_PARAM: &str = "workspace";

/// The slug a request carried, for `Auth` to look up.
#[derive(Debug, Clone)]
pub(crate) struct Named(pub String);

/// The signed-in member, in their workspaces.
#[derive(Debug, Clone)]
pub struct Reader {
    pub member: Member,
    /// The workspaces they are in now, the oldest first.
    pub workspaces: Vec<MyWorkspace>,
    /// The one the request names, by its place in `workspaces`.
    named: Option<usize>,
}

impl Deref for Reader {
    type Target = Member;

    fn deref(&self) -> &Member {
        &self.member
    }
}

impl Reader {
    /// `slug` is the workspace the request names, if it names one.
    pub fn load(store: &dyn Store, member: Member, slug: Option<&str>) -> Result<Reader> {
        let workspaces = store.workspaces_of(&member.id)?;
        let named = match slug {
            None => None,
            Some(slug) => {
                let at = workspaces.iter().position(|w| w.slug == slug);
                Some(at.ok_or_else(|| workspace::unknown(slug))?)
            }
        };
        Ok(Reader {
            member,
            workspaces,
            named,
        })
    }

    /// Whose eyes a read uses: everywhere they are, or only in the workspace
    /// the request names.
    pub fn viewer(&self) -> Viewer<'_> {
        Viewer {
            member: &self.member.id,
            workspace: self.named().map(|w| w.id.as_str()),
        }
    }

    /// The slug of the workspace the request names, if it names one.
    pub fn slug(&self) -> Option<&str> {
        self.named().map(|w| w.slug.as_str())
    }

    pub fn named(&self) -> Option<&MyWorkspace> {
        self.named.map(|at| &self.workspaces[at])
    }

    /// The one workspace a key or a label is looked up in: the named one, or
    /// the only one they are in.
    pub fn here(&self) -> Result<&MyWorkspace> {
        match (self.named(), self.workspaces.as_slice()) {
            (Some(named), _) => Ok(named),
            (None, [only]) => Ok(only),
            (None, mine) => Err(workspace::which(
                mine.iter().map(|w| (w.slug.as_str(), w.name.as_str())),
            )),
        }
    }

    /// The slug of one of their workspaces.
    pub fn slug_of(&self, workspace_id: &str) -> Option<&str> {
        (self.workspaces.iter())
            .find(|w| w.id == workspace_id)
            .map(|w| w.slug.as_str())
    }
}

/// Takes `workspace` off the query, so no route has to know it: most of them
/// refuse a parameter they do not know.
pub async fn take_workspace(mut request: Request, next: Next) -> Response {
    match split(request.uri()) {
        Ok(None) => {}
        Ok(Some((slug, uri))) => {
            *request.uri_mut() = uri;
            request.extensions_mut().insert(Named(slug));
        }
        Err(e) => return e.into_response(),
    }
    next.run(request).await
}

/// The workspace in the query, and the address without it.
fn split(uri: &Uri) -> Result<Option<(String, Uri)>> {
    let mut slugs = vec![];
    let mut kept = vec![];
    for pair in uri.query().unwrap_or_default().split('&') {
        match serde_urlencoded::from_str::<Vec<(String, String)>>(pair).as_deref() {
            Ok([(name, value)]) if name == WORKSPACE_PARAM => slugs.push(value.clone()),
            _ => kept.push(pair),
        }
    }
    let slug = match slugs.as_slice() {
        [] => return Ok(None),
        [slug] => slug.clone(),
        _ => {
            return Err(Error::Invalid(format!(
                "{WORKSPACE_PARAM} is there more than once: name one workspace"
            )))
        }
    };
    let bad = |e: &dyn std::fmt::Display| Error::Invalid(format!("bad query: {e}"));
    let mut address = uri.path().to_string();
    if !kept.is_empty() {
        address = format!("{address}?{}", kept.join("&"));
    }
    let mut parts = uri.clone().into_parts();
    parts.path_and_query = Some(PathAndQuery::try_from(address).map_err(|e| bad(&e))?);
    Ok(Some((slug, Uri::from_parts(parts).map_err(|e| bad(&e))?)))
}
