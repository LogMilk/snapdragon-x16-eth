package com.logmilk.lteswitch.xposed.bridge;

import io.github.libxposed.api.XposedInterface;

/**
 * Legacy-style before/after hook on top of the libxposed API 102 interceptor chain.
 *
 * <p>{@link #before} runs before the original executable and may either mutate
 * {@link HookParam#args} or short-circuit the call with {@link HookParam#setResult}. {@link #after}
 * runs afterwards and may replace the result (including swallowing an exception thrown by the
 * original, matching {@code XC_MethodHook} behaviour).</p>
 *
 * <p>Hook code is guarded: a failing {@code before}/{@code after} is logged instead of being allowed
 * to crash the target process, while exceptions raised by the original executable still propagate
 * to the caller (the hooks are installed with {@code ExceptionMode.PASSTHROUGH} for exactly that
 * reason — under {@code PROTECTIVE} a rethrown original exception would be swallowed).</p>
 */
public abstract class MethodHook implements XposedInterface.Hooker {

    protected void before(HookParam param) throws Throwable {
    }

    protected void after(HookParam param) throws Throwable {
    }

    @Override
    public final Object intercept(XposedInterface.Chain chain) throws Throwable {
        HookParam param = new HookParam(chain);

        try {
            before(param);
        } catch (Throwable t) {
            XLog.e("before() failed on " + chain.getExecutable(), t);
        }

        if (param.hasResult()) {
            // Legacy Xposed still runs the after callback when before() replaced the result.
            try {
                after(param);
            } catch (Throwable t) {
                XLog.e("after() failed on " + chain.getExecutable(), t);
            }
            return param.getResult();
        }

        Object result = null;
        Throwable thrown = null;
        try {
            result = chain.proceed(param.args);
        } catch (Throwable t) {
            thrown = t;
        }
        param.setOutcome(result, thrown);

        try {
            after(param);
        } catch (Throwable t) {
            XLog.e("after() failed on " + chain.getExecutable(), t);
        }

        if (param.getThrowable() != null && !param.hasResult()) {
            throw param.getThrowable();
        }
        return param.getResult();
    }
}
