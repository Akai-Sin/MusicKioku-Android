//! Host-free QuickJS execution foundation.
//! Mirrors the pinned desktop runtime's Runtime/Context/interrupt mechanism.
//! No loader, privileged host function, filesystem, HTTP or package activation.
//! Bounded pure codec callbacks do not access host data.
//! A VM is fresh for each invocation. This is not an OS security boundary.
use rquickjs::{Context, Runtime};
use sha2::{Digest, Sha256};
use sha1::Sha1;
use md5::Md5;
use hmac::{Hmac, Mac};
use base64::{Engine as _, engine::general_purpose::{STANDARD, STANDARD_NO_PAD}};
use std::time::{Duration, Instant};
use std::sync::{Arc, Mutex, atomic::{AtomicBool, Ordering}};

const HEAP_LIMIT: usize = 16 * 1024 * 1024;
const STACK_LIMIT: usize = 256 * 1024;
const SCRIPT_LIMIT: usize = 4 * 1024 * 1024;
const RESULT_LIMIT: usize = 64 * 1024;
const MAX_TIME: Duration = Duration::from_secs(2);

#[derive(Debug, PartialEq, Eq)]
pub(crate) enum VmError {
    InvalidInput,
    Init,
    Execution,
    Deadline,
    Cancelled,
    ResultTooLarge,
}

#[allow(dead_code)]
pub(crate) fn evaluate_string(script: &str, budget: Duration) -> Result<String, VmError> {
    if script.is_empty() || script.len() > SCRIPT_LIMIT || budget.is_zero() || budget > MAX_TIME {
        return Err(VmError::InvalidInput);
    }
    let start = Instant::now();
    let runtime = Runtime::new().map_err(|_| VmError::Init)?;
    runtime.set_memory_limit(HEAP_LIMIT);
    runtime.set_max_stack_size(STACK_LIMIT);
    runtime.set_interrupt_handler(Some(Box::new(move || start.elapsed() >= budget)));
    let context = Context::full(&runtime).map_err(|_| VmError::Init)?;
    // No host bindings or modules; accept only a string result. Do not drain
    // the pending promise job queue or stringify arbitrary objects.
    let result = context.with(|ctx| ctx.eval::<String, _>(script));
    if start.elapsed() >= budget {
        return Err(VmError::Deadline);
    }
    let value = result.map_err(|_| VmError::Execution)?;
    if value.len() > RESULT_LIMIT {
        return Err(VmError::ResultTooLarge);
    }
    Ok(value)
}

// Pure bounded codecs mirror desktop UTF-8 and raw-byte helpers. No I/O,
// credentials, ambient application data or new dependencies.
fn diagnostic_base64_encode(input: String, raw: bool) -> String {
    if input.len() > RESULT_LIMIT { return String::new(); }
    let encoded = if raw {
        let bytes: Vec<u8> = input.chars().map(|c| c as u8).collect();
        STANDARD.encode(bytes)
    } else { STANDARD.encode(input.as_bytes()) };
    if encoded.len() > RESULT_LIMIT { String::new() } else { encoded }
}

fn diagnostic_base64_decode(input: String, raw: bool) -> String {
    if input.len() > RESULT_LIMIT { return String::new(); }
    let clean: String = input.chars().filter(|c| !c.is_whitespace()).collect();
    let decoded = STANDARD.decode(&clean).or_else(|_| {
        let normalized = clean.replace('-', "+").replace('_', "/");
        STANDARD_NO_PAD.decode(normalized.trim_end_matches('='))
    });
    let Ok(bytes) = decoded else { return String::new(); };
    let value: String = if raw { bytes.into_iter().map(char::from).collect() }
        else { String::from_utf8_lossy(&bytes).into_owned() };
    if value.len() > RESULT_LIMIT { String::new() } else { value }
}

// Compatibility hashes only; MD5/SHA-1 are not used for security decisions.
// Pure callbacks accept only supplied UTF-8 strings, with a per-call bound.
// Never access Keystore, account tokens, network or host data.
fn diagnostic_hash(algorithm: String, input: String) -> String {
    if input.len() > RESULT_LIMIT { return String::new(); }
    match algorithm.as_str() {
        "md5" => format!("{:x}", Md5::digest(input.as_bytes())),
        "sha1" => format!("{:x}", Sha1::digest(input.as_bytes())),
        "sha256" => format!("{:x}", Sha256::digest(input.as_bytes())),
        _ => String::new(),
    }
}

fn diagnostic_hmac_sha256(key: String, message: String) -> String {
    if key.len() > RESULT_LIMIT || message.len() > RESULT_LIMIT { return String::new(); }
    let Ok(mut mac) = <Hmac<Sha256> as Mac>::new_from_slice(key.as_bytes()) else {
        return String::new();
    };
    mac.update(message.as_bytes());
    format!("{:x}", mac.finalize().into_bytes())
}

