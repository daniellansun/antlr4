/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenSource;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
import java.util.function.BiPredicate;
import java.util.function.ToIntFunction;

/**
 * Runtime canonical semantic-predicate CSE table and sound {@code _input}-only
 * cross-decision token-index cache for {@link ParserATNSimulator}.
 *
 * <p><strong>Zero-tax &amp; subclass-safety contract:</strong></p>
 * <ul>
 *   <li>A {@link ClassValue} checks once per {@link Recognizer} class whether
 *       {@code getSempredText(int, int)} is overridden on the exact same class
 *       that declares {@code sempred(RuleContext, int, int)} (and not on
 *       {@link ParserInterpreter}). Parsers without allow-listed predicates or
 *       subclasses overriding {@code sempred}/{@code getSempredText} resolve
 *       immediately to {@link PredicateCseTable#DISABLED} with zero allocation
 *       and zero ClassLoader leaks.</li>
 *   <li>{@link CrossDecisionPredCache} engages strictly when the parser ATN has
 *       zero parser {@link ActionTransition}s, {@code parser._parseListeners}
 *       is empty, {@code input} is an exact {@link CommonTokenStream} or
 *       {@link BufferedTokenStream} backed by {@code fastTokens}, the base
 *       simulator is active with {@code !debug && !dfa_debug && !reportAmbiguities},
 *       the predicate is allow-listed {@code _input}-only, and the evaluation
 *       is non-reentrant. Thrown exceptions are never cached.</li>
 * </ul>
 *
 * <p>Package-private: never exposed on any {@code public} or {@code protected}
 * API.</p>
 */
final class PredicateCseSupport {

	private static final int RULE_UNSEEN = -1;
	private static final int RULE_COLLISION = -2;

	private PredicateCseSupport() {
	}

	/**
	 * Per-class eligibility policy cached in a {@link ClassValue} so dynamic
	 * ClassLoaders can unload cleanly without pinning {@link Class} objects.
	 */
	static final class ClassPredPolicy {
		static final ClassPredPolicy DISABLED = new ClassPredPolicy(false, false);

		private static final Object DYNAMIC = new Object();
		private static final AtomicReferenceFieldUpdater<ClassPredPolicy, Object> CACHE_UPDATER =
			AtomicReferenceFieldUpdater.newUpdater(ClassPredPolicy.class, Object.class, "cached");

		final boolean eligible;
		final boolean cacheableByClass;
		volatile Object cached;

		ClassPredPolicy(boolean eligible, boolean cacheableByClass) {
			this.eligible = eligible;
			this.cacheableByClass = cacheableByClass;
		}

		@Nullable
		PredicateCseTable resolveSharedOrNull(@NotNull Recognizer<?, ?> recognizer,
											  @NotNull ATN atn,
											  int structuralEpoch,
											  @Nullable Class<?> lexerClass,
											  @Nullable String[] lexerChannels)
		{
			if (!eligible || !cacheableByClass) {
				return null;
			}
			Object cur = cached;
			if (cur == DYNAMIC) {
				return null;
			}
			if (cur instanceof CachedEntry) {
				CachedEntry entry = (CachedEntry) cur;
				if (entry.matches(atn, structuralEpoch, lexerClass)) {
					return entry.table;
				}
				if (entry.isExpired() || entry.matchesIdentity(atn, lexerClass)) {
					PredicateCseTable refreshed = buildTable(recognizer, atn, lexerClass, lexerChannels);
					CACHE_UPDATER.compareAndSet(this, cur, new CachedEntry(atn, structuralEpoch, lexerClass, refreshed));
					return refreshed;
				}
				CACHE_UPDATER.compareAndSet(this, cur, DYNAMIC);
				return null;
			}
			PredicateCseTable built = buildTable(recognizer, atn, lexerClass, lexerChannels);
			CACHE_UPDATER.compareAndSet(this, null, new CachedEntry(atn, structuralEpoch, lexerClass, built));
			return built;
		}
	}

	private static final class CachedEntry {
		final WeakReference<ATN> atnRef;
		final int structuralEpoch;
		@Nullable final WeakReference<Class<?>> lexerClassRef;
		final boolean hasLexer;
		final PredicateCseTable table;

