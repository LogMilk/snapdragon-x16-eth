package com.logmilk.lteswitch.xposed.bridge;

import java.util.List;

import io.github.libxposed.api.XposedInterface;

/**
 * Mutable state of one hooked invocation, shaped like the legacy {@code XC_MethodHook.MethodHookParam}
 * so that the ported hook bodies stay readable.
 *
 * <p>Arguments are a copy of the immutable {@link XposedInterface.Chain#getArgs()} list; whatever is
 * left in {@link #args} when the hook returns is what gets passed to the original method (or to the
 * next interceptor).</p>
 */
public final class HookParam {
    /** The {@code this} reference, or {@code null} for static methods. */
    public final Object thisObject;

    /** Mutable copy of the call arguments. */
    public final Object[] args;

    private Object result;
    private boolean resultSet;
    private Throwable throwable;

    HookParam(XposedInterface.Chain chain) {
        this.thisObject = chain.getThisObject();
        List<Object> list = chain.getArgs();
        this.args = list.toArray(new Object[0]);
    }

    public Object getResult() {
        return result;
    }

    /** Sets the result, skipping the original method if called from {@link MethodHook#before}. */
    public void setResult(Object value) {
        this.result = value;
        this.resultSet = true;
    }

    public Throwable getThrowable() {
        return throwable;
    }

    public void setThrowable(Throwable t) {
        this.throwable = t;
    }

    boolean hasResult() {
        return resultSet;
    }

    void setOutcome(Object value, Throwable t) {
        this.result = value;
        this.throwable = t;
    }
}