// A deliberately narrow subset of the pinned desktop prelude: provide(name, fn),
// provide(map), onProvide, and dot/dash alias lookup. Optional synthetic invocation.
// Keep the checker as a Rust-owned function; script cannot replace it via globals.
const REGISTRATION_PRELUDE: &str = r#"
(function (storageEnabled, snapshot, settingsEnabled, configuration, settingsWritable, codecs) {
    // Capture private Rust callbacks before executing extension code.
    const encode64 = codecs.encode64;
    const decode64 = codecs.decode64;
    const hash = codecs.hash;
    const hmacSha256 = codecs.hmacSha256;
    const providers = Object.create(null);
    const keys = Object.keys;
    const stringify = JSON.stringify;
    const parse = JSON.parse;
    const str = String;
    const freeze = Object.freeze;
    const create = Object.create;
    const uriEncode = encodeURIComponent;
    const isArray = Array.isArray;
    const trim = Function.prototype.call.bind(String.prototype.trim);
    const asText = function(value) { return value == null ? '' : str(value); };
    const MAX_TEXT = 65536;
    function query(params) {
        if (!params || typeof params !== 'object') return '';
        const names = keys(params);
        if (names.length > 256) throw Error('Query limit');
        let out = '', count = 0;
        function add(key, value) {
            if (value == null) return;
            if (++count > 256 || key.length > MAX_TEXT) throw Error('Query limit');
            const text = str(value);
            if (text.length > MAX_TEXT) throw Error('Query limit');
            const part = uriEncode(key) + '=' + uriEncode(text);
            if (out.length + part.length + (out.length ? 1 : 0) > MAX_TEXT)
                throw Error('Query limit');
            out += (out.length ? '&' : '') + part;
        }
        for (let i = 0; i < names.length; i++) {
            const key = names[i], value = params[key];
            if (isArray(value)) {
                if (value.length > 256) throw Error('Query limit');
                for (let j = 0; j < value.length; j++) add(key, value[j]);
            } else add(key, value);
        }
        return out;
    }
    let statusText = '';
    const status = freeze({
        set: function(value) {
            const text = trim(str(value || ''));
            if (text.length > 1024) throw Error('Status limit');
            statusText = text;
        },
        get: function() { return statusText; },
        clear: function() { statusText = ''; }
    });
    // Count only. Never coerce, serialize or export log arguments or status text.
    let logCount = 0;
    const discardLog = function() { if (logCount < 256) logCount++; };
    const report = function() { return logCount + (statusText !== '' ? 65536 : 0); };
    // Native callbacks are bounded individually; also cap invocation count
    // to limit cumulative native work between cooperative interrupt checks.
    let hashCalls = 0;
    function boundedHash(algorithm, value) {
        if (++hashCalls > 256) throw Error('Hash limit');
        return hash(algorithm, asText(value));
    }
    const util = freeze({
        md5: function(value) { return boundedHash('md5', value); },
        sha1: function(value) { return boundedHash('sha1', value); },
        sha256: function(value) { return boundedHash('sha256', value); },
        hmacSha256: function(key, message) {
            if (++hashCalls > 256) throw Error('Hash limit');
            return hmacSha256(str(key || ''), str(message || ''));
        },
        base64Encode: function(value) { return encode64(asText(value), false); },
        base64Decode: function(value) { return decode64(asText(value), false); }
    });
    Object.defineProperty(globalThis, 'btoa', {
        value: function(value) { return encode64(str(value || ''), true); },
        writable: false, configurable: false
    });
    Object.defineProperty(globalThis, 'atob', {
        value: function(value) { return decode64(str(value || ''), true); },
        writable: false, configurable: false
    });
    Object.defineProperty(globalThis, 'console', {
        value: freeze({log: discardLog, info: discardLog, warn: discardLog, error: discardLog}),
        writable: false, configurable: false
    });
    const state = create(null);
    if (storageEnabled) {
        const initial = parse(snapshot);
        for (const key of keys(initial)) state[key] = initial[key];
    }
    const storage = freeze({
        get: function(key) {
            const value = state[str(key)];
            return value === undefined ? undefined : parse(value);
        },
        set: function(key, value) {
            key = str(key);
            const json = value === undefined ? 'null' : stringify(value);
            if (key.length < 1 || key.length > 128 || typeof json !== 'string' || json.length > 8192)
                throw Error('Storage limit');
            if (state[key] === undefined && keys(state).length >= 128) throw Error('Storage key limit');
            state[key] = json;
        },
        remove: function(key) { delete state[str(key)]; },
        keys: function() { return keys(state); }
    });
    function register(name, fn) {
        if ((name === 'audio.source' || name === 'audio-source') &&
            typeof fn === 'function') providers[name] = fn;
    }
    let listeners = [];
    const api = {
        query: query,
        status: status,
        util: util,
        log: discardLog,
        on: function(name, fn) {
            if (str(name) !== 'setting' || typeof fn !== 'function') return;
            if (listeners.length >= 32) throw Error('Listener limit');
            listeners[listeners.length] = fn;
        },
        off: function(name, fn) {
            if (str(name) !== 'setting') return;
            if (!fn) { listeners = []; return; }
            const next = [];
            for (let i = 0; i < listeners.length; i++)
                if (listeners[i] !== fn) next[next.length] = listeners[i];
            listeners = next;
        },
        provide: function(nameOrMap, fn) {
            if (typeof nameOrMap === 'string') register(nameOrMap, fn);
            else if (nameOrMap && typeof nameOrMap === 'object') {
                const names = keys(nameOrMap);
                for (let i = 0; i < names.length; i++) register(names[i], nameOrMap[names[i]]);
            }
        },
        onProvide: register
    };
    if (storageEnabled) api.storage = storage;
    const config = create(null);
    if (settingsEnabled) {
        const initial = parse(configuration);
        for (const key of keys(initial)) config[key] = initial[key];
        const settingsApi = {
            get: function(key) { return config[str(key)]; },
            getAll: function() {
                const copy = create(null);
                for (const key of keys(config)) copy[key] = config[key];
                return copy;
            }
        };
        if (settingsWritable) settingsApi.set = function(key, value) {
            key = str(key);
            const previous = config[key];
            if (previous === undefined || typeof value !== typeof previous ||
                (typeof value !== 'boolean' && typeof value !== 'string') ||
                (typeof value === 'string' && value.length > 1024))
                throw Error('Invalid setting');
            config[key] = value;
        };
        api.settings = freeze(settingsApi);
    }
    Object.defineProperty(globalThis, 'myspoti', {value: freeze(api), writable: false, configurable: false});
    return function(invoke, eventJson) {
        if (eventJson !== '') {
            const arg = freeze(parse(eventJson));
            // Snapshot listeners before dispatch. Registration changes apply
            // to subsequent events, not this bounded one-shot diagnostic.
            const current = [];
            for (let i = 0; i < listeners.length; i++) current[i] = listeners[i];
            if (current.length === 0) return ['', '', report()];
            for (let i = 0; i < current.length; i++) {
                const handler = current[i];
                const value = handler(arg);
                if (value != null && typeof value.then === 'function') throw Error('Async listener unsupported');
            }
            return ['event-handled', '', report()];
        }
        const fn = providers['audio.source'] || providers['audio-source'];
        if (typeof fn !== 'function') return ['', '', report()];
        if (!invoke) return ['registered', '', report()];
        const track = freeze({id:'diagnostic-track', title:'Diagnostic track',
            artists:freeze([]), album:'', ahead:false});
        const result = fn(track);
        let output;
        if (result === undefined || result === null) output = 'no-result';
        else {
            if (typeof result !== 'object' || typeof result.then === 'function') throw Error('Unsupported result');
            output = stringify(result);
        }
        if (typeof output !== 'string') throw Error('Unsupported result');
        // Read both strings directly through QuickJS Array, no envelope JSON parser.
        return [output, settingsWritable ? stringify(config) : (storageEnabled ? stringify(state) : ''), report()];
    };
})
"#;
const MAX_REGISTRATION_SCRIPT: usize = 256 * 1024;

