/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ParseInfo;
import org.antlr.v4.runtime.misc.Args;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Utils;

import java.lang.ref.Reference;
import java.lang.ref.SoftReference;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;

/**
 * Base class for ANTLR generated lexers, parsers, and tree/ATN interpreters,
 * managing vocabularies, ATN execution state, error listeners, and optional
 * allow-listed semantic-predicate introspection.
 *
 * @param <Symbol> the input element type consumed by this recognizer
 * @param <ATNInterpreter> the {@link ATNSimulator} backing this recognizer
 */
public abstract class Recognizer<Symbol, ATNInterpreter extends ATNSimulator> {
	/**
	 * Token type of the end-of-file symbol.
	 */
	public static final int EOF=-1;

	private static final Map<Vocabulary, Map<String, Integer>> tokenTypeMapCache =
		new WeakHashMap<>();
	private static final Map<String[], Map<String, Integer>> ruleIndexMapCache =
		new WeakHashMap<>();

	/**
	 * Lock-free, ClassLoader-unloadable single-entry per-class cache slot with
	 * weak key references and weak/soft value references. Generated recognizers
	 * with constant class-level metadata hit lock-free via one volatile load
	 * and reference-identity check without pinning {@link ATN}, custom
	 * {@link Vocabulary}, or dynamic {@link ClassLoader} instances
	 * ({@code JDK-8136353}). Cleared references are CAS-refreshed in place;
	 * recognizers observing genuinely distinct live keys transition
	 * monotonically to {@link #DYNAMIC}.
	 */
	static final class IdentityCacheSlot {
		static final Object DYNAMIC = new Object();

		private static final AtomicReferenceFieldUpdater<IdentityCacheSlot, Object> STATE_UPDATER =
			AtomicReferenceFieldUpdater.newUpdater(IdentityCacheSlot.class, Object.class, "state");

		static final class Entry {
			final WeakReference<Object> keyRef;
			final Reference<Object> valueRef;

			Entry(Object key, Object value, boolean softValue) {
				this.keyRef = new WeakReference<Object>(key);
				this.valueRef = softValue
					? new SoftReference<Object>(value)
					: new WeakReference<Object>(value);
			}
		}

		volatile Object state;

		IdentityCacheSlot(Object initialState) {
			this.state = initialState;
		}

		static ClassValue<IdentityCacheSlot> newClassCache() {
			return new ClassValue<IdentityCacheSlot>() {
				/**
				 * Returns a cache slot that starts dynamic for interpreters and empty otherwise.
				 *
				 * @param type recognizer class being cached
				 * @return the new slot
				 */
				@Override
				protected IdentityCacheSlot computeValue(Class<?> type) {
					Object initial = (ParserInterpreter.class.isAssignableFrom(type)
						|| LexerInterpreter.class.isAssignableFrom(type))
						? DYNAMIC
						: null;
					return new IdentityCacheSlot(initial);
				}
			};
		}

		void publishOrRefresh(Object expectedState, Object key, Object value, boolean softValue) {
			if (expectedState == DYNAMIC) {
				return;
			}
			if (expectedState instanceof Entry) {
				Object prevKey = ((Entry) expectedState).keyRef.get();
				if (prevKey != null && prevKey != key) {
					STATE_UPDATER.compareAndSet(this, expectedState, DYNAMIC);
					return;
				}
			}
			STATE_UPDATER.compareAndSet(this, expectedState, new Entry(key, value, softValue));
		}

		void markDynamicIfDistinctKey(Object expectedState, Object key) {
			if (expectedState instanceof Entry) {
				Object prevKey = ((Entry) expectedState).keyRef.get();
				if (prevKey != null && prevKey != key) {
					STATE_UPDATER.compareAndSet(this, expectedState, DYNAMIC);
				}
			}
		}
	}

	private static final ClassValue<IdentityCacheSlot> tokenTypeClassCache =
		IdentityCacheSlot.newClassCache();
	private static final ClassValue<IdentityCacheSlot> ruleIndexClassCache =
		IdentityCacheSlot.newClassCache();

	private static final ANTLRErrorListener<?>[] EMPTY_LISTENERS = new ANTLRErrorListener<?>[0];
	static final ANTLRErrorListener<?>[] DEFAULT_LISTENERS =
		new ANTLRErrorListener<?>[] { ConsoleErrorListener.INSTANCE };

