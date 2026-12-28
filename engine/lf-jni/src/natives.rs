//! All `NativeEngine` natives. Signatures must match
//! `app/src/main/java/io/librefiles/app/engine/NativeEngine.java` exactly.

use crate::registry;
use jni::objects::{JClass, JObject, JObjectArray, JString, JValue};
use jni::sys::{jboolean, jint, jlong};
use jni::JNIEnv;
use lf_core::cancel::CancelToken;
use lf_core::conflicts::{ConflictDecision, ConflictResolver};
use lf_core::entry::{SortKey, SortOptions};
use lf_core::error::{Error, Result};
use lf_core::hash::HashAlgo;
use lf_core::listing::ListOptions;
use lf_core::progress::{ProgressSink, Stats};
use std::io::{Read, Write};
use std::os::fd::FromRawFd;
use std::path::PathBuf;

pub const CARGO_ENGINE_VERSION: &str = lf_core::VERSION;

// ---------------- helpers ----------------

pub(crate) fn jstr<'local>(env: &mut JNIEnv<'local>, s: &str) -> JString<'local> {
    env.new_string(s).unwrap_or_else(|_| JString::default())
}

pub(crate) fn rust_str(env: &mut JNIEnv<'_>, s: &JString<'_>) -> String {
    match env.get_string(s) {
        Ok(v) => v.into(),
        Err(_) => String::new(),
    }
}

pub(crate) fn throw_io(env: &mut JNIEnv<'_>, msg: &str) {
    let _ = env.throw_new("java/io/IOException", msg);
}

/// Map engine errors: Cancelled → Err(Cancelled) sentinel (caller returns
/// sentinel), everything else throws IOException and reports Err so the
/// native returns its own sentinel value.
pub(crate) fn map_error(env: &mut JNIEnv<'_>, e: Error) -> Error {
    if !matches!(e, Error::Cancelled) {
        throw_io(env, &e.to_string());
    }
    e
}

pub(crate) fn token(_env: &mut JNIEnv<'_>, handle: jlong) -> Result<CancelToken> {
    if handle < 0 {
        // Convention: negative handle = caller does not need cancellation.
        return Ok(CancelToken::new());
    }
    registry::token_get(handle).ok_or_else(|| Error::invalid("invalid cancel token handle"))
}

/// Progress sink that calls ProgressListener.onProgress(JJJJ String).
pub(crate) struct JniSink<'a, 'local> {
    env: &'a mut JNIEnv<'local>,
    listener: JObject<'local>,
    failed: bool,
}

impl<'a, 'local> JniSink<'a, 'local> {
    pub(crate) fn new(env: &'a mut JNIEnv<'local>, listener: JObject<'local>) -> Self {
        JniSink {
            env,
            listener,
            failed: false,
        }
    }
}

impl ProgressSink for JniSink<'_, '_> {
    fn progress(&mut self, stats: &Stats) -> Result<()> {
        if self.failed {
            return Err(Error::Cancelled);
        }
        let s = jstr(self.env, "");
        let res = self.env.call_method(
            &self.listener,
            "onProgress",
            "(JJJJLjava/lang/String;)V",
            &[
                JValue::Long(stats.files_done as i64),
                JValue::Long(stats.files_total as i64),
                JValue::Long(stats.bytes_done as i64),
                JValue::Long(stats.bytes_total as i64),
                JValue::Object(&s),
            ],
        );
        match res {
            Ok(_) => Ok(()),
            Err(_) => {
                let _ = self.env.exception_clear();
                self.failed = true;
                Err(Error::Cancelled)
            }
        }
    }
}

/// Password provider that calls PasswordListener.onPassword(String) -> String.
pub struct JniPasswords<'a, 'local> {
    env: &'a mut JNIEnv<'local>,
    listener: JObject<'local>,
}

impl<'a, 'local> JniPasswords<'a, 'local> {
    pub fn new(env: &'a mut JNIEnv<'local>, listener: JObject<'local>) -> Self {
        JniPasswords { env, listener }
    }
}

