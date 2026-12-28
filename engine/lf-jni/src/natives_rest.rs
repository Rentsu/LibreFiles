//! Remaining natives: archives, text editor, hex editor, storage analysis,
//! duplicate finder, batch rename, APK inspection.

use crate::natives::{jstr, map_error, rust_str, throw_io, to_pathbufs, token, JniSink};
use jni::objects::{JByteArray, JClass, JIntArray, JObject, JObjectArray, JString, JValue};
use jni::sys::{jboolean, jint, jlong};
use jni::JNIEnv;
use lf_core::archive::{ArchiveFormat, ExtractOptions, Limits};
use lf_core::cancel::CancelToken;
use lf_core::error::{Error, Result};
use lf_core::progress::{ProgressSink, Stats};
use lf_core::textdoc::Newline;
use std::path::{Path, PathBuf};

/// Convert a JNI error into an engine error.
fn jerr<T>(r: jni::errors::Result<T>) -> Result<T> {
    r.map_err(|e| Error::invalid(e.to_string()))
}

fn int_array_4<'local>(env: &mut JNIEnv<'local>, v: [i32; 4]) -> Result<JIntArray<'local>> {
    let arr = jerr(env.new_int_array(4))?;
    jerr(env.set_int_array_region(&arr, 0, &v))?;
    Ok(arr)
}

// ---------------- archives ----------------

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_listArchive<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
    password_listener: JObject<'local>,
) -> JObjectArray<'local> {
    let p = PathBuf::from(rust_str(&mut env, &path));
    let arr = list_archive_impl(&mut env, &p, password_listener);
    arr.unwrap_or_default()
}

fn list_archive_impl<'local>(
    env: &mut JNIEnv<'local>,
    path: &Path,
    password_listener: JObject<'local>,
) -> Result<JObjectArray<'local>> {
    env.push_local_frame(64)
        .map_err(|_| Error::invalid("local frame"))?;
    let mut passwords = crate::natives::JniPasswords::new(env, password_listener);
    let result = lf_core::archive::list_archive(path, &mut passwords);
    match result {
        Ok(entries) => {
            let cls = env
                .find_class("io/librefiles/app/engine/ArchiveEntry")
                .map_err(|_| Error::invalid("ArchiveEntry class missing"))?;
            let arr = env
                .new_object_array(entries.len() as i32, &cls, JObject::default())
                .map_err(|_| Error::invalid("cannot allocate array"))?;
            for (i, e) in entries.iter().enumerate() {
                let name = jstr(env, &e.name);
                let obj = jerr(env.new_object(
                    &cls,
                    "(Ljava/lang/String;ZJJJZZZ)V",
                    &[
                        JValue::Object(&name),
                        JValue::Bool(u8::from(e.is_dir)),
                        JValue::Long(e.size as i64),
                        JValue::Long(e.compressed_size as i64),
                        JValue::Long(e.mtime_ms as i64),
                        JValue::Bool(u8::from(e.encrypted)),
                        JValue::Bool(u8::from(e.is_symlink)),
                        JValue::Bool(0),
                    ],
                ))?;
                let _ = env.set_object_array_element(&arr, i as i32, &obj);
            }
            let popped =
                unsafe { env.pop_local_frame(&arr) }.map_err(|_| Error::invalid("pop frame"))?;
            Ok(JObjectArray::from(popped))
        }
        Err(e) => {
            let _ = unsafe { env.pop_local_frame(&JObject::default()) };
            Err(map_error(env, e))
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_extractArchive<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
    dest_dir: JString<'local>,
    only: JObjectArray<'local>,
    cancel_handle: jlong,
    listener: JObject<'local>,
    conflict_listener: JObject<'local>,
    password_listener: JObject<'local>,
) -> JIntArray<'local> {
    let p = PathBuf::from(rust_str(&mut env, &path));
    let dest = PathBuf::from(rust_str(&mut env, &dest_dir));
    let only: Option<Vec<String>> = if only.is_null() {
        None
    } else {
        let n = env.get_array_length(&only).unwrap_or(0);
        let mut v = Vec::with_capacity(n as usize);
        for i in 0..n {
            let obj = env.get_object_array_element(&only, i).unwrap_or_default();
            let js = JString::from(obj);
            let s: Option<String> = env.get_string(&js).ok().map(|x| x.into());
            if let Some(sv) = s {
                v.push(sv);
            }
        }
        Some(v)
    };
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return JIntArray::default();
    };
    let mut ctx = crate::natives::CombinedCtx {
        env: &mut env,
        listener,
        conflict_listener,
        password_listener,
        sink_failed: false,
    };
    let result = run_extract(&p, dest, only, &cancel, &mut ctx);
    match result {
        Ok(r) => int_array_4(
            &mut env,
            [
                r.extracted_files.min(i32::MAX as u64) as i32,
                r.extracted_dirs.min(i32::MAX as u64) as i32,
                r.skipped_existing.min(i32::MAX as u64) as i32,
                r.skipped_encrypted.min(i32::MAX as u64) as i32,
            ],
        )
        .unwrap_or_default(),
        Err(Error::Cancelled) => JIntArray::default(), // no exception; Java sees cancel
        Err(e) => {
            map_error(&mut env, e);
            JIntArray::default()
        }
    }
}

