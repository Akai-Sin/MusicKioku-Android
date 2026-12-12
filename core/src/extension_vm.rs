//! Host-free QuickJS execution foundation.
//! Mirrors the pinned desktop runtime's Runtime/Context/interrupt mechanism.
//! No loader, host function, filesystem, HTTP or package activation.
//! A VM is fresh for each invocation. This is not an OS security boundary.
use rquickjs::{Context, Runtime};
use std::time::{Duration, Instant};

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
// provide(map), onProvide, and dot/dash alias lookup. No hook is invoked here.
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
    return function() {
        return typeof (providers['audio.source'] || providers['audio-source']) === 'function';
    };
})()
"#;
const MAX_REGISTRATION_SCRIPT: usize = 256 * 1024;

fn check_registration(script: &[u8], budget: Duration) -> Result<bool, VmError> {
    if script.is_empty() || script.len() > MAX_REGISTRATION_SCRIPT ||
        budget.is_zero() || budget > MAX_TIME { return Err(VmError::InvalidInput); }
    let source = std::str::from_utf8(script).map_err(|_| VmError::InvalidInput)?;
    let start = Instant::now();
    let runtime = Runtime::new().map_err(|_| VmError::Init)?;
    runtime.set_memory_limit(HEAP_LIMIT);
    runtime.set_max_stack_size(STACK_LIMIT);
    runtime.set_interrupt_handler(Some(Box::new(move || start.elapsed() >= budget)));
    let context = Context::full(&runtime).map_err(|_| VmError::Init)?;
    let result = context.with(|ctx| -> rquickjs::Result<bool> {
        let check: rquickjs::Function = ctx.eval(REGISTRATION_PRELUDE)?;
        ctx.eval::<(), _>(source)?;
        check.call(())
    });
    if start.elapsed() >= budget { return Err(VmError::Deadline); }
    result.map_err(|_| VmError::Execution)
}

// Only called by the isolated service after its IPC and permission checks.
// No arbitrary hook arguments, string results, host calls or job queue draining.
#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeExtensionProbe_nativeCheckRegistration(
    env: jni::JNIEnv, _this: jni::objects::JObject, script: jni::objects::JByteArray,
) -> jni::sys::jboolean {
    let ok = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let len = env.get_array_length(&script).ok()? as usize;
        if !(1..=MAX_REGISTRATION_SCRIPT).contains(&len) { return None; }
        let bytes = env.convert_byte_array(&script).ok()?;
        Some(check_registration(&bytes, MAX_TIME) == Ok(true))
    })).ok().flatten().unwrap_or(false);
    if ok { jni::sys::JNI_TRUE } else { jni::sys::JNI_FALSE }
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