impl lf_core::archive::PasswordProvider for JniPasswords<'_, '_> {
    fn password_for(&mut self, archive: &std::path::Path) -> Option<String> {
        let s = jstr(self.env, &archive.to_string_lossy());
        let res = self.env.call_method(
            &self.listener,
            "onPassword",
            "(Ljava/lang/String;)Ljava/lang/String;",
            &[JValue::Object(&s)],
        );
        match res {
            Ok(v) => {
                let obj = v.l().ok()?;
                if obj.is_null() {
                    return None;
                }
                let js = JString::from(obj);
                let text = self.env.get_string(&js).ok()?;
                let owned: String = text.into();
                if owned.is_empty() {
                    None
                } else {
                    Some(owned)
                }
            }
            Err(_) => {
                let _ = self.env.exception_clear();
                None
            }
        }
    }
}

pub(crate) fn to_pathbufs(env: &mut JNIEnv<'_>, arr: &JObjectArray<'_>) -> Vec<PathBuf> {
    let n = env.get_array_length(arr).unwrap_or(0);
    let mut out = Vec::with_capacity(n as usize);
    for i in 0..n {
        let obj = env.get_object_array_element(arr, i).unwrap_or_default();
        let js = JString::from(obj);
        let s: Option<String> = env.get_string(&js).ok().map(|x| x.into());
        if let Some(sv) = s {
            if !sv.is_empty() {
                out.push(PathBuf::from(sv));
            }
        }
    }
    out
}

// ---------------- version / tokens ----------------

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_engineVersion<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> JString<'local> {
    jstr(&mut env, CARGO_ENGINE_VERSION)
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_createCancelToken<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jlong {
    registry::token_create()
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_cancelToken(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) {
    registry::token_cancel(handle);
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_destroyToken(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) {
    registry::token_destroy(handle);
}

// ---------------- listing ----------------

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_listDir<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
    show_hidden: jboolean,
    sort_key: jint,
    reverse: jboolean,
    dirs_first: jboolean,
    filter: JString<'local>,
) -> JObjectArray<'local> {
    let result = list_dir_impl(
        &mut env,
        &path,
        show_hidden,
        sort_key,
        reverse,
        dirs_first,
        &filter,
    );
    result.unwrap_or_default()
}

fn list_dir_impl<'local>(
    env: &mut JNIEnv<'local>,
    path: &JString<'local>,
    show_hidden: jboolean,
    sort_key: jint,
    reverse: jboolean,
    dirs_first: jboolean,
    filter: &JString<'local>,
) -> Result<JObjectArray<'local>> {
    let dir = PathBuf::from(rust_str(env, path));
    let opts = ListOptions {
        show_hidden: show_hidden != 0,
        sort: SortOptions {
            key: match sort_key {
                1 => SortKey::Size,
                2 => SortKey::Mtime,
                3 => SortKey::Extension,
                _ => SortKey::Name,
            },
            reverse: reverse != 0,
            dirs_first: dirs_first != 0,
        },
        filter: rust_str(env, filter),
    };
    let entries = lf_core::listing::list_dir(&dir, &opts).map_err(|e| map_error(env, e))?;

    let cls = env
        .find_class("io/librefiles/app/engine/FileEntry")
        .map_err(|_| Error::invalid("FileEntry class missing"))?;
    let ctor_sig = "(Ljava/lang/String;Ljava/lang/String;ZJJZZI)V";
    let arr = env
        .new_object_array(entries.len() as i32, &cls, JObject::default())
        .map_err(|_| Error::invalid("cannot allocate array"))?;

    for (i, e) in entries.iter().enumerate() {
        let name = jstr(env, &e.name);
        let p = jstr(env, &e.path.to_string_lossy());
        let obj = env
            .new_object(
                &cls,
                ctor_sig,
                &[
                    JValue::Object(&name),
                    JValue::Object(&p),
                    JValue::Bool(u8::from(e.is_dir)),
                    JValue::Long(e.size as i64),
                    JValue::Long(e.mtime_ms as i64),
                    JValue::Bool(u8::from(e.hidden)),
                    JValue::Bool(u8::from(e.is_symlink)),
                    JValue::Int(e.mode as i32),
                ],
            )
            .map_err(|_| Error::invalid("cannot construct FileEntry"))?;
        let _ = env.set_object_array_element(&arr, i as i32, &obj);
    }
    Ok(arr)
}