		CachedEntry(@NotNull ATN atn, int structuralEpoch, @Nullable Class<?> lexerClass, @NotNull PredicateCseTable table) {
			this.atnRef = new WeakReference<ATN>(atn);
			this.structuralEpoch = structuralEpoch;
			this.hasLexer = lexerClass != null;
			this.lexerClassRef = lexerClass != null ? new WeakReference<Class<?>>(lexerClass) : null;
			this.table = table;
		}

		boolean isExpired() {
			return atnRef.get() == null || (hasLexer && lexerClassRef.get() == null);
		}

		boolean matchesIdentity(@NotNull ATN targetAtn, @Nullable Class<?> targetLexer) {
			if (atnRef.get() != targetAtn) {
				return false;
			}
			if (!hasLexer) {
				return targetLexer == null;
			}
			return targetLexer != null && lexerClassRef != null && lexerClassRef.get() == targetLexer;
		}

		boolean matches(@NotNull ATN targetAtn, int targetEpoch, @Nullable Class<?> targetLexer) {
			return structuralEpoch == targetEpoch && matchesIdentity(targetAtn, targetLexer);
		}
	}

	private static final ClassValue<ClassPredPolicy> CLASS_POLICY = new ClassValue<ClassPredPolicy>() {
		@Override
		protected ClassPredPolicy computeValue(Class<?> type) {
			if (!Recognizer.class.isAssignableFrom(type) || ParserInterpreter.class.isAssignableFrom(type)) {
				return ClassPredPolicy.DISABLED;
			}
			Class<?> textDecl = findDeclaringClass(type, "getSempredText", int.class, int.class);
			if (textDecl == null || textDecl == Recognizer.class) {
				return ClassPredPolicy.DISABLED;
			}
			Class<?> sempredDecl = findDeclaringClass(type, "sempred", RuleContext.class, int.class, int.class);
			if (sempredDecl != textDecl) {
				return ClassPredPolicy.DISABLED;
			}
			// Generated ANTLR Java parsers declare getSerializedATN() on the same top-level/static
			// class as sempred() and getSempredText(); hand-written/anonymous test subclasses
			// cache per simulator instance instead so varying instance predTexts never collide.
			Class<?> atnDecl = findDeclaringClass(type, "getSerializedATN");
			boolean generated = atnDecl == textDecl
				&& !type.isAnonymousClass()
				&& !type.isLocalClass()
				&& (type.getEnclosingClass() == null || Modifier.isStatic(type.getModifiers()));
			return new ClassPredPolicy(true, generated);
		}
	};

	@Nullable
	private static Class<?> findDeclaringClass(@NotNull Class<?> type, @NotNull String name, Class<?>... params) {
		try {
			Method m = type.getMethod(name, params);
			return m.getDeclaringClass();
		}
		catch (NoSuchMethodException | SecurityException | LinkageError e) {
			return null;
		}
	}

	@Nullable
	private static Lexer extractLexer(@Nullable Recognizer<?, ?> recognizer, @Nullable TokenStream input) {
		TokenStream stream = input;
		if (stream == null && recognizer instanceof Parser) {
			stream = ((Parser) recognizer).getInputStream();
		}
		if (stream != null) {
			TokenSource ts = stream.getTokenSource();
			if (ts instanceof Lexer) {
				return (Lexer) ts;
			}
		}
		return null;
	}

