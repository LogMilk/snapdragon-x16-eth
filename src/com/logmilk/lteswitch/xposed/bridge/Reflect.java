package com.logmilk.lteswitch.xposed.bridge;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * Minimal replacement for the legacy {@code XposedHelpers} reflection utilities.
 *
 * <p>The modern (libxposed API 102) framework intentionally ships no helper library, so the module
 * carries the small subset it needs. Semantics mirror {@code XposedHelpers}: lookups walk the
 * class hierarchy, matched parameters allow boxing/unboxing and {@code null}, and invocation
 * failures are unwrapped from {@link InvocationTargetException}.</p>
 */
public final class Reflect {

    private Reflect() {}

    // ---------------------------------------------------------------- class lookup

    public static Class<?> findClassIfExists(String name, ClassLoader cl) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable t) {
            return null;
        }
    }

    public static Class<?> findClass(String name, ClassLoader cl) throws ClassNotFoundException {
        return Class.forName(name, false, cl);
    }

    // ---------------------------------------------------------------- instantiation

    public static Object newInstance(Class<?> cls, Object... args) throws Exception {
        Constructor<?> ctor = findConstructor(cls, args);
        if (ctor == null) {
            throw new NoSuchMethodException(cls.getName() + ".<init>" + signatureOf(args));
        }
        ctor.setAccessible(true);
        try {
            return ctor.newInstance(args);
        } catch (InvocationTargetException e) {
            throw rethrow(e);
        }
    }

    private static Constructor<?> findConstructor(Class<?> cls, Object[] args) {
        for (Constructor<?> ctor : cls.getDeclaredConstructors()) {
            if (matches(ctor.getParameterTypes(), args)) return ctor;
        }
        return null;
    }

    // ---------------------------------------------------------------- methods

    public static Object callMethod(Object obj, String name, Object... args) throws Exception {
        if (obj == null) {
            throw new NullPointerException("callMethod(" + name + ") on null");
        }
        Method m = findMethod(obj.getClass(), name, args);
        if (m == null) {
            throw new NoSuchMethodException(obj.getClass().getName() + "#" + name + signatureOf(args));
        }
        m.setAccessible(true);
        try {
            return m.invoke(obj, args);
        } catch (InvocationTargetException e) {
            throw rethrow(e);
        }
    }

    public static Object callStaticMethod(Class<?> cls, String name, Object... args) throws Exception {
        Method m = findMethod(cls, name, args);
        if (m == null || !Modifier.isStatic(m.getModifiers())) {
            throw new NoSuchMethodException(cls.getName() + "#" + name + signatureOf(args));
        }
        m.setAccessible(true);
        try {
            return m.invoke(null, args);
        } catch (InvocationTargetException e) {
            throw rethrow(e);
        }
    }

    /**
     * Finds a method by name/arity in the class hierarchy (and implemented interfaces), preferring
     * the most derived declaration. The legacy helper behaved the same way.
     */
    private static Method findMethod(Class<?> cls, String name, Object[] args) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            Method hit = findDeclaredMethod(c, name, args, false);
            if (hit != null) return hit;
        }
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            Method hit = findDeclaredMethod(c, name, args, true);
            if (hit != null) return hit;
        }
        return null;
    }

    private static Method findDeclaredMethod(Class<?> cls, String name, Object[] args, boolean staticOnly) {
        for (Method m : cls.getDeclaredMethods()) {
            if (!m.getName().equals(name)) continue;
            if (Modifier.isAbstract(m.getModifiers())) continue;
            if (staticOnly != Modifier.isStatic(m.getModifiers())) continue;
            if (matches(m.getParameterTypes(), args)) return m;
        }
        return null;
    }

    // ---------------------------------------------------------------- fields

    public static Object getObjectField(Object obj, String name) throws NoSuchFieldException,
            IllegalAccessException {
        return field(obj.getClass(), name).get(obj);
    }

    public static void setObjectField(Object obj, String name, Object value) throws NoSuchFieldException,
            IllegalAccessException {
        field(obj.getClass(), name).set(obj, value);
    }

    public static int getIntField(Object obj, String name) throws NoSuchFieldException,
            IllegalAccessException {
        return field(obj.getClass(), name).getInt(obj);
    }

    public static void setIntField(Object obj, String name, int value) throws NoSuchFieldException,
            IllegalAccessException {
        field(obj.getClass(), name).setInt(obj, value);
    }

    public static boolean getBooleanField(Object obj, String name) throws NoSuchFieldException,
            IllegalAccessException {
        return field(obj.getClass(), name).getBoolean(obj);
    }

    public static void setBooleanField(Object obj, String name, boolean value)
            throws NoSuchFieldException, IllegalAccessException {
        field(obj.getClass(), name).setBoolean(obj, value);
    }

    private static Field field(Class<?> cls, String name) throws NoSuchFieldException {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                // keep walking up
            }
        }
        throw new NoSuchFieldException(cls.getName() + "#" + name);
    }

    // ---------------------------------------------------------------- matching helpers

    private static boolean matches(Class<?>[] types, Object[] args) {
        if (types.length != args.length) return false;
        for (int i = 0; i < types.length; i++) {
            if (!accepts(types[i], args[i])) return false;
        }
        return true;
    }

    private static boolean accepts(Class<?> type, Object arg) {
        if (arg == null) return !type.isPrimitive();
        Class<?> boxed = box(type);
        return boxed.isInstance(arg);
    }

    private static Class<?> box(Class<?> type) {
        if (!type.isPrimitive()) return type;
        if (type == int.class) return Integer.class;
        if (type == long.class) return Long.class;
        if (type == boolean.class) return Boolean.class;
        if (type == byte.class) return Byte.class;
        if (type == char.class) return Character.class;
        if (type == short.class) return Short.class;
        if (type == float.class) return Float.class;
        if (type == double.class) return Double.class;
        return type;
    }

    private static String signatureOf(Object[] args) {
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < args.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(args[i] == null ? "null" : args[i].getClass().getName());
        }
        return sb.append(')').toString();
    }

    private static Exception rethrow(InvocationTargetException e) {
        Throwable cause = e.getCause();
        if (cause instanceof Exception) return (Exception) cause;
        if (cause instanceof Error) throw (Error) cause;
        return e;
    }
}