// ---------------- copy / move / delete / rename ----------------

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_copyFiles<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    srcs: JObjectArray<'local>,
    dest_dir: JString<'local>,
    move_op: jboolean,
    verify: jboolean,
    cancel_handle: jlong,
    listener: JObject<'local>,
    conflict_listener: JObject<'local>,
) -> jint {
    let dest = PathBuf::from(rust_str(&mut env, &dest_dir));
    let sources = to_pathbufs(&mut env, &srcs);
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return -1;
    };
    // One CombinedCtx implements both traits so a single &mut env borrow
    // drives progress and conflict callbacks on the calling thread.
    let mut ctx = CombinedCtx {
        env: &mut env,
        listener,
        conflict_listener,
        password_listener: JObject::default(),
        sink_failed: false,
    };
    let r = lf_core::copymove::copy_into(
        &sources,
        &dest,
        &mut lf_core::copymove::CopyOptions {
            move_op: move_op != 0,
            verify: verify != 0,
            cancel: &cancel,
            ui: &mut ctx,
        },
    );
    match r {
        Ok(s) if s.files_skipped > 0 => -3,
        Ok(s) => s.files_done.min(i32::MAX as u64) as jint,
        Err(Error::Cancelled) => {
            if ctx.sink_failed {
                -1
            } else {
                -2 // cancelled
            }
        }
        Err(e) => {
            map_error(ctx.env, e);
            -1
        }
    }
}

/// One struct implementing both ProgressSink and ConflictResolver so a single
/// `&mut env` can be borrowed once (JNI listeners run on the calling thread).
pub struct CombinedCtx<'env, 'local, 'other> {
    pub env: &'env mut JNIEnv<'local>,
    pub listener: JObject<'other>,
    pub conflict_listener: JObject<'other>,
    pub password_listener: JObject<'other>,
    pub sink_failed: bool,
}

impl ProgressSink for CombinedCtx<'_, '_, '_> {
    fn progress(&mut self, stats: &Stats) -> Result<()> {
        if self.sink_failed {
            return Err(Error::Cancelled);
        }
        let s = jstr(self.env, "");
        let res = self.env.call_method(
            &self.listener,
            "onProgress",
            "(JJJJLjava/lang/String;)V",
            &[
                JValue::Long(stats.files_done as i64),
                JValue::Long(stats.files_total as i64),
                JValue::Long(stats.bytes_done as i64),
                JValue::Long(stats.bytes_total as i64),
                JValue::Object(&s),
            ],
        );
        match res {
            Ok(_) => Ok(()),
            Err(_) => {
                let _ = self.env.exception_clear();
                self.sink_failed = true;
                Err(Error::Cancelled)
            }
        }
    }
}

impl lf_core::archive::PasswordProvider for CombinedCtx<'_, '_, '_> {
    fn password_for(&mut self, _archive: &std::path::Path) -> Option<String> {
        if self.password_listener.is_null() {
            return None;
        }
        let s = jstr(self.env, "");
        let res = self.env.call_method(
            &self.password_listener,
            "onPassword",
            "(Ljava/lang/String;)Ljava/lang/String;",
            &[JValue::Object(&s)],
        );
        match res {
            Ok(v) => {
                let obj = v.l().ok()?;
                if obj.is_null() {
                    return None;
                }
                let js = JString::from(obj);
                let text = self.env.get_string(&js).ok()?;
                let owned: String = text.into();
                if owned.is_empty() {
                    None
                } else {
                    Some(owned)
                }
            }
            Err(_) => {
                let _ = self.env.exception_clear();
                None
            }
        }
    }
}

