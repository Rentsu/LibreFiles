//! Error type for the whole engine.

use std::fmt;
use std::io;
use std::path::PathBuf;

#[derive(Debug)]
pub enum Error {
    /// Operation cancelled through a CancelToken.
    Cancelled,
    Io(io::Error, PathBuf),
    /// A file the user asked to operate on no longer exists.
    NotFound(PathBuf),
    /// Destination exists and policy forbids overwrite.
    Exists(PathBuf),
    /// Path lies outside the expected root (archive traversal guard).
    UnsafePath(String),
    /// Archive safety limits exceeded (bomb / budget).
    ArchiveBomb(String),
    /// Malformed archive or unsupported feature.
    ArchiveFormat(String),
    /// Wrong or missing password.
    BadPassword(String),
    /// Not enough space on target filesystem.
    NoSpace(PathBuf),
    /// Text/encoding problem.
    Encoding(String),
    /// Malformed input (e.g. broken binary structure).
    Format(String),
    /// Invalid argument coming from the caller.
    Invalid(String),
}

impl fmt::Display for Error {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Error::Cancelled => write!(f, "operation cancelled"),
            Error::Io(e, p) => write!(f, "{}: {}", p.display(), e),
            Error::NotFound(p) => write!(f, "not found: {}", p.display()),
            Error::Exists(p) => write!(f, "already exists: {}", p.display()),
            Error::UnsafePath(s) => write!(f, "unsafe path rejected: {}", s),
            Error::ArchiveBomb(s) => write!(f, "archive safety limit exceeded: {}", s),
            Error::ArchiveFormat(s) => write!(f, "archive format error: {}", s),
            Error::BadPassword(s) => write!(f, "password required or wrong: {}", s),
            Error::NoSpace(p) => write!(f, "insufficient space: {}", p.display()),
            Error::Encoding(s) => write!(f, "encoding error: {}", s),
            Error::Format(s) => write!(f, "format error: {}", s),
            Error::Invalid(s) => write!(f, "invalid argument: {}", s),
        }
    }
}

impl std::error::Error for Error {
    fn source(&self) -> Option<&(dyn std::error::Error + 'static)> {
        match self {
            Error::Io(e, _) => Some(e),
            _ => None,
        }
    }
}

impl Error {
    /// Attach a path to an io error.
    pub fn io(e: io::Error, path: impl Into<PathBuf>) -> Self {
        // Map ENOSPC to a dedicated variant so the UI can show a useful hint.
        if e.kind() == io::ErrorKind::StorageFull {
            return Error::NoSpace(path.into());
        }
        if e.raw_os_error() == Some(28) {
            return Error::NoSpace(path.into()); // ENOSPC
        }
        Error::Io(e, path.into())
    }

    pub fn invalid(msg: impl Into<String>) -> Self {
        Error::Invalid(msg.into())
    }
}

impl From<zip::result::ZipError> for Error {
    fn from(e: zip::result::ZipError) -> Self {
        use zip::result::ZipError::*;
        match e {
            FileNotFound => Error::NotFound(PathBuf::from("<archive member>")),
            InvalidArchive(m) => Error::ArchiveFormat(m.into_owned()),
            UnsupportedArchive(m) => Error::ArchiveFormat(m.to_string()),
            Io(err) => Error::Io(err, PathBuf::from("<archive>")),
            other => Error::ArchiveFormat(other.to_string()),
        }
    }
}

impl From<sevenz_rust2::Error> for Error {
    fn from(e: sevenz_rust2::Error) -> Self {
        Error::ArchiveFormat(e.to_string())
    }
}

pub type Result<T> = std::result::Result<T, Error>;