fn run_hook_result(script: &[u8], budget: Duration, invoke: bool) -> Result<String, VmError> {
    run_hook_controlled(script, budget, invoke, Arc::new(AtomicBool::new(false)))
}

fn run_hook_controlled(script: &[u8], budget: Duration, invoke: bool, abort: Arc<AtomicBool>) -> Result<String, VmError> {
    run_hook_with_storage(script, budget, invoke, abort, None).map(|(result, _)| result)
}

fn run_hook_with_storage(script: &[u8], budget: Duration, invoke: bool, abort: Arc<AtomicBool>, snapshot: Option<&str>) -> Result<(String, String), VmError> {
    run_hook_with_context(script, budget, invoke, abort, snapshot, None)
}

fn run_hook_with_context(script: &[u8], budget: Duration, invoke: bool, abort: Arc<AtomicBool>,
    snapshot: Option<&str>, configuration: Option<&str>) -> Result<(String, String), VmError> {
    run_hook_with_settings_mode(script, budget, invoke, abort, snapshot, configuration, false)
}

fn run_hook_with_settings_mode(script: &[u8], budget: Duration, invoke: bool, abort: Arc<AtomicBool>,
    snapshot: Option<&str>, configuration: Option<&str>, writable: bool) -> Result<(String, String), VmError> {
    run_hook_with_event(script,budget,invoke,abort,snapshot,configuration,writable,None)
}

fn run_hook_with_event(script: &[u8], budget: Duration, invoke: bool, abort: Arc<AtomicBool>,
    snapshot: Option<&str>, configuration: Option<&str>, writable: bool, event: Option<&str>) -> Result<(String, String), VmError> {
    run_hook_report(script,budget,invoke,abort,snapshot,configuration,writable,event).map(|(result, staged, _)| (result, staged))
}

fn run_hook_report(script: &[u8], budget: Duration, invoke: bool, abort: Arc<AtomicBool>,
    snapshot: Option<&str>, configuration: Option<&str>, writable: bool, event: Option<&str>) -> Result<(String, String, u32), VmError> {
    if event.is_some_and(|e| e.is_empty() || e.len() > 8192 || !invoke || snapshot.is_some() || configuration.is_none() || writable) {
        return Err(VmError::InvalidInput);
    }
    if writable && (snapshot.is_some() || configuration.is_none() || !invoke) {
        return Err(VmError::InvalidInput);
    }
    if script.is_empty() || script.len() > MAX_REGISTRATION_SCRIPT ||
        budget.is_zero() || budget > MAX_TIME { return Err(VmError::InvalidInput); }
    if snapshot.is_some_and(|s| !invoke || s.len() > RESULT_LIMIT) ||
        configuration.is_some_and(|s| !invoke || s.is_empty() || s.len() > RESULT_LIMIT) {
        return Err(VmError::InvalidInput);
    }
    let source = std::str::from_utf8(script).map_err(|_| VmError::InvalidInput)?;
    if abort.load(Ordering::Acquire) { return Err(VmError::Cancelled); }
    let start = Instant::now();
    let runtime = Runtime::new().map_err(|_| VmError::Init)?;
    runtime.set_memory_limit(HEAP_LIMIT);
    runtime.set_max_stack_size(STACK_LIMIT);
    let signal = Arc::clone(&abort);
    runtime.set_interrupt_handler(Some(Box::new(move || signal.load(Ordering::Acquire) || start.elapsed() >= budget)));
    let context = Context::full(&runtime).map_err(|_| VmError::Init)?;
    let result = context.with(|ctx| -> rquickjs::Result<(String, String, u32)> {
        let setup: rquickjs::Function = ctx.eval(REGISTRATION_PRELUDE)?;
        // rquickjs 0.14 implements IntoArgs for tuples of at most seven
        // elements. Group pure callbacks in a private object, not globals.
        let codecs = rquickjs::Object::new(ctx.clone())?;
        codecs.set("encode64", rquickjs::Function::new(ctx.clone(), diagnostic_base64_encode)?)?;
        codecs.set("decode64", rquickjs::Function::new(ctx.clone(), diagnostic_base64_decode)?)?;
        codecs.set("hash", rquickjs::Function::new(ctx.clone(), diagnostic_hash)?)?;
        codecs.set("hmacSha256", rquickjs::Function::new(ctx.clone(), diagnostic_hmac_sha256)?)?;
        let check: rquickjs::Function = setup.call((snapshot.is_some(), snapshot.unwrap_or("{}"),
            configuration.is_some(), configuration.unwrap_or("{}"), writable, codecs))?;
        ctx.eval::<(), _>(source)?;
        let values: rquickjs::Array = check.call((invoke,event.unwrap_or("")))?;
        Ok((values.get::<String>(0)?, values.get::<String>(1)?, values.get::<u32>(2)?))
    });
    if abort.load(Ordering::Acquire) { return Err(VmError::Cancelled); }
    if start.elapsed() >= budget { return Err(VmError::Deadline); }
    let (result, storage, report) = result.map_err(|_| VmError::Execution)?;
    if result.len() > RESULT_LIMIT || storage.len() > RESULT_LIMIT { return Err(VmError::ResultTooLarge); }
    if !valid_report(report) { return Err(VmError::Execution); }
    Ok((result, storage, report))
}