	/**
	 * Resolves the active {@link PredicateCseTable} for {@code sim} and
	 * {@code input}, returning {@link PredicateCseTable#DISABLED} immediately
	 * with zero allocation when the parser class has no allow-listed
	 * predicates or overrides {@code sempred}/{@code getSempredText}.
	 */
	@NotNull
	static PredicateCseTable resolveForSimulator(@NotNull ParserATNSimulator sim, @Nullable TokenStream input) {
		Parser parser = sim.parser;
		if (parser == null) {
			return PredicateCseTable.DISABLED;
		}
		ClassPredPolicy policy = CLASS_POLICY.get(parser.getClass());
		if (!policy.eligible) {
			return PredicateCseTable.DISABLED;
		}
		Lexer lex = extractLexer(parser, input);
		Class<?> lexerClass = lex != null ? lex.getClass() : null;
		String[] lexerChannels = lex != null ? lex.getChannelNames() : null;
		int epoch = sim.atn.structuralEpoch();
		if (policy.cacheableByClass) {
			PredicateCseTable shared = policy.resolveSharedOrNull(parser, sim.atn, epoch, lexerClass, lexerChannels);
			if (shared != null) {
				return shared;
			}
		}
		ParserATNSimulator.SimulatorScratch sc = sim.scratch;
		if (sc != null && sc.localCseTable != null && sc.localCseEpoch == epoch && sc.localCseLexerClass == lexerClass) {
			return sc.localCseTable;
		}
		PredicateCseTable built = buildTable(parser, sim.atn, lexerClass, lexerChannels);
		if (sc == null) {
			sc = new ParserATNSimulator.SimulatorScratch();
			sim.scratch = sc;
		}
		sc.localCseTable = built;
		sc.localCseEpoch = epoch;
		sc.localCseLexerClass = lexerClass;
		return built;
	}

	/**
	 * Resolves the {@link PredicateCseTable} for a standalone recognizer call
	 * (such as {@link PredicateAllowListMatcher#isAllowListed(Recognizer, SemanticContext.Predicate)}
	 * or a standalone {@link ParserATNSimulator.PurePredicateMemo} unit test).
	 */
	@NotNull
	static PredicateCseTable resolveForRecognizer(@Nullable Recognizer<?, ?> recognizer) {
		if (recognizer == null) {
			return PredicateCseTable.DISABLED;
		}
		ClassPredPolicy policy = CLASS_POLICY.get(recognizer.getClass());
		if (!policy.eligible) {
			return PredicateCseTable.DISABLED;
		}
		ATN atn = recognizer.getATN();
		if (atn == null) {
			return PredicateCseTable.DISABLED;
		}
		Lexer lex = extractLexer(recognizer, null);
		Class<?> lexerClass = lex != null ? lex.getClass() : null;
		String[] lexerChannels = lex != null ? lex.getChannelNames() : null;
		PredicateCseTable shared = policy.resolveSharedOrNull(recognizer, atn, atn.structuralEpoch(), lexerClass, lexerChannels);
		return shared != null ? shared : buildTable(recognizer, atn, lexerClass, lexerChannels);
	}

	@Nullable
	static String canonicalizeForRecognizer(@NotNull Recognizer<?, ?> recognizer,
											@NotNull SemanticContext.Predicate pred)
	{
		if (pred.isCtxDependent) {
			return null;
		}
		ClassPredPolicy policy = CLASS_POLICY.get(recognizer.getClass());
		if (!policy.eligible) {
			return null;
		}
		String text = recognizer.getSempredText(pred.ruleIndex, pred.predIndex);
		if (text == null) {
			return null;
		}
		Lexer lex = extractLexer(recognizer, null);
		RuntimeSymbolResolver resolver = new RuntimeSymbolResolver(recognizer,
			lex != null ? lex.getClass() : null, lex != null ? lex.getChannelNames() : null);
		return PredicateAllowListMatcher.canonicalize(text, resolver);
	}

	/**
	 * Prepares and returns the simulator's {@link CrossDecisionPredCache} when
	 * all CoStar++ soundness invariants hold, or {@code null} otherwise.
	 */
	@Nullable
	static CrossDecisionPredCache prepareCrossCache(@NotNull ParserATNSimulator sim,
													@Nullable TokenStream input,
													@NotNull PredicateCseTable cse)
	{
		if (!cse.hasPurePreds || cse.hasParserActions || cse.hasImpurePreds) {
			return null;
		}
		Parser parser = sim.parser;
		if (parser == null || !sim.isBaseSimulator || ParserATNSimulator.debug
			|| ParserATNSimulator.dfa_debug || sim.reportAmbiguities) {
			return null;
		}
		if (!parser.getParseListeners().isEmpty()) {
			return null;
		}
		if (input == null) {
			return null;
		}
		Class<?> streamClass = input.getClass();
		if (streamClass != CommonTokenStream.class && streamClass != BufferedTokenStream.class) {
			return null;
		}
		BufferedTokenStream bts = (BufferedTokenStream) input;
		if (!bts._isFastBufferedTokens()) {
			return null;
		}
		int tokenIndex = bts.index();
		if (tokenIndex < 0) {
			return null;
		}
		ParserATNSimulator.SimulatorScratch sc = sim.scratch;
		if (sc == null) {
			sc = new ParserATNSimulator.SimulatorScratch();
			sim.scratch = sc;
		}
		CrossDecisionPredCache cache = sc.crossPredCache;
		if (cache == null) {
			cache = new CrossDecisionPredCache();
			sc.crossPredCache = cache;
		}
		if (cache.isEvaluating()) {
			return null;
		}
		TokenSource source = bts.getTokenSource();
		CharStream charStream = source != null ? source.getInputStream() : null;
		cache.prepare(cse, bts, source, charStream, tokenIndex);
		return cache;
	}

