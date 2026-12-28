//! Handle registries for cancel tokens and open text documents.
//! Slab-style indices (never raw pointers) so a stale handle can never
//! dereference freed memory.

use lf_core::cancel::CancelToken;
use lf_core::textdoc::TextDoc;
use std::sync::atomic::AtomicBool;
use std::sync::{Arc, Mutex, OnceLock};

struct Slab<T> {
    slots: Vec<Option<T>>,
}

impl<T> Slab<T> {
    fn new() -> Self {
        Slab { slots: Vec::new() }
    }

    fn insert(&mut self, value: T) -> i64 {
        for (i, slot) in self.slots.iter_mut().enumerate() {
            if slot.is_none() {
                *slot = Some(value);
                return i as i64;
            }
        }
        self.slots.push(Some(value));
        (self.slots.len() - 1) as i64
    }

    fn get(&mut self, id: i64) -> Option<&mut T> {
        if id < 0 {
            return None;
        }
        let idx = id as usize;
        self.slots.get_mut(idx).and_then(|s| s.as_mut())
    }

    fn take(&mut self, id: i64) -> Option<T> {
        if id < 0 {
            return None;
        }
        let idx = id as usize;
        self.slots.get_mut(idx).and_then(|s| s.take())
    }
}

fn cancels() -> &'static Mutex<Slab<Arc<AtomicBool>>> {
    static S: OnceLock<Mutex<Slab<Arc<AtomicBool>>>> = OnceLock::new();
    S.get_or_init(|| Mutex::new(Slab::new()))
}

fn texts() -> &'static Mutex<Slab<TextDoc>> {
    static S: OnceLock<Mutex<Slab<TextDoc>>> = OnceLock::new();
    S.get_or_init(|| Mutex::new(Slab::new()))
}

pub fn token_create() -> i64 {
    cancels()
        .lock()
        .unwrap()
        .insert(Arc::new(AtomicBool::new(false)))
}

pub fn token_get(id: i64) -> Option<CancelToken> {
    let mut slab = cancels().lock().unwrap();
    slab.get(id).map(|flag| CancelToken { flag: flag.clone() })
}

pub fn token_cancel(id: i64) {
    if let Some(t) = token_get(id) {
        t.cancel();
    }
}

pub fn token_destroy(id: i64) {
    cancels().lock().unwrap().take(id);
}

pub fn text_insert(doc: TextDoc) -> i64 {
    texts().lock().unwrap().insert(doc)
}

pub fn text_with<R>(id: i64, f: impl FnOnce(&mut TextDoc) -> R) -> Option<R> {
    let mut slab = texts().lock().unwrap();
    slab.get(id).map(f)
}

pub fn text_take(id: i64) -> Option<TextDoc> {
    texts().lock().unwrap().take(id)
}