fn run_extract(
    p: &Path,
    dest: PathBuf,
    only: Option<Vec<String>>,
    cancel: &CancelToken,
    ui: &mut crate::natives::CombinedCtx<'_, '_, '_>,
) -> Result<lf_core::archive::ExtractReport> {
    let opts = ExtractOptions {
        dest_dir: dest,
        only,
        limits: Limits::default(),
        preserve_mtime: true,
        cancel,
        ui,
    };
    lf_core::archive::extract_archive(p, opts)
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_createZip<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    srcs: JObjectArray<'local>,
    dest: JString<'local>,
    level: jint,
    password: JString<'local>,
    cancel_handle: jlong,
    listener: JObject<'local>,
    conflict_listener: JObject<'local>,
) -> JIntArray<'local> {
    create_archive_native(
        &mut env,
        ArchiveFormat::Zip,
        srcs,
        dest,
        level,
        password,
        cancel_handle,
        listener,
        conflict_listener,
    )
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_createTarGz<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    srcs: JObjectArray<'local>,
    dest: JString<'local>,
    level: jint,
    password: JString<'local>,
    cancel_handle: jlong,
    listener: JObject<'local>,
    conflict_listener: JObject<'local>,
) -> JIntArray<'local> {
    create_archive_native(
        &mut env,
        ArchiveFormat::TarGz,
        srcs,
        dest,
        level,
        password,
        cancel_handle,
        listener,
        conflict_listener,
    )
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_create7z<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    srcs: JObjectArray<'local>,
    dest: JString<'local>,
    level: jint,
    password: JString<'local>,
    cancel_handle: jlong,
    listener: JObject<'local>,
    conflict_listener: JObject<'local>,
) -> JIntArray<'local> {
    create_archive_native(
        &mut env,
        ArchiveFormat::SevenZ,
        srcs,
        dest,
        level,
        password,
        cancel_handle,
        listener,
        conflict_listener,
    )
}

#[allow(clippy::too_many_arguments)]
fn create_archive_native<'local>(
    env: &mut JNIEnv<'local>,
    format: ArchiveFormat,
    srcs: JObjectArray<'local>,
    dest: JString<'local>,
    level: jint,
    password: JString<'local>,
    cancel_handle: jlong,
    listener: JObject<'local>,
    conflict_listener: JObject<'local>,
) -> JIntArray<'local> {
    let sources = to_pathbufs(env, &srcs);
    let d = PathBuf::from(rust_str(env, &dest));
    let pw = {
        let s: Option<String> = env.get_string(&password).ok().map(|x| x.into());
        s.filter(|x| !x.is_empty())
    };
    let Ok(cancel) = token(env, cancel_handle) else {
        throw_io(env, "invalid cancel token");
        return JIntArray::default();
    };
    let mut ctx = crate::natives::CombinedCtx {
        env,
        listener,
        conflict_listener,
        password_listener: JObject::default(),
        sink_failed: false,
    };
    let r = lf_core::archive::create_archive(
        format,
        &sources,
        &d,
        level.clamp(0, 9) as u8,
        pw.as_deref(),
        &cancel,
        &mut ctx,
    );
    match r {
        Ok(s) => int_array_4(
            env,
            [
                s.files_done.min(i32::MAX as u64) as i32,
                s.dirs_done.min(i32::MAX as u64) as i32,
                s.bytes_done.min(i32::MAX as u64) as i32,
                0,
            ],
        )
        .unwrap_or_default(),
        Err(Error::Cancelled) => JIntArray::default(),
        Err(e) => {
            map_error(env, e);
            JIntArray::default()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_verifyArchive<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
    password: JString<'local>,
) -> JIntArray<'local> {
    let p = PathBuf::from(rust_str(&mut env, &path));
    let pw = {
        let s: Option<String> = env.get_string(&password).ok().map(|x| x.into());
        s.filter(|x| !x.is_empty())
    };
    match lf_core::archive::zipwrite::verify_integrity(&p, pw.as_deref()) {
        Ok((checked, failed)) => int_array_4(
            &mut env,
            [
                checked.min(i32::MAX as u64) as i32,
                failed.min(i32::MAX as u64) as i32,
                0,
                0,
            ],
        )
        .unwrap_or_default(),
        Err(e) => {
            map_error(&mut env, e);
            JIntArray::default()
        }
    }
}