	/**
	 * Immutable-snapshot canonical CSE table built in one scan of
	 * {@code atn.states}. Implements {@link ToIntFunction} directly to avoid
	 * {@code invokedynamic} lambda metafactories.
	 */
	static final class PredicateCseTable implements ToIntFunction<SemanticContext.Predicate> {
		static final PredicateCseTable DISABLED = new PredicateCseTable(false, true, true, null, null, null, null, null, 0);

		final boolean hasPurePreds;
		final boolean hasParserActions;
		final boolean hasImpurePreds;
		@Nullable private final int[] canonicalIds;
		@Nullable private final int[] predRuleIndices;
		@Nullable private final long[] overflowKeys;
		@Nullable private final int[] overflowIds;
		@Nullable private final RuntimeSymbolResolver adHocResolver;
		private int nextCanonId;
		@Nullable private Map<String, Integer> adHocCanonToId;
		@Nullable private Map<Long, Integer> adHocKeyToId;

		PredicateCseTable(boolean hasPurePreds,
						  boolean hasParserActions,
						  boolean hasImpurePreds,
						  @Nullable int[] canonicalIds,
						  @Nullable int[] predRuleIndices,
						  @Nullable long[] overflowKeys,
						  @Nullable int[] overflowIds,
						  @Nullable RuntimeSymbolResolver adHocResolver,
						  int nextCanonId)
		{
			this.hasPurePreds = hasPurePreds;
			this.hasParserActions = hasParserActions;
			this.hasImpurePreds = hasImpurePreds;
			this.canonicalIds = canonicalIds;
			this.predRuleIndices = predRuleIndices;
			this.overflowKeys = overflowKeys;
			this.overflowIds = overflowIds;
			this.adHocResolver = adHocResolver;
			this.nextCanonId = nextCanonId;
		}

		@Override
		public int applyAsInt(SemanticContext.Predicate pred) {
			return canonicalIdFast(pred);
		}

		int canonicalIdFast(@NotNull SemanticContext.Predicate pred) {
			if (pred.isCtxDependent) {
				return 0;
			}
			int[] ids = canonicalIds;
			if (ids == null) {
				return 0;
			}
			int idx = pred.predIndex;
			if (idx >= 0 && idx < ids.length) {
				int r = predRuleIndices[idx];
				if (r == pred.ruleIndex) {
					return ids[idx];
				}
				if (r != RULE_COLLISION) {
					return 0;
				}
			}
			int ov = lookupOverflow(pred.ruleIndex, idx);
			return ov > 0 ? ov : 0;
		}

		int canonicalId(@NotNull Recognizer<?, ?> recognizer, @NotNull SemanticContext.Predicate pred) {
			if (pred.isCtxDependent) {
				return 0;
			}
			int[] ids = canonicalIds;
			if (ids != null) {
				int idx = pred.predIndex;
				if (idx >= 0 && idx < ids.length) {
					int r = predRuleIndices[idx];
					if (r == pred.ruleIndex) {
						return ids[idx];
					}
					if (r == RULE_COLLISION) {
						int ov = lookupOverflow(pred.ruleIndex, idx);
						if (ov >= 0) {
							return ov;
						}
					}
					else if (r != RULE_UNSEEN) {
						return resolveAdHoc(recognizer, pred);
					}
				}
			}
			if (adHocResolver == null) {
				return 0;
			}
			return resolveAdHoc(recognizer, pred);
		}

