/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SimulatorState;
import org.antlr.v4.runtime.dfa.DFA;
import org.junit.function.ThrowingRunnable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Shared test fixtures, reflection utilities, and stream/log capture helpers
 * for runtime-core unit test suites.
 */
public final class RuntimeCoreTestSupport {
	private RuntimeCoreTestSupport() {
	}

	public interface ThrowingAction {
		void run() throws Exception;
	}

	public interface LogCheckAction {
		void run(List<LogRecord> records) throws Exception;
	}

	public static <T> T invoke(Object target, Class<?> cls, String name, Class<?>[] types, Object... args)
			throws Exception {
		Method m = findMethod(cls, name, types);
		m.setAccessible(true);
		try {
			@SuppressWarnings("unchecked")
			T res = (T) m.invoke(target, args);
			return res;
		}
		catch (InvocationTargetException ex) {
			if (ex.getCause() instanceof Exception) {
				throw (Exception) ex.getCause();
			}
			if (ex.getCause() instanceof Error) {
				throw (Error) ex.getCause();
			}
			throw ex;
		}
	}

	public static <T> T invokeStatic(Class<?> cls, String name, Class<?>[] types, Object... args) throws Exception {
		return invoke(null, cls, name, types, args);
	}

	public static <T> T newInstance(Class<T> cls, Class<?>[] types, Object... args) throws Exception {
		Constructor<T> c = cls.getDeclaredConstructor(types);
		c.setAccessible(true);
		try {
			return c.newInstance(args);
		}
		catch (InvocationTargetException ex) {
			if (ex.getCause() instanceof Exception) {
				throw (Exception) ex.getCause();
			}
			if (ex.getCause() instanceof Error) {
				throw (Error) ex.getCause();
			}
			throw ex;
		}
	}

	public static Object getField(Object target, Class<?> cls, String name) throws Exception {
		Field f = findField(cls, name);
		f.setAccessible(true);
		return f.get(target);
	}

	public static void setField(Object target, Class<?> cls, String name, Object value) throws Exception {
		Field f = findField(cls, name);
		f.setAccessible(true);
		f.set(target, value);
	}