	@SuppressWarnings("rawtypes")
	private static final AtomicReferenceFieldUpdater<Recognizer, ANTLRErrorListener[]> LISTENERS_UPDATER =
		AtomicReferenceFieldUpdater.newUpdater(Recognizer.class, ANTLRErrorListener[].class, "_listeners");

	/**
	 * Copy-on-write snapshot array of registered error listeners. Starts on the
	 * shared {@link #DEFAULT_LISTENERS} singleton so constructing a recognizer
	 * or calling {@link #removeErrorListeners()} performs zero allocations and
	 * zero lock acquisitions.
	 */
	@NotNull
	private volatile ANTLRErrorListener<?>[] _listeners = DEFAULT_LISTENERS;

	/**
	 * ATN interpreter that drives prediction for this recognizer.
	 */
	protected ATNInterpreter _interp;

	private int _stateNumber = -1;

	/** Used to print out token names like ID during debugging and
	 *  error reporting.  The generated parsers implement a method
	 *  that overrides this to point to their String[] tokenNames.
	 *
	 * @return the token names used for debugging and error reporting
	 * @deprecated Use {@link #getVocabulary()} instead.
	 */
	@Deprecated
	public abstract String[] getTokenNames();

	/**
	 * Returns the rule names indexed by rule index.
	 * A recognizer may return {@code null} when it has no rule names.
	 *
	 * @return the rule names, or {@code null} when none are available
	 */
	public abstract String[] getRuleNames();

	/**
	 * Get the vocabulary used by the recognizer.
	 *
	 * @return A {@link Vocabulary} instance providing information about the
	 * vocabulary used by the grammar.
	 */
	@NotNull
	@SuppressWarnings("deprecation")
	public Vocabulary getVocabulary() {
		return VocabularyImpl.fromTokenNames(getTokenNames());
	}

	/**
	 * Get a map from token names to token types.
	 *
	 * <p>Used for XPath and tree pattern compilation.</p>
	 *
	 * @return an unmodifiable map from literal and symbolic names, including {@code "EOF"}, to token types
	 */
	@NotNull
	@SuppressWarnings("unchecked")
	public Map<String, Integer> getTokenTypeMap() {
		Vocabulary vocabulary = getVocabulary();
		IdentityCacheSlot slot = tokenTypeClassCache.get(getClass());
		Object state = slot.state;
		if (state instanceof IdentityCacheSlot.Entry) {
			IdentityCacheSlot.Entry entry = (IdentityCacheSlot.Entry) state;
			if (entry.keyRef.get() == vocabulary) {
				Object cached = entry.valueRef.get();
				if (cached != null) {
					return (Map<String, Integer>) cached;
				}
			}
		}
		return getTokenTypeMapSlow(vocabulary, slot, state);
	}

	@NotNull
	private Map<String, Integer> getTokenTypeMapSlow(Vocabulary vocabulary, IdentityCacheSlot slot, Object state) {
		slot.markDynamicIfDistinctKey(state, vocabulary);
		Map<String, Integer> result;
		synchronized (tokenTypeMapCache) {
			result = tokenTypeMapCache.get(vocabulary);
			if (result == null) {
				result = new HashMap<>();
				int maxTokenType = Math.min(Math.min(getATN().maxTokenType, vocabulary.getMaxTokenType()), 1 << 20);
				for (int i = 0; i <= maxTokenType; i++) {
					String literalName = vocabulary.getLiteralName(i);
					if (literalName != null) {
						result.put(literalName, i);
					}

					String symbolicName = vocabulary.getSymbolicName(i);
					if (symbolicName != null) {
						result.put(symbolicName, i);
					}
				}

				result.put("EOF", Token.EOF);
				result = Collections.unmodifiableMap(result);
				tokenTypeMapCache.put(vocabulary, result);
			}
		}
		slot.publishOrRefresh(state, vocabulary, result, false);
		return result;
	}

