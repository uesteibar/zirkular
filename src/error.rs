//! One error type for the whole crate. Each variant maps to an HTTP status and
//! a stable machine-readable `code`.

use std::fmt;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Error {
    /// The request is malformed or breaks a field rule.
    Invalid(String),
    /// No valid credentials.
    Unauthenticated(String),
    /// Valid credentials, but the actor may not do this.
    Forbidden(String),
    /// The action is reserved for humans (see `PRODUCT.md`).
    HumanOnly,
    /// Only the member who asked a request can close it.
    NotRequester(String),
    NotFound(String),
    /// Another session holds an active claim on the issue.
    Claimed(Box<crate::model::Claim>),
    /// An active claim stops a command that would take the issue from under it,
    /// and the message says what to do. Same code and `holder` as `Claimed`.
    Held(Box<crate::model::Claim>, String),
    /// The issue is assigned to an agent, and only that agent moves it. Others
    /// may send it to Backlog, or from Backlog to Todo.
    Owned(String),
    /// The command clashes with existing state (for example a taken email).
    Conflict(String),
    /// The request is well formed but names something that cannot be used: an
    /// unknown assignee, or an epic from another project.
    Unprocessable(String),
    /// A body over the size the route accepts.
    TooLarge(String),
    /// Storage or other server-side failure.
    Internal(String),
}

pub type Result<T> = std::result::Result<T, Error>;

impl Error {
    pub fn code(&self) -> &'static str {
        match self {
            Error::Invalid(_) => "invalid",
            Error::Unauthenticated(_) => "unauthenticated",
            Error::Forbidden(_) => "forbidden",
            Error::HumanOnly => "human_only",
            Error::NotRequester(_) => "not_requester",
            Error::NotFound(_) => "not_found",
            Error::Claimed(_) | Error::Held(..) => "claimed",
            Error::Owned(_) => "owned",
            Error::Conflict(_) => "conflict",
            Error::Unprocessable(_) => "unprocessable",
            Error::TooLarge(_) => "too_large",
            Error::Internal(_) => "internal",
        }
    }

    pub fn status(&self) -> u16 {
        match self {
            Error::Invalid(_) => 400,
            Error::Unauthenticated(_) => 401,
            Error::Forbidden(_) | Error::HumanOnly | Error::NotRequester(_) => 403,
            Error::NotFound(_) => 404,
            Error::Claimed(_) | Error::Held(..) | Error::Owned(_) | Error::Conflict(_) => 409,
            Error::Unprocessable(_) => 422,
            Error::TooLarge(_) => 413,
            Error::Internal(_) => 500,
        }
    }

    pub fn message(&self) -> String {
        match self {
            Error::HumanOnly => "this action is only for humans".to_string(),
            Error::Claimed(holder) => format!(
                "claimed by {} (session {}) until {}",
                holder.member, holder.session, holder.expires_at
            ),
            Error::Held(_, m)
            | Error::Invalid(m)
            | Error::Unauthenticated(m)
            | Error::Forbidden(m)
            | Error::NotRequester(m)
            | Error::NotFound(m)
            | Error::Owned(m)
            | Error::Conflict(m)
            | Error::Unprocessable(m)
            | Error::TooLarge(m)
            | Error::Internal(m) => m.clone(),
        }
    }
}

impl fmt::Display for Error {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}: {}", self.code(), self.message())
    }
}

impl std::error::Error for Error {}

impl From<rusqlite::Error> for Error {
    fn from(e: rusqlite::Error) -> Self {
        Error::Internal(format!("storage: {e}"))
    }
}

impl From<serde_json::Error> for Error {
    fn from(e: serde_json::Error) -> Self {
        Error::Internal(format!("json: {e}"))
    }
}