fn valid_report(report: u32) -> bool {
    report & !0x1ffff == 0 && report & 0xffff <= 256
}

// Prefix an existing bounded result frame with a fixed-size, content-free report.
fn diagnostic_frame(payload: &[u8], report: u32) -> Option<Vec<u8>> {
    if !valid_report(report) || payload.is_empty() || payload.len() > 4 + 2 * RESULT_LIMIT { return None; }
    let mut frame = Vec::with_capacity(4 + payload.len());
    frame.extend_from_slice(&report.to_be_bytes());
    frame.extend_from_slice(payload);
    Some(frame)
}

fn storage_frame(result: &str, storage: &str) -> Option<Vec<u8>> {
    let result = result.as_bytes();
    let storage = storage.as_bytes();
    if result.is_empty() || result.len() > RESULT_LIMIT || storage.is_empty() || storage.len() > RESULT_LIMIT {
        return None;
    }
    let mut frame = Vec::with_capacity(4 + result.len() + storage.len());
    frame.extend_from_slice(&(result.len() as u32).to_be_bytes());
    frame.extend_from_slice(result);
    frame.extend_from_slice(storage);
    Some(frame)
}

fn run_hook_check(script: &[u8], budget: Duration, invoke: bool) -> Result<bool, VmError> {
    run_hook_result(script, budget, invoke).map(|value| !value.is_empty())
}

fn check_registration(script: &[u8], budget: Duration) -> Result<bool, VmError> {
    run_hook_check(script, budget, false)
}

// One outstanding native job, including before its worker thread starts.
// Never hold the registry lock while evaluating JS. Monotonic tokens prevent
// delayed cancellation/cleanup from touching a later job.
struct JobRegistry {
    next: i64,
    active: Option<(i64, Arc<AtomicBool>)>,
}
impl JobRegistry {
    const fn new() -> Self { Self { next: 0, active: None } }
    fn begin(&mut self) -> Option<i64> {
        if self.active.is_some() { return None; }
        self.next = self.next.checked_add(1)?;
        self.active = Some((self.next, Arc::new(AtomicBool::new(false))));
        Some(self.next)
    }
    fn signal(&self, token: i64) -> Option<Arc<AtomicBool>> {
        self.active.as_ref().filter(|(id, _)| *id == token).map(|(_, flag)| Arc::clone(flag))
    }
    fn cancel(&self, token: i64) -> bool {
        if let Some(flag) = self.signal(token) {
            flag.store(true, Ordering::Release);
            true
        } else { false }
    }
    fn finish(&mut self, token: i64) -> bool {
        if self.active.as_ref().is_some_and(|(id, _)| *id == token) {
            self.active = None;
            true
        } else { false }
    }
}
#[cfg(target_os = "android")]
static JOBS: Mutex<JobRegistry> = Mutex::new(JobRegistry::new());

#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeExtensionProbe_nativeBeginJob(
    _env: jni::JNIEnv, _this: jni::objects::JObject,
) -> jni::sys::jlong {
    JOBS.lock().ok().and_then(|mut jobs| jobs.begin()).unwrap_or(0)
}
#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeExtensionProbe_nativeCancelJob(
    _env: jni::JNIEnv, _this: jni::objects::JObject, token: jni::sys::jlong,
) {
    if let Ok(jobs) = JOBS.lock() { jobs.cancel(token); }
}
#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeExtensionProbe_nativeFinishJob(
    _env: jni::JNIEnv, _this: jni::objects::JObject, token: jni::sys::jlong,
) {
    if let Ok(mut jobs) = JOBS.lock() { jobs.finish(token); }
}
#[cfg(target_os = "android")]
fn job_signal(token: i64) -> Option<Arc<AtomicBool>> {
    JOBS.lock().ok()?.signal(token)
}

// Only called by the isolated service after its IPC and permission checks.
// Only synthetic hook arguments and bounded diagnostic results; no host calls or job queue draining.
#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeExtensionProbe_nativeCheckRegistration(
    env: jni::JNIEnv, _this: jni::objects::JObject, script: jni::objects::JByteArray,
    invoke: jni::sys::jboolean, token: jni::sys::jlong,
) -> jni::sys::jboolean {
    let ok = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let len = env.get_array_length(&script).ok()? as usize;
        if !(1..=MAX_REGISTRATION_SCRIPT).contains(&len) { return None; }
        let bytes = env.convert_byte_array(&script).ok()?;
        let abort = job_signal(token)?;
        Some(run_hook_controlled(&bytes, MAX_TIME, invoke != 0, abort).is_ok_and(|value| !value.is_empty()))
    })).ok().flatten().unwrap_or(false);
    if ok { jni::sys::JNI_TRUE } else { jni::sys::JNI_FALSE }
}