	/**
	 * Get a map from rule names to rule indexes.
	 *
	 * <p>Used for XPath and tree pattern compilation.</p>
	 *
	 * @return an unmodifiable map from rule names to rule indexes
	 * @throws UnsupportedOperationException when {@link #getRuleNames()} returns {@code null}
	 */
	@NotNull
	@SuppressWarnings("unchecked")
	public Map<String, Integer> getRuleIndexMap() {
		String[] ruleNames = getRuleNames();
		if (ruleNames == null) {
			throw new UnsupportedOperationException("The current recognizer does not provide a list of rule names.");
		}

		IdentityCacheSlot slot = ruleIndexClassCache.get(getClass());
		Object state = slot.state;
		if (state instanceof IdentityCacheSlot.Entry) {
			IdentityCacheSlot.Entry entry = (IdentityCacheSlot.Entry) state;
			if (entry.keyRef.get() == ruleNames) {
				Object cached = entry.valueRef.get();
				if (cached != null) {
					return (Map<String, Integer>) cached;
				}
			}
		}
		return getRuleIndexMapSlow(ruleNames, slot, state);
	}

	@NotNull
	private Map<String, Integer> getRuleIndexMapSlow(String[] ruleNames, IdentityCacheSlot slot, Object state) {
		slot.markDynamicIfDistinctKey(state, ruleNames);
		Map<String, Integer> result;
		synchronized (ruleIndexMapCache) {
			result = ruleIndexMapCache.get(ruleNames);
			if (result == null) {
				result = Collections.unmodifiableMap(Utils.toMap(ruleNames));
				ruleIndexMapCache.put(ruleNames, result);
			}
		}
		slot.publishOrRefresh(state, ruleNames, result, false);
		return result;
	}

	/**
	 * Returns the token type for {@code tokenName}.
	 *
	 * @param tokenName literal name, symbolic name, or {@code "EOF"}
	 * @return the token type, or {@link Token#INVALID_TYPE} when the name is unknown
	 */
	public int getTokenType(String tokenName) {
		Integer ttype = getTokenTypeMap().get(tokenName);
		if ( ttype!=null ) return ttype;
		return Token.INVALID_TYPE;
	}

	/**
	 * If this recognizer was generated, it will have a serialized ATN
	 * representation of the grammar.
	 *
	 * <p>For interpreters, we don't know their serialized ATN despite having
	 * created the interpreter from it.</p>
	 *
	 * @return the serialized ATN
	 * @throws UnsupportedOperationException when this recognizer has no serialized ATN
	 */
	@NotNull
	public String getSerializedATN() {
		throw new UnsupportedOperationException("there is no serialized ATN");
	}

	/** For debugging and other purposes, might want the grammar name.
	 *  Have ANTLR generate an implementation for this method.
	 *
	 * @return the grammar file name
	 */
	public abstract String getGrammarFileName();

	/**
	 * Get the {@link ATN} used by the recognizer for prediction.
	 *
	 * @return The {@link ATN} used by the recognizer for prediction.
	 */
	@NotNull
	public ATN getATN() {
		return _interp.atn;
	}

	/**
	 * Get the ATN interpreter used by the recognizer for prediction.
	 *
	 * @return The ATN interpreter used by the recognizer for prediction.
	 */
	@NotNull
	public ATNInterpreter getInterpreter() {
		return _interp;
	}

	/** If profiling during the parse/lex, this will return DecisionInfo records
	 *  for each decision in recognizer in a ParseInfo object.
	 *
	 * @return those records, or {@code null} when this recognizer does not record them
	 * @since 4.3
	 */
	public ParseInfo getParseInfo() {
		return null;
	}

	/**
	 * Set the ATN interpreter used by the recognizer for prediction.
	 *
	 * @param interpreter The ATN interpreter used by the recognizer for
	 * prediction.
	 */
	public void setInterpreter(@NotNull ATNInterpreter interpreter) {
		_interp = interpreter;
	}

	/**
	 * Returns the error header for {@code e}, normally the line and character position
	 * of the offending token.
	 *
	 * @param e exception whose offending token supplies the position
	 * @return text of the form {@code line L:C}
	 */
	@NotNull
	public String getErrorHeader(@NotNull RecognitionException e) {
		int line = e.getOffendingToken().getLine();
		int charPositionInLine = e.getOffendingToken().getCharPositionInLine();
		return "line "+line+":"+charPositionInLine;
	}