// ---------------- storage analysis + duplicates ----------------

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_analyzeStorage<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    root: JString<'local>,
    cancel_handle: jlong,
    listener: JObject<'local>,
) -> JObjectArray<'local> {
    let r = PathBuf::from(rust_str(&mut env, &root));
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return JObjectArray::default();
    };
    let mut sink = JniSink::new(&mut env, listener);
    let result = lf_core::analyze::analyze(&r, &cancel, &mut sink);
    match result {
        Ok(a) => analyze_to_java(&mut env, &a),
        Err(Error::Cancelled) => JObjectArray::default(),
        Err(e) => {
            map_error(&mut env, e);
            JObjectArray::default()
        }
    }
}

fn analyze_to_java<'local>(
    env: &mut JNIEnv<'local>,
    a: &lf_core::analyze::Analysis,
) -> JObjectArray<'local> {
    let str_class = env.find_class("java/lang/String").unwrap_or_default();
    let mut elements: Vec<JObject<'local>> = Vec::new();
    let box_long = |env: &mut JNIEnv<'local>, v: u64| -> JObject<'local> {
        let arr = env.new_long_array(1).unwrap_or_default();
        let _ = env.set_long_array_region(&arr, 0, &[v as jlong]);
        JObject::from(arr)
    };
    elements.push(box_long(env, a.total_files));
    elements.push(box_long(env, a.total_dirs));
    elements.push(box_long(env, a.total_bytes));

    // extensions: name[], count[], size[]
    let n = a.extensions.len() as i32;
    let names = env
        .new_object_array(n, &str_class, JObject::default())
        .unwrap_or_default();
    let counts = env.new_long_array(n).unwrap_or_default();
    let sizes = env.new_long_array(n).unwrap_or_default();
    for (i, e) in a.extensions.iter().enumerate() {
        let s = jstr(env, &e.ext);
        let _ = env.set_object_array_element(&names, i as i32, &s);
        let _ = env.set_long_array_region(&counts, i as i32, &[e.count as jlong]);
        let _ = env.set_long_array_region(&sizes, i as i32, &[e.size as jlong]);
    }
    elements.push(JObject::from(names));
    elements.push(JObject::from(counts));
    elements.push(JObject::from(sizes));

    // largest
    let n = a.largest.len() as i32;
    let paths = env
        .new_object_array(n, &str_class, JObject::default())
        .unwrap_or_default();
    let sizes = env.new_long_array(n).unwrap_or_default();
    for (i, (p, sz)) in a.largest.iter().enumerate() {
        let s = jstr(env, &p.to_string_lossy());
        let _ = env.set_object_array_element(&paths, i as i32, &s);
        let _ = env.set_long_array_region(&sizes, i as i32, &[*sz as jlong]);
    }
    elements.push(JObject::from(paths));
    elements.push(JObject::from(sizes));

    // children
    let n = a.children.len() as i32;
    let paths = env
        .new_object_array(n, &str_class, JObject::default())
        .unwrap_or_default();
    let bytes = env.new_long_array(n).unwrap_or_default();
    let files = env.new_long_array(n).unwrap_or_default();
    for (i, (p, b, f)) in a.children.iter().enumerate() {
        let s = jstr(env, &p.to_string_lossy());
        let _ = env.set_object_array_element(&paths, i as i32, &s);
        let _ = env.set_long_array_region(&bytes, i as i32, &[*b as jlong]);
        let _ = env.set_long_array_region(&files, i as i32, &[*f as jlong]);
    }
    elements.push(JObject::from(paths));
    elements.push(JObject::from(bytes));
    elements.push(JObject::from(files));

    let obj_class = env.find_class("java/lang/Object").unwrap_or_default();
    let arr = env
        .new_object_array(elements.len() as i32, &obj_class, JObject::default())
        .unwrap_or_default();
    for (i, e) in elements.iter().enumerate() {
        let _ = env.set_object_array_element(&arr, i as i32, e);
    }
    arr
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_findDuplicates<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    roots: JObjectArray<'local>,
    cancel_handle: jlong,
    listener: JObject<'local>,
) -> JObjectArray<'local> {
    let rs = to_pathbufs(&mut env, &roots);
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return JObjectArray::default();
    };
    let mut sink = JniSink::new(&mut env, listener);
    let result =
        lf_core::dups::find_duplicates(&rs, &lf_core::dups::DupOptions::new(cancel), &mut sink);
    match result {
        Ok(groups) => {
            let str_class = env.find_class("java/lang/String").unwrap_or_default();
            let arr = env
                .new_object_array(groups.len() as i32, &str_class, JObject::default())
                .unwrap_or_default();
            for (i, g) in groups.iter().enumerate() {
                let mut text = format!("{}\u{0001}{}", g.size, g.hash);
                for p in &g.paths {
                    text.push('\u{0001}');
                    text.push_str(&p.to_string_lossy());
                }
                let s = jstr(&mut env, &text);
                let _ = env.set_object_array_element(&arr, i as i32, &s);
            }
            arr
        }
        Err(Error::Cancelled) => JObjectArray::default(),
        Err(e) => {
            map_error(&mut env, e);
            JObjectArray::default()
        }
    }
}