// Bounded UTF-8 result for synthetic invocation only. Null is failure; the
// literal no-result is distinct from any JSON-serialized object.
#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeExtensionProbe_nativeDiagnosticResult(
    env: jni::JNIEnv, _this: jni::objects::JObject, script: jni::objects::JByteArray,
    token: jni::sys::jlong,
) -> jni::sys::jbyteArray {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let len = env.get_array_length(&script).ok()? as usize;
        if !(1..=MAX_REGISTRATION_SCRIPT).contains(&len) { return None; }
        let bytes = env.convert_byte_array(&script).ok()?;
        let abort = job_signal(token)?;
        let (result, _, report) = run_hook_report(&bytes, MAX_TIME, true, abort, None, None, false, None).ok()?;
        let frame = diagnostic_frame(result.as_bytes(), report)?;
        Some(env.byte_array_from_slice(&frame).ok()?.into_raw())
    })).ok().flatten().unwrap_or(std::ptr::null_mut())
}

#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeExtensionProbe_nativeStorageDiagnosticResult(
    env: jni::JNIEnv, _this: jni::objects::JObject, script: jni::objects::JByteArray,
    snapshot: jni::objects::JByteArray, token: jni::sys::jlong,
) -> jni::sys::jbyteArray {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let len = env.get_array_length(&script).ok()? as usize;
        let size = env.get_array_length(&snapshot).ok()? as usize;
        if !(1..=MAX_REGISTRATION_SCRIPT).contains(&len) || !(1..=RESULT_LIMIT).contains(&size) { return None; }
        let bytes = env.convert_byte_array(&script).ok()?;
        let snapshot_bytes = env.convert_byte_array(&snapshot).ok()?;
        let snapshot = std::str::from_utf8(&snapshot_bytes).ok()?;
        let abort = job_signal(token)?;
        let (result, storage, report) = run_hook_report(&bytes, MAX_TIME, true, abort, Some(snapshot), None, false, None).ok()?;
        let payload = storage_frame(&result, &storage)?;
        let frame = diagnostic_frame(&payload, report)?;
        Some(env.byte_array_from_slice(&frame).ok()?.into_raw())
    })).ok().flatten().unwrap_or(std::ptr::null_mut())
}

// Separate opt-in read-only configuration path; an empty storage array means
// storage was not granted. Keep the existing bounded reply format.
#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeExtensionProbe_nativeConfiguredDiagnosticResult(
    env: jni::JNIEnv, _this: jni::objects::JObject, script: jni::objects::JByteArray,
    snapshot: jni::objects::JByteArray, configuration: jni::objects::JByteArray,
    writable: jni::sys::jboolean, event: jni::objects::JByteArray, token: jni::sys::jlong,
) -> jni::sys::jbyteArray {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let len = env.get_array_length(&script).ok()? as usize;
        let size = env.get_array_length(&snapshot).ok()? as usize;
        let config_size = env.get_array_length(&configuration).ok()? as usize;
        let event_size = env.get_array_length(&event).ok()? as usize;
        if event_size > 8192 || !(1..=MAX_REGISTRATION_SCRIPT).contains(&len) || size > RESULT_LIMIT ||
            !(1..=RESULT_LIMIT).contains(&config_size) { return None; }
        let bytes = env.convert_byte_array(&script).ok()?;
        let snapshot_bytes = env.convert_byte_array(&snapshot).ok()?;
        let config_bytes = env.convert_byte_array(&configuration).ok()?;
        let storage = if size == 0 { None } else { Some(std::str::from_utf8(&snapshot_bytes).ok()?) };
        let config = std::str::from_utf8(&config_bytes).ok()?;
        let abort = job_signal(token)?;
        let writable = writable != 0;
        let event_bytes = env.convert_byte_array(&event).ok()?;
        let event = if event_size == 0 { None } else { Some(std::str::from_utf8(&event_bytes).ok()?) };
        let (result, staged, report) = run_hook_report(&bytes, MAX_TIME, true, abort, storage, Some(config), writable, event).ok()?;
        if result.is_empty() { return None; }
        let payload = if storage.is_some() || writable { storage_frame(&result, &staged)? } else { result.into_bytes() };
        let frame = diagnostic_frame(&payload, report)?;
        Some(env.byte_array_from_slice(&frame).ok()?.into_raw())
    })).ok().flatten().unwrap_or(std::ptr::null_mut())
}

#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeExtensionProbe_nativeSelfTest(
    _env: jni::JNIEnv, _this: jni::objects::JObject,
) -> jni::sys::jboolean {
    let ok = std::panic::catch_unwind(|| {
        evaluate_string("String(6*7)", Duration::from_secs(1)).as_deref() == Ok("42")
    }).unwrap_or(false);
    if ok { jni::sys::JNI_TRUE } else { jni::sys::JNI_FALSE }
}

#[cfg(test)]
mod tests {
    use super::*;
    const BUDGET: Duration = Duration::from_secs(1);