	/** How should a token be displayed in an error message? The default
	 *  is to display just the text, but during development you might
	 *  want to have a lot of information spit out.  Override in that case
	 *  to use t.toString() (which, for CommonToken, dumps everything about
	 *  the token). This is better than forcing you to override a method in
	 *  your token objects because you don't have to go modify your lexer
	 *  so that it creates a new Java type.
	 *
	 * @param t token to display
	 * @return a quoted display string, or {@code "<no token>"} when {@code t} is {@code null}
	 * @deprecated This method is not called by the ANTLR 4 Runtime. Specific
	 * implementations of {@link ANTLRErrorStrategy} may provide a similar
	 * feature when necessary. For example, see
	 * {@link DefaultErrorStrategy#getTokenErrorDisplay}.
	 */
	@Deprecated
	public String getTokenErrorDisplay(Token t) {
		if ( t==null ) return "<no token>";
		String s = t.getText();
		if ( s==null ) {
			if ( t.getType()==Token.EOF ) {
				s = "<EOF>";
			}
			else {
				s = "<"+t.getType()+">";
			}
		}
		s = s.replace("\n","\\n");
		s = s.replace("\r","\\r");
		s = s.replace("\t","\\t");
		return "'"+s+"'";
	}

	/** Package-private hook invoked whenever {@link #_listeners} changes. */
	void onErrorListenersChanged() {
	}

	/** Package-private lock-free snapshot of the current error listener array. */
	final ANTLRErrorListener<?>[] getErrorListenersSnapshot() {
		return _listeners;
	}

	/**
	 * Adds {@code listener} to the copy-on-write listener list.
	 *
	 * @param listener listener to add
	 * @exception NullPointerException if {@code listener} is {@code null}.
	 */
	public void addErrorListener(@NotNull ANTLRErrorListener<? super Symbol> listener) {
		Args.notNull("listener", listener);
		for (;;) {
			ANTLRErrorListener<?>[] current = _listeners;
			ANTLRErrorListener<?>[] next = Arrays.copyOf(current, current.length + 1);
			next[current.length] = listener;
			if (LISTENERS_UPDATER.compareAndSet(this, current, next)) {
				onErrorListenersChanged();
				return;
			}
		}
	}

	/**
	 * Removes the first listener equal to {@code listener}.
	 * Does nothing when that listener is absent.
	 *
	 * @param listener listener to remove
	 */
	public void removeErrorListener(@NotNull ANTLRErrorListener<? super Symbol> listener) {
		for (;;) {
			ANTLRErrorListener<?>[] current = _listeners;
			int len = current.length;
			int idx = -1;
			for (int i = 0; i < len; i++) {
				if (listener == null ? current[i] == null : listener.equals(current[i])) {
					idx = i;
					break;
				}
			}
			if (idx < 0) {
				return;
			}
			ANTLRErrorListener<?>[] next;
			if (len == 1) {
				next = EMPTY_LISTENERS;
			}
			else {
				next = new ANTLRErrorListener<?>[len - 1];
				if (idx > 0) {
					System.arraycopy(current, 0, next, 0, idx);
				}
				int tail = len - idx - 1;
				if (tail > 0) {
					System.arraycopy(current, idx + 1, next, idx, tail);
				}
			}
			if (LISTENERS_UPDATER.compareAndSet(this, current, next)) {
				onErrorListenersChanged();
				return;
			}
		}
	}

	/**
	 * Removes every error listener.
	 */
	public void removeErrorListeners() {
		if (_listeners != EMPTY_LISTENERS) {
			_listeners = EMPTY_LISTENERS;
			onErrorListenersChanged();
		}
	}

	/**
	 * Returns a snapshot of the registered error listeners.
	 *
	 * @return a new list of the current listeners
	 */
	@NotNull
	@SuppressWarnings("unchecked")
	public List<? extends ANTLRErrorListener<? super Symbol>> getErrorListeners() {
		ANTLRErrorListener<?>[] snapshot = _listeners;
		List<ANTLRErrorListener<? super Symbol>> result = new ArrayList<>(snapshot.length);
		for (int i = 0; i < snapshot.length; i++) {
			result.add((ANTLRErrorListener<? super Symbol>) snapshot[i]);
		}
		return result;
	}

	private static final ANTLRErrorListener<Object> EMPTY_ERROR_LISTENER = new ANTLRErrorListener<Object>() {
		/**
		 * Does nothing. This listener is used when no error listeners are registered.
		 *
		 * @param recognizer recognizer that reported the error
		 * @param offendingSymbol symbol at the error, when one is available
		 * @param line line number reported with the error
		 * @param charPositionInLine character position reported with the error
		 * @param msg error message
		 * @param e exception associated with the error, when one was thrown
		 */
		@Override
		public <T> void syntaxError(Recognizer<T, ?> recognizer, T offendingSymbol, int line, int charPositionInLine, String msg, RecognitionException e) {
		}
	};