// ---------------- text editor ----------------

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_openText<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
    cancel_handle: jlong,
) -> jlong {
    let p = PathBuf::from(rust_str(&mut env, &path));
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return -1;
    };
    match lf_core::textdoc::TextDoc::open(&p, &cancel) {
        Ok(doc) => crate::registry::text_insert(doc),
        Err(Error::Cancelled) => -1,
        Err(e) => {
            map_error(&mut env, e);
            -1
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_textInfo<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) -> JObjectArray<'local> {
    let info = crate::registry::text_with(handle, |doc| {
        (
            doc.encoding.clone(),
            doc.has_bom,
            match doc.newline {
                Newline::Lf => "LF",
                Newline::Crlf => "CRLF",
                Newline::Cr => "CR",
            }
            .to_string(),
            doc.on_disk_size,
            doc.dirty,
        )
    });
    let Some((encoding, bom, newline, size, dirty)) = info else {
        return JObjectArray::default();
    };
    let obj_class = env.find_class("java/lang/Object").unwrap_or_default();
    let arr = env
        .new_object_array(5, &obj_class, JObject::default())
        .unwrap_or_default();
    let e = jstr(&mut env, &encoding);
    let nl = jstr(&mut env, &newline);
    let bool_cls = env.find_class("java/lang/Boolean").unwrap_or_default();
    let bom_obj = env
        .new_object(&bool_cls, "(Z)V", &[JValue::Bool(u8::from(bom))])
        .unwrap_or_default();
    let dirty_obj = env
        .new_object(&bool_cls, "(Z)V", &[JValue::Bool(u8::from(dirty))])
        .unwrap_or_default();
    let long_cls = env.find_class("java/lang/Long").unwrap_or_default();
    let size_obj = env
        .new_object(&long_cls, "(J)V", &[JValue::Long(size as jlong)])
        .unwrap_or_default();
    let _ = env.set_object_array_element(&arr, 0, &e);
    let _ = env.set_object_array_element(&arr, 1, &bom_obj);
    let _ = env.set_object_array_element(&arr, 2, &nl);
    let _ = env.set_object_array_element(&arr, 3, &size_obj);
    let _ = env.set_object_array_element(&arr, 4, &dirty_obj);
    arr
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_readText<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) -> JString<'local> {
    let content = crate::registry::text_with(handle, |doc| doc.content.clone());
    match content {
        Some(c) => jstr(&mut env, &c),
        None => JString::default(),
    }
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_setText<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    content: JString<'local>,
) {
    let c = rust_str(&mut env, &content);
    crate::registry::text_with(handle, |doc| doc.set_content(c));
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_saveText<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    encoding: JString<'local>,
    newline: JString<'local>,
    keep_bom: jboolean,
    keep_backup: jboolean,
    cancel_handle: jlong,
) {
    let enc: Option<String> = {
        let s: Option<String> = env.get_string(&encoding).ok().map(|x| x.into());
        s.filter(|x| !x.is_empty())
    };
    let nl = {
        let s: Option<String> = env.get_string(&newline).ok().map(|x| x.into());
        s.filter(|x| !x.is_empty())
    };
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return;
    };
    let result = crate::registry::text_with(handle, |doc| {
        doc.save(
            enc.as_deref(),
            nl.as_deref().map(|n| match n {
                "CRLF" => Newline::Crlf,
                "CR" => Newline::Cr,
                _ => Newline::Lf,
            }),
            Some(keep_bom != 0),
            keep_backup != 0,
            &cancel,
        )
    });
    if let Some(Err(Error::Cancelled)) = result {
        return;
    }
    if let Some(Err(e)) = result {
        map_error(&mut env, e);
    }
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_closeText<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    let _ = crate::registry::text_take(handle);
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_readTextPage<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
    encoding: JString<'local>,
    offset: jlong,
    max_bytes: jint,
    cancel_handle: jlong,
) -> JObjectArray<'local> {
    let p = PathBuf::from(rust_str(&mut env, &path));
    let enc: Option<String> = {
        let s: Option<String> = env.get_string(&encoding).ok().map(|x| x.into());
        s.filter(|x| !x.is_empty())
    };
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return JObjectArray::default();
    };
    match lf_core::textdoc::read_text_page(
        &p,
        enc.as_deref(),
        offset as u64,
        max_bytes.max(1) as u32,
        &cancel,
    ) {
        Ok(page) => {
            let obj_class = env.find_class("java/lang/Object").unwrap_or_default();
            let arr = env
                .new_object_array(4, &obj_class, JObject::default())
                .unwrap_or_default();
            let text = jstr(&mut env, &page.text);
            let _ = env.set_object_array_element(&arr, 0, &text);
            let long_cls = env.find_class("java/lang/Long").unwrap_or_default();
            let next = env
                .new_object(
                    &long_cls,
                    "(J)V",
                    &[JValue::Long(page.next_offset as jlong)],
                )
                .unwrap_or_default();
            let size_obj = env
                .new_object(&long_cls, "(J)V", &[JValue::Long(page.file_size as jlong)])
                .unwrap_or_default();
            let bool_cls = env.find_class("java/lang/Boolean").unwrap_or_default();
            let eof_obj = env
                .new_object(&bool_cls, "(Z)V", &[JValue::Bool(u8::from(page.eof))])
                .unwrap_or_default();
            let _ = env.set_object_array_element(&arr, 1, &next);
            let _ = env.set_object_array_element(&arr, 2, &eof_obj);
            let _ = env.set_object_array_element(&arr, 3, &size_obj);
            arr
        }
        Err(Error::Cancelled) => JObjectArray::default(),
        Err(e) => {
            map_error(&mut env, e);
            JObjectArray::default()
        }
    }
}

