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

// Only the fixed probe is exposed to Android; arbitrary scripts are not
// accepted through JNI or IPC until the permission/worker design is ready.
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