	final boolean hasNoErrorListeners() {
		return _listeners.length == 0;
	}

	/**
	 * Returns a listener that forwards to every registered listener.
	 * An empty listener is returned when none are registered.
	 *
	 * @return that dispatch listener
	 */
	@SuppressWarnings("unchecked")
	public ANTLRErrorListener<? super Symbol> getErrorListenerDispatch() {
		if (_listeners.length == 0) {
			return (ANTLRErrorListener<? super Symbol>) EMPTY_ERROR_LISTENER;
		}
		return new ProxyErrorListener<>(getErrorListeners());
	}

	// subclass needs to override these if there are sempreds or actions
	// that the ATN interp needs to execute
	/**
	 * Evaluates the semantic predicate at {@code actionIndex} in rule {@code ruleIndex}.
	 * This implementation accepts the predicate.
	 *
	 * @param _localctx rule context at the predicate
	 * @param ruleIndex index of the rule that contains the predicate
	 * @param actionIndex index of the predicate in that rule
	 * @return {@code true}
	 */
	public boolean sempred(@Nullable RuleContext _localctx, int ruleIndex, int actionIndex) {
		return true;
	}

	/**
	 * Returns the source text of the semantic predicate identified by
	 * {@code (ruleIndex, predIndex)}, or {@code null} when predicate text is
	 * unavailable (such as legacy generated recognizers or manual subclasses)
	 * or when the predicate is excluded from runtime cross-stage deduplication
	 * (for example, generated Java recognizers only emit text for predicates
	 * accepted by the closed deduplication allow-list).
	 *
	 * <p>When {@code null}, cross-stage predicate deduplication stays disabled
	 * for that predicate and it is re-evaluated normally.</p>
	 *
	 * @param ruleIndex index of the rule that contains the predicate
	 * @param predIndex index of the predicate in that rule
	 * @return the predicate source text, or {@code null} when it is unavailable
	 */
	@Nullable
	public String getSempredText(int ruleIndex, int predIndex) {
		return null;
	}

	/**
	 * Evaluates a precedence predicate. This implementation accepts it.
	 *
	 * @param localctx rule context at the predicate
	 * @param precedence precedence to test
	 * @return {@code true}
	 */
	public boolean precpred(@Nullable RuleContext localctx, int precedence) {
		return true;
	}

	/**
	 * Executes the embedded action at {@code actionIndex} in rule {@code ruleIndex}.
	 * This implementation does nothing.
	 *
	 * @param _localctx rule context at the action
	 * @param ruleIndex index of the rule that contains the action
	 * @param actionIndex index of the action in that rule
	 */
	public void action(@Nullable RuleContext _localctx, int ruleIndex, int actionIndex) {
	}

	/**
	 * Returns the ATN state number last recorded by {@link #setState}.
	 *
	 * @return that state number, or {@code -1} before the first update
	 */
	public final int getState() {
		return _stateNumber;
	}

	/** Indicate that the recognizer has changed internal state that is
	 *  consistent with the ATN state passed in.  This way we always know
	 *  where we are in the ATN as the parser goes along. The rule
	 *  context objects form a stack that lets us see the stack of
	 *  invoking rules. Combine this and we have complete ATN
	 *  configuration information.
	 *
	 * @param atnState ATN state the recognizer has entered
	 */
	public final void setState(int atnState) {
//		System.err.println("setState "+atnState);
		_stateNumber = atnState;
//		if ( traceATNStates ) _ctx.trace(atnState);
	}

	/**
	 * Returns the input this recognizer is reading.
	 *
	 * @return that input
	 */
	public abstract IntStream getInputStream();

	/**
	 * Gets the {@link TokenFactory} used by this recognizer.
	 *
	 * @return the active {@link TokenFactory}
	 * @throws UnsupportedOperationException if this recognizer subclass does not support token factories
	 * @since 4.13.2.24
	 */
	public TokenFactory getTokenFactory() {
		throw new UnsupportedOperationException();
	}

	/**
	 * Sets the {@link TokenFactory} used by this recognizer.
	 *
	 * @param factory the {@link TokenFactory} to install
	 * @throws UnsupportedOperationException if this recognizer subclass does not support token factories
	 * @since 4.13.2.24
	 */
	public void setTokenFactory(TokenFactory factory) {
		throw new UnsupportedOperationException();
	}
}