    #[test]
    fn registration_supports_desktop_forms_without_invocation() {
        for source in [
            "myspoti.provide('audio.source', () => {throw Error('must not run')})",
            "myspoti.provide({'audio-source': () => null})",
            "myspoti.onProvide('audio.source', function(){})",
        ] {
            assert_eq!(check_registration(source.as_bytes(), BUDGET), Ok(true));
        }
        assert_eq!(check_registration(b"myspoti.provide('lyrics.source', ()=>null)", BUDGET), Ok(false));
        assert_eq!(check_registration(b"void 0", BUDGET), Ok(false));
    }
    #[test]
    fn synthetic_invocation_returns_only_diagnostic_status() {
        let script = b"myspoti.provide('audio.source', t => {if(t.id !== 'diagnostic-track') throw Error(); return {codec:'flac'};})";
        assert_eq!(run_hook_check(script, BUDGET, true), Ok(true));
        assert_eq!(run_hook_check(b"myspoti.onProvide('audio-source',()=>null)", BUDGET, true), Ok(true));
        assert_eq!(run_hook_check(b"void 0", BUDGET, true), Ok(false));
        assert!(run_hook_check(b"myspoti.provide('audio.source',()=>{throw Error()})", BUDGET, true).is_err());
        assert!(run_hook_check(b"myspoti.provide('audio.source',async()=>null)", BUDGET, true).is_err());
    }
    #[test]
    fn synthetic_transport_distinguishes_missing_and_empty_result() {
        assert_eq!(run_hook_result(b"void 0", BUDGET, true), Ok(String::new()));
        assert_eq!(run_hook_result(b"myspoti.provide('audio.source',()=>null)", BUDGET, true), Ok("no-result".into()));
        assert_eq!(run_hook_result(b"myspoti.provide('audio.source',()=>({codec:'flac'}))", BUDGET, true),
            Ok(r#"{"codec":"flac"}"#.into()));
    }

    #[test]
    fn job_registry_rejects_stale_tokens_and_prestart_cancel() {
        let mut jobs = JobRegistry::new();
        let first = jobs.begin().unwrap();
        assert!(jobs.begin().is_none());
        assert!(jobs.cancel(first));
        assert_eq!(run_hook_controlled(b"while(true){}", BUDGET, false, jobs.signal(first).unwrap()), Err(VmError::Cancelled));
        assert!(jobs.finish(first));
        let next = jobs.begin().unwrap();
        assert_ne!(first, next);
        assert!(!jobs.cancel(first));
        assert!(!jobs.finish(first));
        assert!(!jobs.signal(next).unwrap().load(Ordering::Acquire));
        assert!(jobs.finish(next));
    }

    #[test]
    fn running_hook_observes_cancellation_and_next_job_recovers() {
        let abort = Arc::new(AtomicBool::new(false));
        let signal = Arc::clone(&abort);
        let worker = std::thread::spawn(move || {
            run_hook_controlled(b"myspoti.provide('audio.source',()=>{while(true){}})", MAX_TIME, true, signal)
        });
        std::thread::sleep(Duration::from_millis(40));
        abort.store(true, Ordering::Release);
        assert_eq!(worker.join().unwrap(), Err(VmError::Cancelled));
        assert_eq!(run_hook_result(b"myspoti.provide('audio.source',()=>null)", BUDGET, true), Ok("no-result".into()));
    }

    #[test]
    fn settings_snapshot_is_optional_and_read_only() {
        let script = b"myspoti.provide('audio.source',()=>{let s=myspoti.settings; if(s.get('enabled')!==true||s.get('quality')!=='high'||s.get('missing')!==undefined||typeof s.set!=='undefined'||typeof myspoti.storage!=='undefined')throw Error();let all=s.getAll();all.quality='low';if(s.get('quality')!=='high')throw Error();return null})";
        let config = r#"{"enabled":true,"quality":"high"}"#;
        assert_eq!(run_hook_with_context(script,BUDGET,true,Arc::new(AtomicBool::new(false)),None,Some(config)),
            Ok(("no-result".into(),String::new())));
        assert!(run_hook_result(script,BUDGET,true).is_err());
        assert_eq!(run_hook_with_context(script,BUDGET,false,Arc::new(AtomicBool::new(false)),None,Some(config)),Err(VmError::InvalidInput));
    }
    #[test]
    fn pure_hash_utilities_match_standard_vectors() {
        let script = r#"myspoti.provide('audio.source',()=> {
            const u=myspoti.util;
            if(typeof globalThis.codecs!=='undefined'||typeof globalThis.hash!=='undefined'||
               typeof globalThis.hmacSha256!=='undefined'||typeof globalThis.encode64!=='undefined')
                throw Error('private callbacks exposed');
            if(u.base64Encode('abc')!=='YWJj'||u.base64Decode('YWJj')!=='abc')throw Error('codec regression');
            if(u.md5('abc')!=='900150983cd24fb0d6963f7d28e17f72')throw Error('md5');
            if(u.sha1('abc')!=='a9993e364706816aba3e25717850c26c9cd0d89d')throw Error('sha1');
            if(u.sha256('abc')!=='ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad')throw Error('sha256');
            if(u.sha256(null)!=='e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855')throw Error('empty');
            if(u.hmacSha256('key','The quick brown fox jumps over the lazy dog')!=='f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8')throw Error('hmac');
            return null;
        })"#;
        assert_eq!(run_hook_result(script.as_bytes(),BUDGET,true),Ok("no-result".into()));
    }

    #[test]
    fn hash_input_and_invocation_limits_are_enforced() {
        assert_eq!(diagnostic_hash("sha256".into(),"é".repeat(32769)),"");
        assert_eq!(diagnostic_hash("unknown".into(),"abc".into()),"");
        assert_eq!(diagnostic_hmac_sha256("a".repeat(65537),"x".into()),"");
        assert_eq!(diagnostic_hmac_sha256("key".into(),"x".repeat(65537)),"");
        let script=b"myspoti.provide('audio.source',()=>{for(let i=0;i<257;i++)myspoti.util.sha256('a');return null})";
        assert!(run_hook_result(script,BUDGET,true).is_err());
    }