// ---------------- hex editor ----------------

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_readHexPage<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
    offset: jlong,
    len: jint,
    cancel_handle: jlong,
) -> JByteArray<'local> {
    let p = PathBuf::from(rust_str(&mut env, &path));
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return JByteArray::default();
    };
    match lf_core::hex::read_page(&p, offset.max(0) as u64, len.max(0) as u32, &cancel) {
        Ok(bytes) => env.byte_array_from_slice(&bytes).unwrap_or_default(),
        Err(Error::Cancelled) => JByteArray::default(),
        Err(e) => {
            map_error(&mut env, e);
            JByteArray::default()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_writeHexBytes<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
    offset: jlong,
    data: JByteArray<'local>,
    make_backup: jboolean,
    cancel_handle: jlong,
) -> jlong {
    let p = PathBuf::from(rust_str(&mut env, &path));
    let bytes = env.convert_byte_array(&data).unwrap_or_default();
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return -1;
    };
    let backup_result = if make_backup != 0 {
        lf_core::hex::make_backup(&p)
    } else {
        Ok(None)
    };
    match backup_result {
        Ok(_) => {}
        Err(Error::Cancelled) => return -2,
        Err(e) => {
            map_error(&mut env, e);
            return -1;
        }
    }
    match lf_core::hex::write_bytes(&p, offset.max(0) as u64, &bytes, &cancel) {
        Ok(n) => n as jlong,
        Err(Error::Cancelled) => -2,
        Err(e) => {
            map_error(&mut env, e);
            -1
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_hexSearch<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
    pattern: JByteArray<'local>,
    max: jint,
    cancel_handle: jlong,
) -> JByteArray<'local> {
    let p = PathBuf::from(rust_str(&mut env, &path));
    let needle = env.convert_byte_array(&pattern).unwrap_or_default();
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return JByteArray::default();
    };
    let mut sink = lf_core::progress::NullSink;
    match lf_core::hex::search(&p, &needle, max.clamp(1, 4096) as usize, &cancel, &mut sink) {
        Ok(hits) => {
            let bytes: Vec<u8> = hits.iter().flat_map(|h| h.to_le_bytes()).collect();
            env.byte_array_from_slice(&bytes).unwrap_or_default()
        }
        Err(Error::Cancelled) => JByteArray::default(),
        Err(e) => {
            map_error(&mut env, e);
            JByteArray::default()
        }
    }
}