		private int lookupOverflow(int ruleIndex, int predIndex) {
			long[] keys = overflowKeys;
			if (keys == null) {
				return -1;
			}
			long key = packKey(ruleIndex, predIndex);
			for (int i = 0; i < keys.length; i++) {
				if (keys[i] == key) {
					return overflowIds[i];
				}
			}
			return -1;
		}

		private synchronized int resolveAdHoc(@NotNull Recognizer<?, ?> recognizer,
											  @NotNull SemanticContext.Predicate pred)
		{
			Long key = Long.valueOf(packKey(pred.ruleIndex, pred.predIndex));
			if (adHocKeyToId != null) {
				Integer cached = adHocKeyToId.get(key);
				if (cached != null) {
					return cached.intValue();
				}
			}
			String text = recognizer.getSempredText(pred.ruleIndex, pred.predIndex);
			String canon = text != null ? PredicateAllowListMatcher.canonicalize(text, adHocResolver) : null;
			int assigned = 0;
			if (canon != null) {
				if (adHocCanonToId == null) {
					adHocCanonToId = new HashMap<String, Integer>();
				}
				Integer existing = adHocCanonToId.get(canon);
				if (existing != null) {
					assigned = existing.intValue();
				}
				else {
					assigned = ++nextCanonId;
					adHocCanonToId.put(canon, Integer.valueOf(assigned));
				}
			}
			if (adHocKeyToId == null) {
				adHocKeyToId = new HashMap<Long, Integer>();
			}
			adHocKeyToId.put(key, Integer.valueOf(assigned));
			return assigned;
		}
	}

	/**
	 * Direct-mapped 32-slot primitive cache keyed by
	 * {@code (input identity, tokenSource identity, charStream identity, tokenIndex)}
	 * with O(1) epoch invalidation and strict re-entrancy / exception guards.
	 */
	static final class CrossDecisionPredCache implements BiPredicate<Recognizer<?, ?>, SemanticContext.Predicate> {
		private static final int SLOTS = 32;
		private static final int SLOT_MASK = SLOTS - 1;

		private final int[] slotEpoch = new int[SLOTS];
		private final int[] slotKey = new int[SLOTS];
		private final byte[] slotVal = new byte[SLOTS];
		private int epoch = 1;
		@Nullable private TokenStream cachedInput;
		@Nullable private TokenSource cachedSource;
		@Nullable private CharStream cachedCharStream;
		private int cachedTokenIndex = Integer.MIN_VALUE;
		@Nullable private PredicateCseTable cseTable;
		private boolean evaluating;

		void prepare(@NotNull PredicateCseTable cse,
					 @NotNull TokenStream input,
					 @Nullable TokenSource source,
					 @Nullable CharStream charStream,
					 int tokenIndex)
		{
			if (this.cseTable != cse || this.cachedInput != input || this.cachedSource != source
				|| this.cachedCharStream != charStream || this.cachedTokenIndex != tokenIndex) {
				this.cseTable = cse;
				this.cachedInput = input;
				this.cachedSource = source;
				this.cachedCharStream = charStream;
				this.cachedTokenIndex = tokenIndex;
				bumpEpoch();
			}
		}

		void invalidate() {
			bumpEpoch();
		}

		void reset() {
			this.cachedInput = null;
			this.cachedSource = null;
			this.cachedCharStream = null;
			this.cseTable = null;
			this.cachedTokenIndex = Integer.MIN_VALUE;
			this.evaluating = false;
			bumpEpoch();
		}

		private void bumpEpoch() {
			int next = ++epoch;
			if (next == 0) {
				Arrays.fill(slotEpoch, 0);
				epoch = 1;
			}
		}

		boolean isEvaluating() {
			return evaluating;
		}

		boolean evalUnderGuard(@NotNull Recognizer<?, ?> parser, @NotNull SemanticContext.Predicate pred) {
			evaluating = true;
			try {
				return pred.eval(parser, null);
			}
			finally {
				evaluating = false;
			}
		}