impl ConflictResolver for CombinedCtx<'_, '_, '_> {
    fn resolve(&mut self, src: &std::path::Path, dst: &std::path::Path) -> ConflictDecision {
        let s1 = jstr(self.env, &src.to_string_lossy());
        let s2 = jstr(self.env, &dst.to_string_lossy());
        let res = self.env.call_method(
            &self.conflict_listener,
            "onConflict",
            "(Ljava/lang/String;Ljava/lang/String;)I",
            &[JValue::Object(&s1), JValue::Object(&s2)],
        );
        let code = match res {
            Ok(v) => v.i().unwrap_or(3),
            Err(_) => {
                let _ = self.env.exception_clear();
                3
            }
        };
        match code {
            0 => ConflictDecision::Skip,
            1 => ConflictDecision::Replace,
            2 => ConflictDecision::KeepBoth,
            4 => ConflictDecision::SkipAll,
            5 => ConflictDecision::ReplaceAll,
            6 => ConflictDecision::KeepBothAll,
            _ => ConflictDecision::Cancel,
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_deleteFiles<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    paths: JObjectArray<'local>,
    cancel_handle: jlong,
    listener: JObject<'local>,
) -> jint {
    let targets = to_pathbufs(&mut env, &paths);
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return -1;
    };
    let mut sink = JniSink::new(&mut env, listener);
    match lf_core::copymove::delete_paths(&targets, &cancel, &mut sink) {
        Ok(s) => (s.files_done & 0x7FFFFFFF) as jint,
        Err(Error::Cancelled) => -2,
        Err(e) => {
            map_error(&mut env, e);
            -1
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_mkdirs<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
    cancel_handle: jlong,
) -> jboolean {
    let p = PathBuf::from(rust_str(&mut env, &path));
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return 0;
    };
    match lf_core::copymove::mkdirs(&p, &cancel) {
        Ok(()) => 1,
        Err(Error::Cancelled) => 0,
        Err(e) => {
            map_error(&mut env, e);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_rename<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    src: JString<'local>,
    dst: JString<'local>,
    replace: jboolean,
    cancel_handle: jlong,
) -> jboolean {
    let s = PathBuf::from(rust_str(&mut env, &src));
    let d = PathBuf::from(rust_str(&mut env, &dst));
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return 0;
    };
    match lf_core::copymove::rename(&s, &d, replace != 0, &cancel) {
        Ok(()) => 1,
        Err(Error::Cancelled) => 0,
        Err(e) => {
            map_error(&mut env, e);
            0
        }
    }
}

// ---------------- search ----------------

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_searchFiles<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    root: JString<'local>,
    query: JString<'local>,
    mode: jint,
    include_hidden: jboolean,
    max_results: jint,
    cancel_handle: jlong,
    listener: JObject<'local>,
) -> jint {
    let root = PathBuf::from(rust_str(&mut env, &root));
    let query = rust_str(&mut env, &query);
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return -1;
    };
    let mut opts = lf_core::search::SearchOptions::new(
        &query,
        match mode {
            1 => lf_core::search::MatchMode::Wildcard,
            2 => lf_core::search::MatchMode::Extension,
            _ => lf_core::search::MatchMode::Substring,
        },
        cancel.clone(),
    );
    opts.include_hidden = include_hidden != 0;
    opts.max_results = max_results.max(1) as usize;

    struct JsSearch<'env, 'local, 'other> {
        env: &'env mut JNIEnv<'local>,
        listener: JObject<'other>,
        count: u64,
    }
    impl lf_core::search::SearchSink for JsSearch<'_, '_, '_> {
        fn found(&mut self, entry: &lf_core::entry::FileEntry) -> Result<()> {
            let p = jstr(self.env, &entry.path.to_string_lossy());
            let res = self.env.call_method(
                &self.listener,
                "onResult",
                "(Ljava/lang/String;ZJJ)Z",
                &[
                    JValue::Object(&p),
                    JValue::Bool(u8::from(entry.is_dir)),
                    JValue::Long(entry.size as i64),
                    JValue::Long(entry.mtime_ms as i64),
                ],
            );
            let keep = match res {
                Ok(v) => v.z().unwrap_or(false),
                Err(_) => {
                    let _ = self.env.exception_clear();
                    false
                }
            };
            self.count += 1;
            if keep {
                Ok(())
            } else {
                Err(Error::Cancelled)
            }
        }
    }

    let mut sink = JsSearch {
        env: &mut env,
        listener,
        count: 0,
    };
    let mut prog = lf_core::progress::NullSink;
    match lf_core::search::search(&root, &opts, &mut sink, &mut prog) {
        Ok(_) => (sink.count & 0x7FFFFFFF) as jint,
        Err(Error::Cancelled) => (sink.count & 0x7FFFFFFF) as jint, // stop requested: partial results are valid
        Err(e) => {
            map_error(&mut env, e);
            -1
        }
    }
}