// ---------------- encoding / batch rename ----------------

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_detectEncoding<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
) -> JString<'local> {
    let p = PathBuf::from(rust_str(&mut env, &path));
    match std::fs::File::open(&p) {
        Ok(f) => {
            let mut head = Vec::with_capacity(64 * 1024);
            use std::io::Read;
            let _ = f.take(64 * 1024).read_to_end(&mut head);
            let det = lf_core::encoding::detect(&head);
            jstr(&mut env, &det.name())
        }
        Err(e) => {
            map_error(&mut env, Error::io(e, &p));
            JString::default()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_renamePreview<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    dir: JString<'local>,
    names: JObjectArray<'local>,
    find: JString<'local>,
    replace: JString<'local>,
    case_sensitive: jboolean,
    prefix: JString<'local>,
    suffix: JString<'local>,
    renumber_pattern: JString<'local>,
    renumber_start: jint,
    renumber_step: jint,
    renumber_width: jint,
    new_extension: JString<'local>,
    lowercase: jboolean,
    uppercase: jboolean,
    insert_pos: jint,
    insert_text: JString<'local>,
) -> JObjectArray<'local> {
    let d = PathBuf::from(rust_str(&mut env, &dir));
    let n_names = env.get_array_length(&names).unwrap_or(0);
    let mut list = Vec::with_capacity(n_names as usize);
    for i in 0..n_names {
        let obj = env.get_object_array_element(&names, i).unwrap_or_default();
        let js = JString::from(obj);
        let s: Option<String> = env.get_string(&js).ok().map(|x| x.into());
        if let Some(sv) = s {
            list.push(sv);
        }
    }
    let find_s = rust_str(&mut env, &find);
    let replace_s = rust_str(&mut env, &replace);
    let prefix_s = rust_str(&mut env, &prefix);
    let suffix_s = rust_str(&mut env, &suffix);
    let renum_s = rust_str(&mut env, &renumber_pattern);
    let ext_s = rust_str(&mut env, &new_extension);
    let insert_s = rust_str(&mut env, &insert_text);

    let rules = lf_core::batchrename::RenameRules {
        find: find_s,
        replace: replace_s,
        case_sensitive: case_sensitive != 0,
        prefix: prefix_s,
        suffix: suffix_s,
        renumber: if renum_s.is_empty() {
            None
        } else {
            Some(lf_core::batchrename::Renumber {
                start: renumber_start.max(0) as u64,
                step: renumber_step.max(0) as u64,
                width: renumber_width.clamp(1, 10) as u8,
            })
        },
        renumber_pattern: if renum_s.is_empty() {
            None
        } else {
            Some(renum_s)
        },
        new_extension: if ext_s.is_empty() { None } else { Some(ext_s) },
        lowercase: lowercase != 0,
        uppercase: uppercase != 0,
        insert_at: if insert_s.is_empty() {
            None
        } else {
            Some((insert_pos.max(0) as usize, insert_s))
        },
    };
    let previews = lf_core::batchrename::preview(&d, &list, &rules);
    let str_class = env.find_class("java/lang/String").unwrap_or_default();
    let inner_class = env.find_class("[Ljava/lang/String;").unwrap_or_default();
    let arr = env
        .new_object_array(previews.len() as i32, &inner_class, JObject::default())
        .unwrap_or_default();
    for (i, p) in previews.iter().enumerate() {
        let row = env
            .new_object_array(3, &str_class, JObject::default())
            .unwrap_or_default();
        let old = jstr(&mut env, &p.old_path.to_string_lossy());
        let new = jstr(&mut env, &p.new_path.to_string_lossy());
        let problem = jstr(&mut env, p.problem.as_deref().unwrap_or(""));
        let _ = env.set_object_array_element(&row, 0, &old);
        let _ = env.set_object_array_element(&row, 1, &new);
        let _ = env.set_object_array_element(&row, 2, &problem);
        let _ = env.set_object_array_element(&arr, i as i32, &row);
    }
    arr
}

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_renameApply<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    old_paths: JObjectArray<'local>,
    new_paths: JObjectArray<'local>,
    cancel_handle: jlong,
    listener: JObject<'local>,
) -> JObjectArray<'local> {
    let olds = to_pathbufs(&mut env, &old_paths);
    let news = to_pathbufs(&mut env, &new_paths);
    let Ok(cancel) = token(&mut env, cancel_handle) else {
        throw_io(&mut env, "invalid cancel token");
        return JObjectArray::default();
    };
    let mut failures: Vec<String> = Vec::new();
    let mut renamed = 0u64;
    for (i, (o, n)) in olds.iter().zip(news.iter()).enumerate() {
        if cancel.check().is_err() {
            break;
        }
        if o == n {
            continue;
        }
        if n.symlink_metadata().is_ok() {
            failures.push(format!("{}\u{0001}target exists", o.to_string_lossy()));
            continue;
        }
        match std::fs::rename(o, n) {
            Ok(()) => renamed += 1,
            Err(e) => failures.push(format!("{}\u{0001}{}", o.to_string_lossy(), e)),
        }
        let _ = i;
    }
    let mut sink = JniSink::new(&mut env, listener);
    let _ = sink.progress(&Stats {
        files_done: renamed,
        files_total: renamed + failures.len() as u64,
        ..Default::default()
    });
    let str_class = env.find_class("java/lang/String").unwrap_or_default();
    let arr = env
        .new_object_array(failures.len() as i32, &str_class, JObject::default())
        .unwrap_or_default();
    for (i, f) in failures.iter().enumerate() {
        let s = jstr(&mut env, f);
        let _ = env.set_object_array_element(&arr, i as i32, &s);
    }
    arr
}

