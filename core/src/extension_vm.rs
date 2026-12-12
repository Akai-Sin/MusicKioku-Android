//! Host-free QuickJS execution foundation.
//! Mirrors the pinned desktop runtime's Runtime/Context/interrupt mechanism.
//! No loader, host function, filesystem, HTTP or package activation.
//! A VM is fresh for each invocation. This is not an OS security boundary.
use rquickjs::{Context, Runtime};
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

// A deliberately narrow subset of the pinned desktop prelude: provide(name, fn),
// provide(map), onProvide, and dot/dash alias lookup. Optional synthetic invocation.
// Keep the checker as a Rust-owned function; script cannot replace it via globals.
const REGISTRATION_PRELUDE: &str = r#"
(function () {
    const providers = Object.create(null);
    const keys = Object.keys;
    function register(name, fn) {
        if ((name === 'audio.source' || name === 'audio-source') &&
            typeof fn === 'function') providers[name] = fn;
    }
    const api = Object.freeze({
        provide: function(nameOrMap, fn) {
            if (typeof nameOrMap === 'string') register(nameOrMap, fn);
            else if (nameOrMap && typeof nameOrMap === 'object') {
                const names = keys(nameOrMap);
                for (let i = 0; i < names.length; i++) register(names[i], nameOrMap[names[i]]);
            }
        },
        onProvide: register
    });
    Object.defineProperty(globalThis, 'myspoti', {value: api, writable: false, configurable: false});
    const stringify = JSON.stringify;
    return function(invoke) {
        const fn = providers['audio.source'] || providers['audio-source'];
        if (typeof fn !== 'function') return '';
        if (!invoke) return 'registered';
        const track = Object.freeze({id:'diagnostic-track', title:'Diagnostic track',
            artists:Object.freeze([]), album:'', ahead:false});
        const result = fn(track);
        if (result === undefined || result === null) return 'no-result';
        if (typeof result !== 'object' || typeof result.then === 'function') throw Error('Unsupported result');
        return stringify(result);
    };
})()
"#;
const MAX_REGISTRATION_SCRIPT: usize = 256 * 1024;

fn run_hook_result(script: &[u8], budget: Duration, invoke: bool) -> Result<String, VmError> {
    run_hook_controlled(script, budget, invoke, Arc::new(AtomicBool::new(false)))
}

fn run_hook_controlled(script: &[u8], budget: Duration, invoke: bool, abort: Arc<AtomicBool>) -> Result<String, VmError> {
    if script.is_empty() || script.len() > MAX_REGISTRATION_SCRIPT ||
        budget.is_zero() || budget > MAX_TIME { return Err(VmError::InvalidInput); }
    let source = std::str::from_utf8(script).map_err(|_| VmError::InvalidInput)?;
    if abort.load(Ordering::Acquire) { return Err(VmError::Cancelled); }
    let start = Instant::now();
    let runtime = Runtime::new().map_err(|_| VmError::Init)?;
    runtime.set_memory_limit(HEAP_LIMIT);
    runtime.set_max_stack_size(STACK_LIMIT);
    let signal = Arc::clone(&abort);
    runtime.set_interrupt_handler(Some(Box::new(move || signal.load(Ordering::Acquire) || start.elapsed() >= budget)));
    let context = Context::full(&runtime).map_err(|_| VmError::Init)?;
    let result = context.with(|ctx| -> rquickjs::Result<String> {
        let check: rquickjs::Function = ctx.eval(REGISTRATION_PRELUDE)?;
        ctx.eval::<(), _>(source)?;
        check.call((invoke,))
    });
    if abort.load(Ordering::Acquire) { return Err(VmError::Cancelled); }
    if start.elapsed() >= budget { return Err(VmError::Deadline); }
    let value = result.map_err(|_| VmError::Execution)?;
    if value.len() > RESULT_LIMIT { return Err(VmError::ResultTooLarge); }
    Ok(value)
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
        let result = run_hook_controlled(&bytes, MAX_TIME, true, abort).ok()?;
        if result.is_empty() { return None; }
        Some(env.byte_array_from_slice(result.as_bytes()).ok()?.into_raw())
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