		int lookup(int canonicalId) {
			if (evaluating) {
				return -1;
			}
			int slot = canonicalId & SLOT_MASK;
			return (slotEpoch[slot] == epoch && slotKey[slot] == canonicalId) ? slotVal[slot] : -1;
		}

		void store(int canonicalId, boolean value) {
			if (!evaluating) {
				int slot = canonicalId & SLOT_MASK;
				slotEpoch[slot] = epoch;
				slotKey[slot] = canonicalId;
				slotVal[slot] = (byte) (value ? 1 : 0);
			}
		}

		boolean evalUnmemoized(@NotNull Recognizer<?, ?> parser, @NotNull SemanticContext.Predicate pred) {
			if (pred.isCtxDependent) {
				invalidate();
				return pred.eval(parser, null);
			}
			PredicateCseTable cse = this.cseTable;
			int canonicalId = cse != null ? cse.canonicalId(parser, pred) : 0;
			if (canonicalId <= 0) {
				invalidate();
				return pred.eval(parser, null);
			}
			if (evaluating) {
				return pred.eval(parser, null);
			}
			int slot = canonicalId & SLOT_MASK;
			if (slotEpoch[slot] == epoch && slotKey[slot] == canonicalId) {
				return slotVal[slot] != 0;
			}
			int savedEpoch = epoch;
			boolean res = evalUnderGuard(parser, pred);
			if (epoch == savedEpoch) {
				slotEpoch[slot] = savedEpoch;
				slotKey[slot] = canonicalId;
				slotVal[slot] = (byte) (res ? 1 : 0);
			}
			return res;
		}

		@Override
		public boolean test(Recognizer<?, ?> parser, SemanticContext.Predicate pred) {
			return evalUnmemoized(parser, pred);
		}
	}

