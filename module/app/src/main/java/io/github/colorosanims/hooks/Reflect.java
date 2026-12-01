package io.github.colorosanims.hooks;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Tiny reflection helpers; everything throws loudly so a broken hook is visible in the log. */
final class Reflect {

    private Reflect() {}

    static Field field(Class<?> cls, String name) throws NoSuchFieldException {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(cls.getName() + "#" + name);
    }

    static Method method(Class<?> cls, String name, Class<?>... params) throws NoSuchMethodException {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        throw new NoSuchMethodException(cls.getName() + "#" + name);
    }

    /** First declared method with this name and parameter count (for signatures with launcher-internal types). */
    static Method methodByArity(Class<?> cls, String name, int paramCount) throws NoSuchMethodException {
        for (Method m : cls.getDeclaredMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == paramCount) {
                m.setAccessible(true);
                return m;
            }
        }
        throw new NoSuchMethodException(cls.getName() + "#" + name + "/" + paramCount);
    }
}
