/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.stringtemplate.v4.Interpreter;
import org.stringtemplate.v4.ModelAdaptor;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.misc.STNoSuchPropertyException;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.Map;

/**
 * Lock-free, zero-exception-probing {@link ModelAdaptor} replacing StringTemplate 4's
 * synchronized {@code ObjectModelAdaptor} during ANTLR 4 code generation.
 *
 * <p>Scans each class's public zero-argument accessor methods ({@code getX},
 * {@code isX}, {@code hasX}) and public fields once via {@link ClassValue}
 * (ClassLoader-leak safe), preserving ST4's exact lookup precedence
 * ({@code getX > isX > hasX > field X}) without throwing and catching
 * {@link NoSuchMethodException} for every field access or synchronizing on a
 * global cache map.</p>
 */
final class FastObjectModelAdaptor implements ModelAdaptor<Object> {
	static final FastObjectModelAdaptor INSTANCE = new FastObjectModelAdaptor();

	private static final ClassValue<Map<String, Member>> MEMBER_CACHE = new ClassValue<Map<String, Member>>() {
		@Override
		protected Map<String, Member> computeValue(Class<?> type) {
			return buildMemberIndex(type);
		}
	};

	private FastObjectModelAdaptor() {
	}

	@Override
	public Object getProperty(Interpreter interp, ST self, Object o, Object property, String propertyName)
		throws STNoSuchPropertyException
	{
		if (o == null) {
			throw new NullPointerException("o");
		}
		Class<?> c = o.getClass();
		if (property == null) {
			return throwNoSuchProperty(c, propertyName, null);
		}
		Member member = MEMBER_CACHE.get(c).get(propertyName);
		if (member == null) {
			return throwNoSuchProperty(c, propertyName, null);
		}
		try {
			if (member instanceof Method) {
				return ((Method) member).invoke(o);
			}
			return ((Field) member).get(o);
		}
		catch (IllegalAccessException ex) {
			return throwNoSuchProperty(c, propertyName, ex);
		}
		catch (IllegalArgumentException ex) {
			return throwNoSuchProperty(c, propertyName, ex);
		}
		catch (InvocationTargetException ex) {
			return throwNoSuchProperty(c, propertyName, ex);
		}
	}

	private static Object throwNoSuchProperty(Class<?> c, String propertyName, Exception cause) {
		throw new STNoSuchPropertyException(cause, null, c.getName() + "." + propertyName);
	}

	/**
	 * Builds a read-only property-to-{@link Member} map matching ST4's exact
	 * {@code ObjectModelAdaptor.findMember} precedence:
	 * {@code get<Cap>} &gt; {@code is<Cap>} &gt; {@code has<Cap>} &gt; public field.
	 *
	 * <p>When a method is declared on a non-public concrete class (for example,
	 * {@code java.util.Collections$EmptyList} or {@code java.util.HashMap$Node}),
	 * this indexer first resolves the matching public zero-argument declaration on
	 * an accessible public superclass or public interface so invocation succeeds
	 * on JDK 9–25 strong encapsulation without {@code --add-opens} or
	 * {@code InaccessibleObjectException}.</p>
	 *
	 * <p>Note: ST4's {@code ObjectModelAdaptor} computes {@code Character.toUpperCase(p.charAt(0)) + p.substring(1)},
	 * so both {@code foo} and {@code Foo} map to {@code getFoo}/{@code isFoo}/{@code hasFoo}.
	 * Storing both lower-initial and upper-initial keys guarantees identical
	 * behavior for capitalized and lowercased property queries.</p>
	 */
	private static Map<String, Member> buildMemberIndex(Class<?> type) {
		Field[] fields = type.getFields();
		Method[] methods = type.getMethods();
		Map<String, Member> map = new HashMap<String, Member>(Math.max(16, (fields.length + methods.length) * 2));
		// Track priority per key: 1=field, 2=has, 3=is, 4=get
		Map<String, Integer> prio = new HashMap<String, Integer>(Math.max(16, (fields.length + methods.length) * 2));

		for (int i = 0; i < fields.length; i++) {
			Field f = fields[i];
			if (!ensureFieldAccessible(f)) {
				continue;
			}
			putFieldIfBetter(map, prio, f.getName(), f);
		}

		for (int i = 0; i < methods.length; i++) {
			Method m = methods[i];
			if (m.getParameterTypes().length != 0) {
				continue;
			}
			String name = m.getName();
			int len = name.length();
			int p;
			int prefixLen;
			if (len > 3 && name.startsWith("get")) {
				p = 4;
				prefixLen = 3;
			}
			else if (len > 2 && name.startsWith("is")) {
				p = 3;
				prefixLen = 2;
			}
			else if (len > 3 && name.startsWith("has")) {
				p = 2;
				prefixLen = 3;
			}
			else {
				continue;
			}
			char first = name.charAt(prefixLen);
			if (Character.toUpperCase(first) != first) {
				continue;
			}
			Method accessible = resolveAccessibleMethod(type, m);
			if (accessible == null) {
				continue;
			}
			boolean nonBridge = !m.isBridge();
			String capProp = name.substring(prefixLen);
			putMethodIfBetter(map, prio, capProp, accessible, p, nonBridge);
			char lower = Character.toLowerCase(first);
			if (lower != first) {
				String lowerProp = capProp.length() == 1
					? String.valueOf(lower)
					: (lower + capProp.substring(1));
				putMethodIfBetter(map, prio, lowerProp, accessible, p, nonBridge);
			}
		}
		return map;
	}

