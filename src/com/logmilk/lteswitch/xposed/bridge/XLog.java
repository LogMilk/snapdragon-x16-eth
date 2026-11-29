package com.logmilk.lteswitch.xposed.bridge;

import android.util.Log;

import io.github.libxposed.api.XposedModule;

/**
 * Logging front-end for the module.
 *
 * <p>The libxposed API hands every module generation an {@link XposedModule} instance whose
 * {@code log} methods forward to the framework (visible in LSPosed's log and in logcat under the
 * module tag). Before a module instance is available (or if logging never gets attached) this
 * falls back to plain {@link Log}.</p>
 */
public final class XLog {
    public static final String TAG = "LteSwitchHook";

    private static volatile XposedModule sModule;

    private XLog() {}

    public static void attach(XposedModule module) {
        sModule = module;
    }

    public static void i(String msg) {
        XposedModule m = sModule;
        try {
            if (m != null) {
                m.log(Log.INFO, TAG, msg);
            } else {
                Log.i(TAG, msg);
            }
        } catch (Throwable ignored) {
            // Logging must never break the hook.
        }
    }

    public static void w(String msg) {
        XposedModule m = sModule;
        try {
            if (m != null) {
                m.log(Log.WARN, TAG, msg);
            } else {
                Log.w(TAG, msg);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void e(String msg, Throwable t) {
        XposedModule m = sModule;
        try {
            if (m != null) {
                m.log(Log.ERROR, TAG, msg, t);
            } else {
                Log.e(TAG, msg, t);
            }
        } catch (Throwable ignored) {
        }
    }
}
