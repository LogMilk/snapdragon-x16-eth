package com.logmilk.lteswitch.xposed.bridge;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * Hook installation helpers replacing the legacy {@code XposedBridge.hookAllMethods} /
 * {@code hookAllConstructors} entry points.
 *
 * <p>libxposed API 102 hooks one {@link Executable} at a time, so the "all" variants enumerate the
 * class hierarchy themselves — the same classes of methods the legacy API used to match.</p>
 */
public final class Hooks {

    private Hooks() {}

    /** Hooks every declared method with the given name, walking superclasses like the legacy API. */
    public static void hookAllMethods(XposedModule module, Class<?> clazz, String methodName,
                                      MethodHook callback) {
        if (clazz == null) return;
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            Method[] methods;
            try {
                methods = c.getDeclaredMethods();
            } catch (Throwable t) {
                XLog.e("cannot enumerate " + c.getName(), t);
                continue;
            }
            for (Method m : methods) {
                if (!m.getName().equals(methodName)) continue;
                if (Modifier.isAbstract(m.getModifiers())) continue;
                hook(module, m, callback);
            }
        }
    }

    /** Hooks every constructor declared by the class. */
    public static void hookAllConstructors(XposedModule module, Class<?> clazz, MethodHook callback) {
        if (clazz == null) return;
        for (Constructor<?> ctor : clazz.getDeclaredConstructors()) {
            hook(module, ctor, callback);
        }
    }

    /** Hooks one executable. Never throws: a failed hook is logged and the module keeps going. */
    public static void hook(XposedModule module, Executable executable, MethodHook callback) {
        try {
            // Framework methods can be AOT-inlined into their callers; ask the framework to
            // deoptimize so the hook is actually observed.
            try {
                module.deoptimize(executable);
            } catch (Throwable ignored) {
            }
            module.hook(executable)
                    .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                    .intercept(callback);
            XLog.i("hooked " + describe(executable));
        } catch (Throwable t) {
            XLog.e("hook failed: " + describe(executable), t);
        }
    }

    private static String describe(Executable executable) {
        Class<?> c = executable.getDeclaringClass();
        if (executable instanceof Method) {
            return c.getName() + "#" + executable.getName();
        }
        return c.getName() + ".<init>";
    }
}