	private static void putFieldIfBetter(Map<String, Member> map, Map<String, Integer> prio,
										 String key, Field field) {
		Integer existing = prio.get(key);
		if (existing == null) {
			map.put(key, field);
			prio.put(key, Integer.valueOf(1));
			return;
		}
		if (existing.intValue() == 1) {
			Member prev = map.get(key);
			if (prev instanceof Field
					&& prev.getDeclaringClass() != field.getDeclaringClass()
					&& prev.getDeclaringClass().isAssignableFrom(field.getDeclaringClass())) {
				map.put(key, field);
			}
		}
	}

	private static void putMethodIfBetter(Map<String, Member> map, Map<String, Integer> prio,
										  String key, Method method, int rank, boolean nonBridge) {
		// Encode non-bridge preference in bit 0 so non-bridge deterministically beats bridge at equal rank.
		int weightedRank = (rank << 1) | (nonBridge ? 1 : 0);
		Integer existing = prio.get(key);
		if (existing == null || weightedRank > existing.intValue()) {
			map.put(key, method);
			prio.put(key, Integer.valueOf(weightedRank));
		}
	}

	private static Method resolveAccessibleMethod(Class<?> type, Method m) {
		if (Modifier.isPublic(m.getDeclaringClass().getModifiers())) {
			return m;
		}
		Method publicDecl = findPublicSuperOrInterfaceMethod(type, m.getName());
		if (publicDecl != null) {
			return publicDecl;
		}
		try {
			m.setAccessible(true);
			return m;
		}
		catch (RuntimeException ignored) {
			// Covers SecurityException and JDK 9+ InaccessibleObjectException cleanly in Java 8 bytecode
			return null;
		}
	}

	private static Method findPublicSuperOrInterfaceMethod(Class<?> type, String methodName) {
		for (Class<?> cur = type; cur != null; cur = cur.getSuperclass()) {
			if (Modifier.isPublic(cur.getModifiers())) {
				Method found = findDeclaredPublicZeroArg(cur, methodName, true);
				if (found != null) {
					return found;
				}
			}
			Method ifaceMethod = findPublicInterfaceMethod(cur.getInterfaces(), methodName);
			if (ifaceMethod != null) {
				return ifaceMethod;
			}
		}
		return null;
	}

	private static Method findPublicInterfaceMethod(Class<?>[] interfaces, String methodName) {
		for (int i = 0; i < interfaces.length; i++) {
			Class<?> iface = interfaces[i];
			if (Modifier.isPublic(iface.getModifiers())) {
				Method found = findDeclaredPublicZeroArg(iface, methodName, false);
				if (found != null) {
					return found;
				}
			}
			Method superFound = findPublicInterfaceMethod(iface.getInterfaces(), methodName);
			if (superFound != null) {
				return superFound;
			}
		}
		return null;
	}

	private static Method findDeclaredPublicZeroArg(Class<?> cls, String methodName, boolean allowStatic) {
		Method[] declared = cls.getDeclaredMethods();
		Method bridgeCandidate = null;
		for (int i = 0; i < declared.length; i++) {
			Method dm = declared[i];
			if (Modifier.isPublic(dm.getModifiers())
					&& (allowStatic || !Modifier.isStatic(dm.getModifiers()))
					&& dm.getParameterTypes().length == 0
					&& methodName.equals(dm.getName())) {
				if (!dm.isBridge()) {
					return dm;
				}
				if (bridgeCandidate == null) {
					bridgeCandidate = dm;
				}
			}
		}
		return bridgeCandidate;
	}

	private static boolean ensureFieldAccessible(Field f) {
		if (Modifier.isPublic(f.getDeclaringClass().getModifiers())) {
			return true;
		}
		try {
			f.setAccessible(true);
			return true;
		}
		catch (RuntimeException ignored) {
			// Covers SecurityException and JDK 9+ InaccessibleObjectException cleanly in Java 8 bytecode
			return false;
		}
	}
}
