/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * Shared reflective field/method/constructor access helpers for runtime unit tests.
 */
public final class ReflectTestSupport {
	private ReflectTestSupport() {
	}

	public static Field findField(Class<?> cls, String name) {
		for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
			try {
				Field f = c.getDeclaredField(name);
				f.setAccessible(true);
				return f;
			}
			catch (NoSuchFieldException ignored) {
				// walk superclass hierarchy
			}
		}
		throw new AssertionError("Field not found: " + cls.getName() + "." + name);
	}

	public static Method findMethod(Class<?> cls, String name, Class<?>... paramTypes) {
		for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
			try {
				Method m = c.getDeclaredMethod(name, paramTypes);
				m.setAccessible(true);
				return m;
			}
			catch (NoSuchMethodException ignored) {
				// walk superclass hierarchy
			}
		}
		throw new AssertionError("Method not found: " + cls.getName() + "." + name);
	}

	public static Object getField(Object target, String name) {
		try {
			return findField(target.getClass(), name).get(target);
		}
		catch (IllegalAccessException e) {
			throw new AssertionError(e);
		}
	}

	public static Object getStaticField(Class<?> cls, String name) {
		try {
			return findField(cls, name).get(null);
		}
		catch (IllegalAccessException e) {
			throw new AssertionError(e);
		}
	}

	public static void setField(Object target, String name, Object value) {
		try {
			findField(target.getClass(), name).set(target, value);
		}
		catch (IllegalAccessException e) {
			throw new AssertionError(e);
		}
	}

	public static void setStaticField(Class<?> cls, String name, Object value) {
		try {
			findField(cls, name).set(null, value);
		}
		catch (IllegalAccessException e) {
			throw new AssertionError(e);
		}
	}

	public static Object invoke(Object target, String name, Class<?>[] paramTypes, Object... args) {
		try {
			return findMethod(target.getClass(), name, paramTypes).invoke(target, args);
		}
		catch (InvocationTargetException e) {
			throw unwrap(e.getCause());
		}
		catch (IllegalAccessException e) {
			throw new AssertionError(e);
		}
	}

	public static Object invokeStatic(Class<?> cls, String name, Class<?>[] paramTypes, Object... args) {
		try {
			return findMethod(cls, name, paramTypes).invoke(null, args);
		}
		catch (InvocationTargetException e) {
			throw unwrap(e.getCause());
		}
		catch (IllegalAccessException e) {
			throw new AssertionError(e);
		}
	}

	public static <T> T newInstance(Class<T> cls, Class<?>[] paramTypes, Object... args) {
		try {
			Constructor<T> ctor = cls.getDeclaredConstructor(paramTypes);
			ctor.setAccessible(true);
			return ctor.newInstance(args);
		}
		catch (InvocationTargetException e) {
			throw unwrap(e.getCause());
		}
		catch (Exception e) {
			throw new AssertionError(e);
		}
	}

	private static RuntimeException unwrap(Throwable cause) {
		if (cause instanceof RuntimeException) {
			return (RuntimeException) cause;
		}
		if (cause instanceof Error) {
			throw (Error) cause;
		}
		throw new AssertionError(cause);
	}
}
