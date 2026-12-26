/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.Nullable;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * Cold reflective hook-override inspection extracted from
 * {@link LexerATNSimulator} so helper-only subclasses (such as Apache Groovy's
 * and ANTLR4's {@code PositionAdjustingLexerATNSimulator}) automatically stay
 * eligible for fast DFA execution without pinning classloaders or bloating
 * {@link LexerATNSimulator}.
 */
final class LexerSimulatorHooks {

	private LexerSimulatorHooks() {
	}

	static boolean hasNoHookOverrides(Class<?> actual) {
		return NO_HOOK_OVERRIDES.get(actual);
	}

	/**
	 * Lazy holder for all non-private, non-final, non-static methods declared
	 * on {@link LexerATNSimulator} and {@link ATNSimulator} (excluding
	 * {@link LexerATNSimulator#fastDfaEligibleClass()}). Avoids eager
	 * reflective inspection in {@code LexerATNSimulator.<clinit>} on standard
	 * runs that never subclass {@link LexerATNSimulator}. {@code null} if
	 * restricted by a {@link SecurityManager}.
	 */
	private static final class HookHolder {
		@Nullable
		static final Method[] OVERRIDABLE_HOOKS = collectOverridableHooks();

		private HookHolder() {
		}
	}

	private static final ClassValue<Boolean> NO_HOOK_OVERRIDES = new ClassValue<Boolean>() {
		@Override
		protected Boolean computeValue(Class<?> type) {
			if (type == LexerATNSimulator.class) {
				return Boolean.TRUE;
			}
			Method[] hooks = HookHolder.OVERRIDABLE_HOOKS;
			if (hooks == null) {
				return Boolean.FALSE;
			}
			try {
				ClassLoader baseLoader = LexerATNSimulator.class.getClassLoader();
				String basePkg = packageName(LexerATNSimulator.class);
				for (Class<?> c = type; c != null && c != LexerATNSimulator.class; c = c.getSuperclass()) {
					boolean samePkg = c.getClassLoader() == baseLoader && basePkg.equals(packageName(c));
					for (Method hook : hooks) {
						int hm = hook.getModifiers();
						if (!Modifier.isPublic(hm) && !Modifier.isProtected(hm) && !samePkg) {
							continue;
						}
						try {
							Method sub = c.getDeclaredMethod(hook.getName(), hook.getParameterTypes());
							if (!Modifier.isPrivate(sub.getModifiers()) && !Modifier.isStatic(sub.getModifiers())) {
								return Boolean.FALSE;
							}
						}
						catch (NoSuchMethodException ignored) {
							// Subclass does not declare this hook; keep scanning.
						}
					}
				}
				return Boolean.TRUE;
			}
			catch (SecurityException | LinkageError ex) {
				return Boolean.FALSE;
			}
		}
	};

	@Nullable
	private static Method[] collectOverridableHooks() {
		try {
			List<Method> hooks = new ArrayList<Method>();
			for (Class<?> owner : new Class<?>[] { LexerATNSimulator.class, ATNSimulator.class }) {
				for (Method m : owner.getDeclaredMethods()) {
					int mods = m.getModifiers();
					if (Modifier.isPrivate(mods) || Modifier.isStatic(mods)
							|| Modifier.isFinal(mods) || m.isSynthetic()) {
						continue;
					}
					if ("fastDfaEligibleClass".equals(m.getName()) && m.getParameterTypes().length == 0) {
						continue;
					}
					hooks.add(m);
				}
			}
			return hooks.toArray(new Method[hooks.size()]);
		}
		catch (SecurityException ex) {
			return null;
		}
	}

	static String packageName(Class<?> c) {
		String name = c.getName();
		int dot = name.lastIndexOf('.');
		return dot >= 0 ? name.substring(0, dot) : "";
	}
}