    #[test]
    fn pure_host_utilities_match_desktop_codec_and_query_shapes() {
        let script = r#"myspoti.provide('audio.source',()=> {
            const q = myspoti.query({artist:'日本 語',list:['a',null,'b&c'],skip:null,n:2});
            if(q!=='artist=%E6%97%A5%E6%9C%AC%20%E8%AA%9E&list=a&list=b%26c&n=2')throw Error('query');
            if(myspoti.util.base64Encode('日本')!=='5pel5pys')throw Error('encode');
            if(myspoti.util.base64Decode('5pel 5pys')!=='日本')throw Error('decode');
            if(myspoti.util.base64Decode('_w')!=='\ufffd')throw Error('lossy');
            if(btoa('\xff')!=='/w=='||atob('_w')!=='\xff')throw Error('raw');
            if(myspoti.util.base64Decode('%%%')!=='')throw Error('invalid');
            if(typeof myspoti.http!=='undefined'||typeof myspoti.auth!=='undefined'||
               typeof myspoti.notify!=='undefined'||typeof myspoti.util.sleep!=='undefined')throw Error('privilege');
            return null;
        })"#;
        assert_eq!(run_hook_result(script.as_bytes(), BUDGET, true), Ok("no-result".into()));
    }

    #[test]
    fn diagnostic_report_contains_only_bounded_counts_and_status_presence() {
        let script=b"myspoti.log('private');myspoti.provide('audio.source',()=>{for(let i=0;i<300;i++)console.warn({toString(){throw Error()}});myspoti.status.set('private-value');return null})";
        let (result, staged, report)=run_hook_report(script,BUDGET,true,Arc::new(AtomicBool::new(false)),None,None,false,None).unwrap();
        assert_eq!(result,"no-result");
        assert!(staged.is_empty());
        assert_eq!(report,65536+256);
        let frame=diagnostic_frame(result.as_bytes(),report).unwrap();
        assert_eq!(&frame[..4],&report.to_be_bytes());
        assert_eq!(&frame[4..],b"no-result");
        assert!(diagnostic_frame(b"ok",257).is_none());
        assert!(diagnostic_frame(b"ok",0x20000).is_none());
        let (_,_,next)=run_hook_report(b"myspoti.provide('audio.source',()=>null)",BUDGET,true,Arc::new(AtomicBool::new(false)),None,None,false,None).unwrap();
        assert_eq!(next,0);
        let (_,_,cleared)=run_hook_report(b"myspoti.provide('audio.source',()=>{myspoti.status.set('x');myspoti.status.clear();return null})",BUDGET,true,Arc::new(AtomicBool::new(false)),None,None,false,None).unwrap();
        assert_eq!(cleared,0);
    }

    #[test]
    fn diagnostic_status_and_logs_are_local_and_bounded() {
        let script = r#"myspoti.provide('audio.source',()=> {
            if(myspoti.status.get()!=='')throw Error();
            myspoti.status.set(' ready ');
            if(myspoti.status.get()!=='ready')throw Error();
            myspoti.log({toJSON(){throw Error('must not serialize')}});
            console.warn('diagnostic only');
            myspoti.status.clear();
            if(myspoti.status.get()!=='')throw Error();
            return null;
        })"#;
        assert_eq!(run_hook_result(script.as_bytes(), BUDGET, true), Ok("no-result".into()));
        assert_eq!(run_hook_result(script.as_bytes(), BUDGET, true), Ok("no-result".into()));
        assert!(run_hook_result(b"myspoti.provide('audio.source',()=>{myspoti.status.set('x'.repeat(1025));return null})",BUDGET,true).is_err());
        assert!(run_hook_result(b"myspoti.provide('audio.source',()=>{myspoti.query({a:'x'.repeat(65536)});return null})",BUDGET,true).is_err());
        assert_eq!(diagnostic_base64_encode("x".repeat(65537), false), "");
        assert_eq!(diagnostic_base64_decode("x".repeat(65537), false), "");
    }

    #[test]
    fn setting_event_dispatch_is_explicit_and_read_only() {
        let script = b"let removed=()=>{throw Error()};myspoti.on('setting',removed);myspoti.off('setting',removed);myspoti.on('setting',e=>{if(e.key!=='verify'||e.value!==null||!e.pressed||myspoti.settings.get('quality')!=='high'||typeof myspoti.settings.set!=='undefined'||typeof myspoti.storage!=='undefined')throw Error()});myspoti.provide('audio.source',()=>{throw Error()})";
        let event=r#"{"key":"verify","value":null,"pressed":true}"#;
        let config=r#"{"quality":"high"}"#;
        assert_eq!(run_hook_with_event(script,BUDGET,true,Arc::new(AtomicBool::new(false)),None,Some(config),false,Some(event)),Ok(("event-handled".into(),String::new())));
        assert_eq!(run_hook_with_event(b"void 0",BUDGET,true,Arc::new(AtomicBool::new(false)),None,Some(config),false,Some(event)),Ok((String::new(),String::new())));
        assert!(run_hook_with_event(b"myspoti.on('setting',()=>{throw Error()})",BUDGET,true,Arc::new(AtomicBool::new(false)),None,Some(config),false,Some(event)).is_err());
        assert!(run_hook_with_event(b"myspoti.on('setting',async()=>null)",BUDGET,true,Arc::new(AtomicBool::new(false)),None,Some(config),false,Some(event)).is_err());
        assert_eq!(run_hook_with_event(script,BUDGET,true,Arc::new(AtomicBool::new(false)),Some("{}"),Some(config),false,Some(event)),Err(VmError::InvalidInput));
        assert_eq!(run_hook_with_event(script,BUDGET,true,Arc::new(AtomicBool::new(false)),None,Some(config),true,Some(event)),Err(VmError::InvalidInput));
    }

    #[test]
    fn writable_settings_stage_only_existing_scalar_keys() {
        let script = b"myspoti.provide('audio.source',()=>{myspoti.settings.set('quality','low');myspoti.settings.set('enabled',false);return null})";
        let config = r#"{"quality":"high","enabled":true}"#;
        assert_eq!(run_hook_with_settings_mode(script,BUDGET,true,Arc::new(AtomicBool::new(false)),None,Some(config),true),
            Ok(("no-result".into(),r#"{"quality":"low","enabled":false}"#.into())));
        for invalid in [
            "myspoti.provide('audio.source',()=>{myspoti.settings.set('secret','x');return null})",
            "myspoti.provide('audio.source',()=>{myspoti.settings.set('enabled','false');return null})",
            "myspoti.provide('audio.source',()=>{myspoti.settings.set('quality','low');throw Error()})",
        ] {
            assert!(run_hook_with_settings_mode(invalid.as_bytes(),BUDGET,true,Arc::new(AtomicBool::new(false)),None,Some(config),true).is_err());
        }
        assert_eq!(run_hook_with_settings_mode(script,BUDGET,true,Arc::new(AtomicBool::new(false)),Some("{}"),Some(config),true),Err(VmError::InvalidInput));
    }
    #[test]
    fn configured_storage_uses_independent_maps() {
        let script=b"myspoti.provide('audio.source',()=>{if(myspoti.settings.get('key')!=='configured'||myspoti.storage.get('key')!==1)throw Error();myspoti.storage.set('key',2);return null})";
        assert_eq!(run_hook_with_context(script,BUDGET,true,Arc::new(AtomicBool::new(false)),Some(r#"{"key":"1"}"#),Some(r#"{"key":"configured"}"#)),
            Ok(("no-result".into(),r#"{"key":"2"}"#.into())));
    }

    #[test]
    fn storage_binding_is_optional_and_stages_changes() {
        let script = b"myspoti.provide('audio.source',()=>{if(myspoti.storage.get('old')!==42)throw Error();myspoti.storage.remove('old');myspoti.storage.set('new',{ok:true});return null})";
        let (result, storage) = run_hook_with_storage(script, BUDGET, true, Arc::new(AtomicBool::new(false)), Some(r#"{"old":"42"}"#)).unwrap();
        let frame = storage_frame(&result, &storage).unwrap();
        let len = u32::from_be_bytes(frame[..4].try_into().unwrap()) as usize;
        assert_eq!(&frame[4..4+len], b"no-result");
        assert_eq!(std::str::from_utf8(&frame[4+len..]).unwrap(), r#"{"new":"{\"ok\":true}"}"#);
        assert!(run_hook_result(script, BUDGET, true).is_err());
    }
    #[test]
    fn storage_frame_rejects_oversize_and_failure() {
        assert!(storage_frame("no-result",&"x".repeat(65537)).is_none());
        assert!(storage_frame("","{}").is_none());
        let script = b"myspoti.provide('audio.source',()=>{myspoti.storage.set('key',1);throw Error()})";
        assert!(run_hook_with_storage(script,BUDGET,true,Arc::new(AtomicBool::new(false)),Some("{}")).is_err());
    }

    #[test]
    fn invocation_shares_deadline_and_result_bound() {
        assert_eq!(run_hook_check(b"myspoti.provide('audio.source',()=>{while(true){}})", Duration::from_millis(40), true), Err(VmError::Deadline));
        assert_eq!(run_hook_check(b"myspoti.provide('audio.source',()=>({data:'x'.repeat(65537)}))", BUDGET, true), Err(VmError::ResultTooLarge));
    }

    #[test]
    fn registration_has_no_host_and_rejects_failure() {
        assert_eq!(check_registration(b"if(typeof fetch !== 'undefined' || typeof myspoti.http !== 'undefined') throw Error(); myspoti.provide('audio.source',()=>null)", BUDGET), Ok(true));
        assert!(check_registration(b"myspoti.provide('audio.source',()=>null); throw Error()", BUDGET).is_err());
        assert_eq!(check_registration(b"while(true){}", Duration::from_millis(40)), Err(VmError::Deadline));
        assert_eq!(check_registration(&[255], BUDGET), Err(VmError::InvalidInput));
        assert_eq!(check_registration(&vec![b'x'; MAX_REGISTRATION_SCRIPT+1], BUDGET), Err(VmError::InvalidInput));
    }

    #[test]
    fn pure_js_and_fresh_context() {
        assert_eq!(evaluate_string("globalThis.marker=42; String(marker)", BUDGET), Ok("42".into()));
        assert_eq!(evaluate_string("typeof marker", BUDGET), Ok("undefined".into()));
        assert_eq!(evaluate_string("JSON.stringify({ title: 'Example', ok: true })", BUDGET),
            Ok(r#"{"title":"Example","ok":true}"#.into()));
    }

    #[test]
    fn no_host_api_or_module_loader() {
        assert_eq!(evaluate_string(
            "[typeof fetch,typeof require,typeof process,typeof std,typeof os,typeof myspoti].join(',')",
            BUDGET), Ok("undefined,undefined,undefined,undefined,undefined,undefined".into()));
        assert!(evaluate_string("import * as fs from 'os'; String(fs)", BUDGET).is_err());
    }

    #[test]
    fn infinite_loop_is_interrupted() {
        assert_eq!(evaluate_string("while(true){}", Duration::from_millis(40)), Err(VmError::Deadline));
        assert_eq!(evaluate_string("'healthy'", BUDGET), Ok("healthy".into()));
    }

    #[test]
    fn stack_and_heap_limits_are_enforced() {
        assert!(evaluate_string("function f(){return f()} f()", BUDGET).is_err());
        assert!(evaluate_string("new ArrayBuffer(64*1024*1024); 'allocated'", BUDGET).is_err());
    }

    #[test]
    fn input_and_result_limits() {
        assert_eq!(evaluate_string("", BUDGET), Err(VmError::InvalidInput));
        assert_eq!(evaluate_string("'x'", Duration::ZERO), Err(VmError::InvalidInput));
        assert_eq!(evaluate_string("'x'", Duration::from_secs(3)), Err(VmError::InvalidInput));
        assert_eq!(evaluate_string(&" ".repeat(SCRIPT_LIMIT+1), BUDGET), Err(VmError::InvalidInput));
        assert_eq!(evaluate_string("'x'.repeat(65537)", BUDGET), Err(VmError::ResultTooLarge));
    }
}