// ---------------- APK inspection ----------------

#[no_mangle]
pub extern "system" fn Java_io_librefiles_app_engine_NativeEngine_apkInspect<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    apk_path: JString<'local>,
) -> JObjectArray<'local> {
    let p = PathBuf::from(rust_str(&mut env, &apk_path));
    match apk_inspect_impl(&mut env, &p) {
        Ok(a) => a,
        Err(e) => {
            map_error(&mut env, e);
            JObjectArray::default()
        }
    }
}

fn apk_inspect_impl<'local>(env: &mut JNIEnv<'local>, p: &Path) -> Result<JObjectArray<'local>> {
    // Read the manifest from the zip (bounded), parse AXML.
    let f = std::fs::File::open(p).map_err(|e| Error::io(e, p))?;
    let mut archive = zip_archive(f)?;
    let manifest_bytes = {
        let mut mf = archive
            .by_name("AndroidManifest.xml")
            .map_err(|_| Error::Format("AndroidManifest.xml missing".into()))?;
        if mf.size() > 4 * 1024 * 1024 {
            return Err(Error::Format("manifest too large".into()));
        }
        let mut buf = Vec::with_capacity(mf.size() as usize);
        std::io::Read::read_to_end(&mut mf, &mut buf)
            .map_err(|e| Error::io(e, Path::new("<manifest>")))?;
        buf
    };
    let info = lf_core::apk::manifest(&manifest_bytes)?;

    // Collect ABIs and signature entries from the zip directory.
    let mut abis: Vec<String> = Vec::new();
    let mut sig_entries: Vec<String> = Vec::new();
    for i in 0..archive.len() {
        let name = archive.by_index_raw(i)?.name().to_string();
        if let Some(rest) = name.strip_prefix("lib/") {
            if let Some(abi) = rest.split('/').next() {
                if !abis.contains(&abi.to_string()) {
                    abis.push(abi.to_string());
                }
            }
        }
        if name.starts_with("META-INF/") {
            let lower = name.to_lowercase();
            if lower.ends_with(".rsa") || lower.ends_with(".dsa") || lower.ends_with(".ec") {
                sig_entries.push(name);
            }
        }
    }
    // Integrity: verify every CRC via full stream read (bounded per entry by
    // the zip crate reading; total bounded by Limits::max_total_bytes).
    let mut total_ok = 0u64;
    let mut total_bad = 0u64;
    for i in 0..archive.len() {
        let mut file = archive.by_index(i)?;
        if file.is_dir() {
            continue;
        }
        if file.size() > 512 * 1024 * 1024 {
            total_bad += 1; // skip verification of giant entries, count as unverified
            continue;
        }
        let mut sink = [0u8; 65536];
        let mut ok = true;
        loop {
            match std::io::Read::read(&mut file, &mut sink) {
                Ok(0) => break,
                Ok(_) => continue,
                Err(_) => {
                    ok = false;
                    break;
                }
            }
        }
        if ok {
            total_ok += 1;
        } else {
            total_bad += 1;
        }
    }

    // Build result Object[]:
    // 0: HashMap<String,String> basics
    // 1: String[] permissions
    // 2: String[] components ("kind:name")
    // 3: String[] abis
    // 4: String[] sigEntries
    // 5: Long[2] {crcOk, crcBad}
    let map = env
        .new_object("java/util/HashMap", "()V", &[])
        .map_err(|_| Error::invalid("HashMap"))?;
    let put = |env: &mut JNIEnv<'local>, map: &JObject<'local>, k: &str, v: &str| -> Result<()> {
        let k = jstr(env, k);
        let v = jstr(env, v);
        let _ = jerr(env.call_method(
            map,
            "put",
            "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
            &[JValue::Object(&k), JValue::Object(&v)],
        ))?;
        Ok(())
    };
    put(env, &map, "package", &info.package)?;
    put(env, &map, "versionCode", &info.version_code)?;
    put(env, &map, "versionName", &info.version_name)?;
    put(env, &map, "minSdk", &info.min_sdk)?;
    put(env, &map, "targetSdk", &info.target_sdk)?;
    put(env, &map, "compileSdk", &info.compile_sdk)?;
    put(env, &map, "label", &info.label)?;
    put(env, &map, "icon", &info.icon)?;
    put(
        env,
        &map,
        "debuggable",
        if info.debuggable { "true" } else { "false" },
    )?;
    put(
        env,
        &map,
        "allowBackup",
        if info.allow_backup { "true" } else { "false" },
    )?;

    let str_class = env.find_class("java/lang/String").unwrap_or_default();
    let mk_arr = |env: &mut JNIEnv<'local>, items: &[String]| -> JObjectArray<'local> {
        let arr = env
            .new_object_array(items.len() as i32, &str_class, JObject::default())
            .unwrap_or_default();
        for (i, s) in items.iter().enumerate() {
            let js = jstr(env, s);
            let _ = env.set_object_array_element(&arr, i as i32, &js);
        }
        arr
    };
    let perms = mk_arr(env, &info.permissions);
    let mut comps: Vec<String> = Vec::new();
    for a in &info.activities {
        comps.push(format!("activity:{a}"));
    }
    for s in &info.services {
        comps.push(format!("service:{s}"));
    }
    for r in &info.receivers {
        comps.push(format!("receiver:{r}"));
    }
    for pr in &info.providers {
        comps.push(format!("provider:{pr}"));
    }
    let comps_arr = mk_arr(env, &comps);
    let abis_arr = mk_arr(env, &abis);
    let sigs_arr = mk_arr(env, &sig_entries);
    let crc = env.new_long_array(2).unwrap_or_default();
    let _ = env.set_long_array_region(&crc, 0, &[total_ok as jlong, total_bad as jlong]);

    let obj_class = env.find_class("java/lang/Object").unwrap_or_default();
    let out = env
        .new_object_array(6, &obj_class, JObject::default())
        .unwrap_or_default();
    let _ = env.set_object_array_element(&out, 0, &map);
    let _ = env.set_object_array_element(&out, 1, &perms);
    let _ = env.set_object_array_element(&out, 2, &comps_arr);
    let _ = env.set_object_array_element(&out, 3, &abis_arr);
    let _ = env.set_object_array_element(&out, 4, &sigs_arr);
    let _ = env.set_object_array_element(&out, 5, &crc);
    Ok(out)
}

use lf_core::archive::zipread::ZipArchive;

fn zip_archive(f: std::fs::File) -> Result<ZipArchive<std::fs::File>> {
    lf_core::archive::zipread::open_archive_handle(f)
}