	private static Method findMethod(Class<?> cls, String name, Class<?>[] types) throws NoSuchMethodException {
		for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
			try {
				return c.getDeclaredMethod(name, types);
			}
			catch (NoSuchMethodException ignored) {
				// walk superclass hierarchy
			}
		}
		throw new NoSuchMethodException(cls.getName() + "." + name);
	}

	private static Field findField(Class<?> cls, String name) throws NoSuchFieldException {
		for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
			try {
				return c.getDeclaredField(name);
			}
			catch (NoSuchFieldException ignored) {
				// walk superclass hierarchy
			}
		}
		throw new NoSuchFieldException(cls.getName() + "." + name);
	}

	/**
	 * Creates a dynamic proxy implementing {@code iface} with default {@code equals},
	 * {@code hashCode}, and {@code toString} handling unless handled by {@code handler}.
	 */
	@SuppressWarnings("unchecked")
	public static <T> T proxy(final Class<T> iface, final String defaultLabel, final InvocationHandler handler) {
		return (T) Proxy.newProxyInstance(
			iface.getClassLoader(),
			new Class<?>[] { iface },
			new InvocationHandler() {
				@Override
				public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
					Object res = handler.invoke(proxy, method, args);
					if (res != UNHANDLED) {
						return res;
					}
					String n = method.getName();
					if ("equals".equals(n)) {
						return proxy == args[0];
					}
					if ("hashCode".equals(n)) {
						return System.identityHashCode(proxy);
					}
					if ("toString".equals(n)) {
						return defaultLabel;
					}
					return defaultReturn(method.getReturnType());
				}
			});
	}

	/** Sentinel returned by {@link #proxy} handlers to fall back to default Object/type behavior. */
	public static final Object UNHANDLED = new Object();

	private static Object defaultReturn(Class<?> rt) {
		if (!rt.isPrimitive()) {
			return null;
		}
		if (rt == boolean.class) {
			return Boolean.FALSE;
		}
		if (rt == int.class) {
			return Integer.valueOf(0);
		}
		if (rt == long.class) {
			return Long.valueOf(0L);
		}
		if (rt == short.class) {
			return Short.valueOf((short) 0);
		}
		if (rt == byte.class) {
			return Byte.valueOf((byte) 0);
		}
		if (rt == char.class) {
			return Character.valueOf('\0');
		}
		if (rt == float.class) {
			return Float.valueOf(0f);
		}
		if (rt == double.class) {
			return Double.valueOf(0d);
		}
		return null;
	}

	/**
	 * Runs {@code action} with JUL records on {@code loggerName} captured and parent handlers muted.
	 */
	public static List<LogRecord> withQuietLogger(String loggerName, LogCheckAction action) throws Exception {
		Logger logger = Logger.getLogger(loggerName);
		final List<LogRecord> records = new ArrayList<LogRecord>();
		Handler capture = new Handler() {
			@Override public void publish(LogRecord record) { records.add(record); }
			@Override public void flush() {}
			@Override public void close() {}
		};
		boolean prevParent = logger.getUseParentHandlers();
		logger.setUseParentHandlers(false);
		logger.addHandler(capture);
		try {
			action.run(records);
			return records;
		}
		finally {
			logger.removeHandler(capture);
			logger.setUseParentHandlers(prevParent);
		}
	}

	/** Captures {@code System.err} output produced during {@code action} without leaking to stderr. */
	public static String captureErr(ThrowingAction action) throws Exception {
		PrintStream prev = System.err;
		ByteArrayOutputStream buf = new ByteArrayOutputStream();
		System.setErr(new PrintStream(buf, true, "UTF-8"));
		try {
			action.run();
			return new String(buf.toByteArray(), StandardCharsets.UTF_8);
		}
		finally {
			System.setErr(prev);
		}
	}

	/** Captures {@code System.out} output produced during {@code action} without leaking to stdout. */
	public static String captureOut(ThrowingAction action) throws Exception {
		PrintStream prev = System.out;
		ByteArrayOutputStream buf = new ByteArrayOutputStream();
		System.setOut(new PrintStream(buf, true, "UTF-8"));
		try {
			action.run();
			return new String(buf.toByteArray(), StandardCharsets.UTF_8);
		}
		finally {
			System.setOut(prev);
		}
	}

	public static <T extends Throwable> T assertThrowsContaining(Class<T> type, String substr, ThrowingRunnable run) {
		T ex = assertThrows(type, run);
		if (substr != null) {
			String msg = ex.getMessage();
			assertTrue("Expected message containing '" + substr + "', got: " + msg,
				msg != null && msg.contains(substr));
		}
		return ex;
	}

	public static CommonToken tok(int type, String text) {
		return new CommonToken(type, text);
	}

	public static CommonToken tok(int type, String text, int channel) {
		CommonToken t = new CommonToken(type, text);
		t.setChannel(channel);
		return t;
	}

	public static CommonToken tok(int type, String text, int channel, int start, int stop, int line, int col, int idx) {
		CommonToken t = new CommonToken(type, text);
		t.setChannel(channel);
		t.setStartIndex(start);
		t.setStopIndex(stop);
		t.setLine(line);
		t.setCharPositionInLine(col);
		t.setTokenIndex(idx);
		return t;
	}

	public static CommonTokenStream commonStream(Token... tokens) {
		return new CommonTokenStream(new ListTokenSource(Arrays.asList(tokens)));
	}

	public static BufferedTokenStream bufferedStream(Token... tokens) {
		return new BufferedTokenStream(new ListTokenSource(Arrays.asList(tokens)));
	}

	/** Minimal stub {@link Recognizer} base class avoiding repetitive deprecation overrides. */
	public abstract static class StubRecognizer extends Recognizer<Token, ATNSimulator> {
		private final String[] ruleNames;
		private final String grammarFile;

		protected StubRecognizer(String grammarFile, String... ruleNames) {
			this.grammarFile = grammarFile;
			this.ruleNames = ruleNames;
		}

		@Override
		@SuppressWarnings("deprecation")
		public String[] getTokenNames() {
			return new String[0];
		}

		@Override
		public String[] getRuleNames() {
			return ruleNames;
		}

		@Override
		public String getGrammarFileName() {
			return grammarFile;
		}

		@Override
		public IntStream getInputStream() {
			return null;
		}
	}

	/** Recording {@link BaseErrorListener} capturing syntax errors and parser diagnostic events. */
	public static final class RecordingErrorListener extends BaseErrorListener {
		public final List<String> errors = new ArrayList<String>();
		public final List<String> events = new ArrayList<String>();

		@Override
		public <T extends Token> void syntaxError(Recognizer<T, ?> recognizer, T offendingSymbol,
				int line, int charPositionInLine, String msg, RecognitionException e) {
			errors.add(line + ":" + charPositionInLine + " " + msg);
		}

		@Override
		public void reportAmbiguity(Parser recognizer, DFA dfa, int startIndex, int stopIndex,
				boolean exact, BitSet ambigAlts, org.antlr.v4.runtime.atn.ATNConfigSet configs) {
			events.add("ambig:" + startIndex + ".." + stopIndex + ":" + exact + ":" + ambigAlts);
		}

		@Override
		public void reportAttemptingFullContext(Parser recognizer, DFA dfa, int startIndex, int stopIndex,
				BitSet conflictingAlts, SimulatorState conflictState) {
			events.add("fullctx:" + startIndex + ".." + stopIndex + ":" + conflictingAlts);
		}

		@Override
		public void reportContextSensitivity(Parser recognizer, DFA dfa, int startIndex, int stopIndex,
				int prediction, SimulatorState acceptState) {
			events.add("ctxsens:" + startIndex + ".." + stopIndex + ":" + prediction);
		}
	}

	/** Builds a simple linear parser ATN where {@code rule[i]} invokes {@code rule[i+1]} and leaf matches token 1. */
	public static ATN buildChainInvocationAtn(int ruleCount) {
		ATN atn = new ATN(ATNType.PARSER, 1);
		RuleStartState[] starts = new RuleStartState[ruleCount];
		RuleStopState[] stops = new RuleStopState[ruleCount];
		for (int i = 0; i < ruleCount; i++) {
			starts[i] = new RuleStartState();
			starts[i].ruleIndex = i;
			stops[i] = new RuleStopState();
			stops[i].ruleIndex = i;
			starts[i].stopState = stops[i];
			atn.addState(starts[i]);
			atn.addState(stops[i]);
		}
		for (int i = 0; i < ruleCount; i++) {
			if (i + 1 < ruleCount) {
				BasicState call = new BasicState();
				call.ruleIndex = i;
				BasicState follow = new BasicState();
				follow.ruleIndex = i;
				atn.addState(call);
				atn.addState(follow);
				starts[i].addTransition(new EpsilonTransition(call));
				call.addTransition(new RuleTransition(starts[i + 1], i + 1, 0, follow));
				follow.addTransition(new EpsilonTransition(stops[i]));
			}
			else {
				BasicState mid = new BasicState();
				mid.ruleIndex = i;
				atn.addState(mid);
				starts[i].addTransition(new AtomTransition(mid, 1));
				mid.addTransition(new EpsilonTransition(stops[i]));
			}
		}
		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;
		atn.clearDFA();
		return atn;
	}

	/** Recursively deletes a temporary directory tree, ignoring a missing root. */
	public static void deleteRecursively(Path root) throws IOException {
		if (root == null || !Files.exists(root)) {
			return;
		}
		Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
				Files.deleteIfExists(file);
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
				if (exc != null) {
					throw exc;
				}
				Files.deleteIfExists(dir);
				return FileVisitResult.CONTINUE;
			}
		});
	}
}
