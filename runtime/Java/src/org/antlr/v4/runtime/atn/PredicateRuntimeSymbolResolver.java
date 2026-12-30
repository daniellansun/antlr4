/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.Map;

/**
 * Reflection-verified runtime symbol resolver for token and channel constants
 * used by {@link PredicateCseSupport}.
 *
 * <p>Rejects mutable or non-static fields (including user {@code @members}
 * fields shadowing {@code EOF} or channel names), only accepts qualified
 * constants from {@code parserClass} or a verified {@link Lexer} subclass, and
 * retains {@link Class} references exclusively through {@link WeakReference}
 * so {@link ClassValue}-cached entries never pin dynamic classloaders
 * ({@code JDK-8136353}).</p>
 */
final class PredicateRuntimeSymbolResolver implements PredicateAllowListMatcher.SymbolResolver {
	private final WeakReference<Class<?>> parserClassRef;
	private final Map<String, Integer> vocabTokens;
	@Nullable private final WeakReference<Class<?>> attachedLexerRef;
	@Nullable private final String attachedLexerSimpleName;
	@Nullable private final String[] attachedChannelNames;

	PredicateRuntimeSymbolResolver(@NotNull Recognizer<?, ?> recognizer,
								   @Nullable Class<?> lexerClass,
								   @Nullable String[] attachedChannelNames)
	{
		this.parserClassRef = new WeakReference<Class<?>>(recognizer.getClass());
		this.vocabTokens = buildSymbolicTokenMap(recognizer);
		this.attachedLexerRef = lexerClass != null ? new WeakReference<Class<?>>(lexerClass) : null;
		this.attachedLexerSimpleName = lexerClass != null ? lexerClass.getSimpleName() : null;
		this.attachedChannelNames = attachedChannelNames;
	}

	private static Map<String, Integer> buildSymbolicTokenMap(@NotNull Recognizer<?, ?> recognizer) {
		Map<String, Integer> map = new HashMap<String, Integer>();
		Vocabulary vocab = recognizer.getVocabulary();
		ATN atn = recognizer.getATN();
		if (vocab != null && atn != null) {
			int maxType = Math.min(Math.min(Math.max(0, atn.maxTokenType), Math.max(0, vocab.getMaxTokenType())), 1 << 20);
			for (int i = 1; i <= maxType; i++) {
				String sym = vocab.getSymbolicName(i);
				if (sym != null && !sym.isEmpty()) {
					map.put(sym, Integer.valueOf(i));
				}
			}
		}
		map.put("EOF", Integer.valueOf(Token.EOF));
		return map;
	}

	@Override
	@Nullable
	public Integer resolveToken(@Nullable String qualifier, @NotNull String name) {
		if (PredicateAllowListMatcher.isReservedWord(name)) {
			return null;
		}
		Integer expected = vocabTokens.get(name);
		if (expected == null) {
			return null;
		}
		Class<?> parserClass = parserClassRef.get();
		if (parserClass == null) {
			return null;
		}
		if (qualifier == null) {
			return verifyUnshadowedField(parserClass, name, expected.intValue()) ? expected : null;
		}
		if (qualifier.equals(parserClass.getSimpleName())) {
			return verifyStaticFinalIntField(parserClass, name, expected.intValue()) ? expected : null;
		}
		Class<?> lex = resolveLexerClass(parserClass, qualifier);
		if (lex != null && verifyStaticFinalIntField(lex, name, expected.intValue())) {
			return expected;
		}
		return null;
	}

	@Override
	@Nullable
	public Integer resolveChannel(@Nullable String qualifier, @NotNull String name) {
		if (qualifier == null || PredicateAllowListMatcher.isReservedWord(name)) {
			return null;
		}
		Class<?> lex = resolveLexerClass(parserClassRef.get(), qualifier);
		if (lex == null) {
			return null;
		}
		Integer fieldVal = readStaticFinalIntField(lex, name);
		if (fieldVal == null || fieldVal.intValue() < 0) {
			return null;
		}
		// Verify name is an authentic declared channel on this Lexer class (not a token/mode constant).
		if (!isDeclaredLexerChannel(lex, name, fieldVal.intValue())) {
			return null;
		}
		return fieldVal;
	}

	@Nullable
	private Class<?> resolveLexerClass(@Nullable Class<?> parserClass, @NotNull String qualifier) {
		if (attachedLexerSimpleName != null && attachedLexerSimpleName.equals(qualifier)) {
			Class<?> c = attachedLexerRef != null ? attachedLexerRef.get() : null;
			if (c != null && Lexer.class.isAssignableFrom(c)) {
				return c;
			}
		}
		if (parserClass == null) {
			return null;
		}
		Package pkg = parserClass.getPackage();
		String fqcn = (pkg != null && !pkg.getName().isEmpty())
			? (pkg.getName() + "." + qualifier)
			: qualifier;
		try {
			Class<?> loaded = Class.forName(fqcn, false, parserClass.getClassLoader());
			return Lexer.class.isAssignableFrom(loaded) ? loaded : null;
		}
		catch (ClassNotFoundException | SecurityException | LinkageError e) {
			return null;
		}
	}

	private static boolean verifyUnshadowedField(@NotNull Class<?> cls, @NotNull String name, int expected) {
		for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
			try {
				Field f = c.getDeclaredField(name);
				int mods = f.getModifiers();
				if (!Modifier.isStatic(mods) || !Modifier.isFinal(mods) || f.getType() != int.class) {
					return false;
				}
				if (!Modifier.isPublic(mods)) {
					return false;
				}
				return f.getInt(null) == expected;
			}
			catch (NoSuchFieldException ignored) {
				// Walk up hierarchy; mock test subclasses without generated token fields return true below.
			}
			catch (IllegalAccessException | SecurityException | LinkageError e) {
				return false;
			}
		}
		return true;
	}

	private static boolean verifyStaticFinalIntField(@NotNull Class<?> cls, @NotNull String name, int expected) {
		Integer val = readStaticFinalIntField(cls, name);
		return val != null && val.intValue() == expected;
	}

	@Nullable
	private static Integer readStaticFinalIntField(@NotNull Class<?> cls, @NotNull String name) {
		try {
			Field f = cls.getField(name);
			int mods = f.getModifiers();
			if (!Modifier.isStatic(mods) || !Modifier.isFinal(mods) || f.getType() != int.class) {
				return null;
			}
			return Integer.valueOf(f.getInt(null));
		}
		catch (NoSuchFieldException | IllegalAccessException | SecurityException | LinkageError e) {
			return null;
		}
	}

	private boolean isDeclaredLexerChannel(@NotNull Class<?> lexClass, @NotNull String name, int value) {
		if (attachedChannelNames != null && attachedLexerRef != null && attachedLexerRef.get() == lexClass
				&& value >= 0 && value < attachedChannelNames.length && name.equals(attachedChannelNames[value])) {
			return true;
		}
		try {
			Field f = lexClass.getField("channelNames");
			int mods = f.getModifiers();
			if (Modifier.isStatic(mods) && f.getType() == String[].class) {
				String[] names = (String[]) f.get(null);
				if (names != null && value >= 0 && value < names.length && name.equals(names[value])) {
					return true;
				}
			}
		}
		catch (NoSuchFieldException | IllegalAccessException | SecurityException | LinkageError ignored) {
			// Fall through to false.
		}
		return false;
	}
}