// ---------------- hashing ----------------

fn parse_algo(env: &mut JNIEnv<'_>, algo: &str) -> Result<HashAlgo> {
    HashAlgo::parse(algo).map_err(|e| map_error(env, e))
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_hashFile<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
    algo: JString<'local>,
    cancel_handle: jlong,
) -> JString<'local> {
    let p = PathBuf::from(rust_str(&mut env, &path));
    let a = rust_str(&mut env, &algo);
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return JString::default();
    };
    let Ok(alg) = parse_algo(&mut env, &a) else {
        return JString::default();
    };
    match lf_core::hash::hash_file(&p, alg, &cancel) {
        Ok(hex) => jstr(&mut env, &hex),
        Err(Error::Cancelled) => JString::default(),
        Err(e) => {
            map_error(&mut env, e);
            JString::default()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_hashFiles<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    paths: JObjectArray<'local>,
    algo: JString<'local>,
    cancel_handle: jlong,
    listener: JObject<'local>,
) -> jint {
    let targets = to_pathbufs(&mut env, &paths);
    let a = rust_str(&mut env, &algo);
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return -1;
    };
    let Ok(alg) = parse_algo(&mut env, &a) else {
        return -1;
    };
    struct JsHash<'env, 'local, 'other> {
        env: &'env mut JNIEnv<'local>,
        listener: JObject<'other>,
    }
    impl lf_core::hash::HashSink for JsHash<'_, '_, '_> {
        fn on_hashed(&mut self, path: &std::path::Path, hex: String) -> Result<()> {
            let p = jstr(self.env, &path.to_string_lossy());
            let h = jstr(self.env, &hex);
            let res = self.env.call_method(
                &self.listener,
                "onHashed",
                "(Ljava/lang/String;Ljava/lang/String;)V",
                &[JValue::Object(&p), JValue::Object(&h)],
            );
            if res.is_err() {
                let _ = self.env.exception_clear();
                return Err(Error::Cancelled);
            }
            Ok(())
        }
        fn on_error(&mut self, path: &std::path::Path, message: String) -> Result<()> {
            let p = jstr(self.env, &path.to_string_lossy());
            let m = jstr(self.env, &message);
            let res = self.env.call_method(
                &self.listener,
                "onError",
                "(Ljava/lang/String;Ljava/lang/String;)V",
                &[JValue::Object(&p), JValue::Object(&m)],
            );
            if res.is_err() {
                let _ = self.env.exception_clear();
                return Err(Error::Cancelled);
            }
            Ok(())
        }
    }
    let mut sink = JsHash {
        env: &mut env,
        listener,
    };
    match lf_core::hash::hash_files(&targets, alg, &cancel, &mut sink) {
        Ok(()) => targets.len() as jint,
        Err(Error::Cancelled) => -2,
        Err(e) => {
            map_error(&mut env, e);
            -1
        }
    }
}