	@NotNull
	static PredicateCseTable buildTable(@NotNull Recognizer<?, ?> recognizer,
										@NotNull ATN atn,
										@Nullable Class<?> lexerClass,
										@Nullable String[] lexerChannels)
	{
		boolean hasActions = false;
		boolean hasImpurePreds = false;
		int maxPredIndex = -1;
		for (int i = 0, n = atn.states.size(); i < n; i++) {
			ATNState st = atn.states.get(i);
			if (st == null) {
				continue;
			}
			for (int j = 0, nt = st.getNumberOfTransitions(); j < nt; j++) {
				Transition tr = st.transition(j);
				int stype = tr.getSerializationType();
				if (stype == Transition.ACTION) {
					hasActions = true;
				}
				else if (stype == Transition.PREDICATE) {
					PredicateTransition pt = (PredicateTransition) tr;
					if (pt.isCtxDependent) {
						hasImpurePreds = true;
					}
					else if (pt.predIndex > maxPredIndex) {
						maxPredIndex = pt.predIndex;
					}
				}
			}
		}

		RuntimeSymbolResolver resolver = new RuntimeSymbolResolver(recognizer, lexerClass, lexerChannels);
		if (maxPredIndex < 0) {
			// No context-independent ATN PredicateTransitions (still permit ad-hoc synthetic test predicates).
			return new PredicateCseTable(false, hasActions, hasImpurePreds, null, null, null, null, resolver, 0);
		}

		int denseLen = Math.min(maxPredIndex + 1, 4096);
		int[] canonicalIds = new int[denseLen];
		int[] predRuleIndices = new int[denseLen];
		Arrays.fill(predRuleIndices, RULE_UNSEEN);
		Map<String, Integer> canonToId = new HashMap<String, Integer>();
		Map<Long, Integer> overflowMap = null;
		int nextId = 0;

		for (int i = 0, n = atn.states.size(); i < n; i++) {
			ATNState st = atn.states.get(i);
			if (st == null) {
				continue;
			}
			for (int j = 0, nt = st.getNumberOfTransitions(); j < nt; j++) {
				Transition tr = st.transition(j);
				if (tr.getSerializationType() != Transition.PREDICATE) {
					continue;
				}
				PredicateTransition pt = (PredicateTransition) tr;
				if (pt.isCtxDependent) {
					continue;
				}
				int ruleIdx = pt.ruleIndex;
				int predIdx = pt.predIndex;
				long packed = packKey(ruleIdx, predIdx);
				if (predIdx >= 0 && predIdx < denseLen) {
					int prevRule = predRuleIndices[predIdx];
					if (prevRule == ruleIdx) {
						continue;
					}
					if (prevRule == RULE_COLLISION && overflowMap != null && overflowMap.containsKey(Long.valueOf(packed))) {
						continue;
					}
				}
				else if (overflowMap != null && overflowMap.containsKey(Long.valueOf(packed))) {
					continue;
				}

				String text = recognizer.getSempredText(ruleIdx, predIdx);
				String canon = text != null ? PredicateAllowListMatcher.canonicalize(text, resolver) : null;
				int cid = 0;
				if (canon != null) {
					Integer existing = canonToId.get(canon);
					if (existing != null) {
						cid = existing.intValue();
					}
					else {
						cid = ++nextId;
						canonToId.put(canon, Integer.valueOf(cid));
					}
				}
				else {
					hasImpurePreds = true;
				}

				if (predIdx >= 0 && predIdx < denseLen) {
					int prevRule = predRuleIndices[predIdx];
					if (prevRule == RULE_UNSEEN) {
						predRuleIndices[predIdx] = ruleIdx;
						canonicalIds[predIdx] = cid;
					}
					else {
						if (overflowMap == null) {
							overflowMap = new HashMap<Long, Integer>();
						}
						if (prevRule != RULE_COLLISION) {
							overflowMap.put(Long.valueOf(packKey(prevRule, predIdx)), Integer.valueOf(canonicalIds[predIdx]));
							predRuleIndices[predIdx] = RULE_COLLISION;
							canonicalIds[predIdx] = 0;
						}
						overflowMap.put(Long.valueOf(packed), Integer.valueOf(cid));
					}
				}
				else {
					if (overflowMap == null) {
						overflowMap = new HashMap<Long, Integer>();
					}
					overflowMap.put(Long.valueOf(packed), Integer.valueOf(cid));
				}
			}
		}

		long[] ovKeys = null;
		int[] ovIds = null;
		if (overflowMap != null && !overflowMap.isEmpty()) {
			int sz = overflowMap.size();
			ovKeys = new long[sz];
			ovIds = new int[sz];
			int k = 0;
			for (Map.Entry<Long, Integer> e : overflowMap.entrySet()) {
				ovKeys[k] = e.getKey().longValue();
				ovIds[k] = e.getValue().intValue();
				k++;
			}
		}

		PredicateCseTable table = new PredicateCseTable(nextId > 0, hasActions, hasImpurePreds, canonicalIds, predRuleIndices,
			ovKeys, ovIds, resolver, nextId);
		if (!canonToId.isEmpty()) {
			table.adHocCanonToId = canonToId;
		}
		return table;
	}

	private static long packKey(int ruleIndex, int predIndex) {
		return (((long) ruleIndex) << 32) | (predIndex & 0xFFFFFFFFL);
	}

	/**
	 * Reflection-verified runtime symbol resolver for token and channel
	 * constants. Rejects mutable or non-static fields (including user
	 * {@code @members} fields shadowing {@code EOF} or channel names) and only
	 * accepts qualified constants from {@code parserClass} or a verified
	 * {@link Lexer} subclass.
	 */
	private static final class RuntimeSymbolResolver implements PredicateAllowListMatcher.SymbolResolver {
		private final WeakReference<Class<?>> parserClassRef;
		private final Map<String, Integer> vocabTokens;
		@Nullable private final WeakReference<Class<?>> attachedLexerRef;
		@Nullable private final String attachedLexerSimpleName;
		@Nullable private final String[] attachedChannelNames;

		RuntimeSymbolResolver(@NotNull Recognizer<?, ?> recognizer,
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
			int maxType = atn != null ? atn.maxTokenType : 0;
			for (int i = 1; i <= maxType; i++) {
				String sym = vocab.getSymbolicName(i);
				if (sym != null && !sym.isEmpty()) {
					map.put(sym, Integer.valueOf(i));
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
			if (attachedChannelNames != null && attachedLexerRef != null && attachedLexerRef.get() == lexClass) {
				if (value >= 0 && value < attachedChannelNames.length && name.equals(attachedChannelNames[value])) {
					return true;
				}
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
}
