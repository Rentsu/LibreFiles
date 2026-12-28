//! JNI bridge: `io.librefiles.app.engine.NativeEngine` static natives.
//!
//! Threading contract: every native is called from a Java worker thread and
//! runs synchronously on that thread; all callbacks (progress, conflicts,
//! passwords, search results) happen on the same thread through the listener
//! objects, so no global references are required.
//!
//! Error contract: cancellation returns the documented sentinel (usually -1
//! or null) without throwing; every other engine error throws
//! java.io.IOException with the engine message.
//!
//! SAF/content-URI rule: Java resolves content:// URIs into ParcelFileDescriptor
//! fds and calls the fd-based natives (`hashStreamFd`, `copyFdToFile`,
//! `copyPathToFd`). Content URIs are never passed as paths.

mod natives;
mod natives_rest;
mod registry;

pub use natives::CARGO_ENGINE_VERSION;