// ---------------- fd streams (SAF / MediaStore) ----------------

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_hashStreamFd<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    fd: jint,
    algo: JString<'local>,
    cancel_handle: jlong,
) -> JString<'local> {
    let a = rust_str(&mut env, &algo);
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return JString::default();
    };
    let Ok(alg) = parse_algo(&mut env, &a) else {
        return JString::default();
    };
    // Take ownership of the fd for the duration of the hash (Java keeps the
    // ParcelFileDescriptor open; we must NOT close it).
    let mut stream = unsafe { FdReader::new(fd) };
    match lf_core::hash::hash_stream(&mut stream, alg, &cancel) {
        Ok(hex) => jstr(&mut env, &hex),
        Err(Error::Cancelled) => JString::default(),
        Err(e) => {
            map_error(&mut env, e);
            JString::default()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_copyFdToFile<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    fd: jint,
    dest_path: JString<'local>,
    verify: jboolean,
    cancel_handle: jlong,
    listener: JObject<'local>,
) -> jlong {
    let dest = PathBuf::from(rust_str(&mut env, &dest_path));
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return -1;
    };
    let mut stream = unsafe { FdReader::new(fd) };
    // Stream fd → temp file in the destination directory, verify (optional),
    // then atomically rename onto dest. The fd stays owned by Java.
    fd_copy_to_path(&mut env, &mut stream, &dest, verify != 0, &cancel, listener)
}

/// Same as fd_copy_to_path but constructs the sink internally so `env` is
/// borrowed exactly once.
fn fd_copy_to_path<'local>(
    env: &mut JNIEnv<'local>,
    stream: &mut FdReader,
    dest: &PathBuf,
    verify: bool,
    cancel: &CancelToken,
    listener: JObject<'local>,
) -> jlong {
    use lf_core::copymove::crc32::Crc32;
    let mut sink = JniSink::new(env, listener);
    let dir = match dest.parent() {
        Some(d) => d.to_path_buf(),
        None => PathBuf::from("."),
    };
    let tmp = dir.join(format!(
        ".{}.lfdtmp",
        dest.file_name().unwrap_or_default().to_string_lossy()
    ));
    let mut src_crc = Crc32::new();
    let mut copied: u64 = 0;
    let mut out = match std::fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&tmp)
    {
        Ok(f) => f,
        Err(e) => {
            map_error(env, Error::io(e, &tmp));
            return -1;
        }
    };
    let mut buf = vec![0u8; lf_core::STREAM_BUF];
    loop {
        if cancel.check().is_err() {
            let _ = std::fs::remove_file(&tmp);
            return -2;
        }
        match stream.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => {
                src_crc.update(&buf[..n]);
                if out.write_all(&buf[..n]).is_err() {
                    let _ = std::fs::remove_file(&tmp);
                    map_error(env, Error::io(std::io::Error::last_os_error(), &tmp));
                    return -1;
                }
                copied += n as u64;
                if sink
                    .progress(&Stats {
                        files_done: 0,
                        files_total: 1,
                        bytes_done: copied,
                        bytes_total: 0,
                    })
                    .is_err()
                {
                    let _ = std::fs::remove_file(&tmp);
                    return -2;
                }
            }
            Err(e) => {
                let _ = std::fs::remove_file(&tmp);
                map_error(env, Error::io(e, dest));
                return -1;
            }
        }
    }
    if out.sync_data().is_err() {
        let _ = std::fs::remove_file(&tmp);
        map_error(env, Error::io(std::io::Error::last_os_error(), &tmp));
        return -1;
    }
    drop(out);
    if verify {
        let mut dst_crc = Crc32::new();
        match std::fs::File::open(&tmp) {
            Ok(mut f) => {
                let mut vbuf = vec![0u8; lf_core::STREAM_BUF];
                loop {
                    if cancel.check().is_err() {
                        let _ = std::fs::remove_file(&tmp);
                        return -2;
                    }
                    match f.read(&mut vbuf) {
                        Ok(0) => break,
                        Ok(n) => dst_crc.update(&vbuf[..n]),
                        Err(e) => {
                            let _ = std::fs::remove_file(&tmp);
                            map_error(env, Error::io(e, &tmp));
                            return -1;
                        }
                    }
                }
                if dst_crc.value() != src_crc.value() {
                    let _ = std::fs::remove_file(&tmp);
                    map_error(
                        env,
                        Error::io(
                            std::io::Error::other("destination verification failed"),
                            dest,
                        ),
                    );
                    return -1;
                }
            }
            Err(e) => {
                let _ = std::fs::remove_file(&tmp);
                map_error(env, Error::io(e, &tmp));
                return -1;
            }
        }
    }
    if std::fs::rename(&tmp, dest).is_err() {
        let _ = std::fs::remove_file(&tmp);
        map_error(env, Error::io(std::io::Error::last_os_error(), dest));
        return -1;
    }
    copied as jlong
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_copyPathToFd<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    src: JString<'local>,
    fd: jint,
    cancel_handle: jlong,
    listener: JObject<'local>,
) -> jlong {
    let p = PathBuf::from(rust_str(&mut env, &src));
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return -1;
    };
    let mut sink = JniSink::new(&mut env, listener);
    let mut f = match std::fs::File::open(&p) {
        Ok(f) => f,
        Err(e) => {
            map_error(&mut env, Error::io(e, &p));
            return -1;
        }
    };
    // Wrap write-side fd (do not close it — Java owns it).
    let mut out = unsafe { FdWriter::new(fd) };
    let mut buf = vec![0u8; lf_core::STREAM_BUF];
    let mut total: u64 = 0;
    let size = std::fs::metadata(&p).map(|m| m.len()).unwrap_or(0);
    loop {
        if cancel.check().is_err() {
            return -2;
        }
        match f.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => {
                if out.write_all(&buf[..n]).is_err() {
                    map_error(&mut env, Error::io(std::io::Error::last_os_error(), &p));
                    return -1;
                }
                total += n as u64;
                if sink
                    .progress(&Stats {
                        files_done: 0,
                        files_total: 1,
                        bytes_done: total,
                        bytes_total: size,
                    })
                    .is_err()
                {
                    return -2;
                }
            }
            Err(e) => {
                map_error(&mut env, Error::io(e, &p));
                return -1;
            }
        }
    }
    let _ = out.flush();
    total as jlong
}

use std::fs::File as FsFile;
use std::mem::ManuallyDrop;

/// Wrapper over a fd owned by Java (ParcelFileDescriptor). `ManuallyDrop`
/// guarantees we never close it: drop only forgets the wrapper.
struct FdReader {
    file: ManuallyDrop<FsFile>,
}

impl FdReader {
    /// # Safety
    /// `fd` must remain open and exclusively owned by Java for the wrapper's
    /// lifetime.
    unsafe fn new(fd: i32) -> Self {
        FdReader {
            file: ManuallyDrop::new(FsFile::from_raw_fd(fd)),
        }
    }
}

impl Read for FdReader {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        self.file.read(buf)
    }
}

struct FdWriter {
    file: ManuallyDrop<FsFile>,
}

impl FdWriter {
    /// # Safety
    /// `fd` must remain open and exclusively owned by Java for the wrapper's
    /// lifetime.
    unsafe fn new(fd: i32) -> Self {
        FdWriter {
            file: ManuallyDrop::new(FsFile::from_raw_fd(fd)),
        }
    }
}

impl std::io::Write for FdWriter {
    fn write(&mut self, buf: &[u8]) -> std::io::Result<usize> {
        self.file.write(buf)
    }
    fn flush(&mut self) -> std::io::Result<()> {
        Ok(())
    }
}
