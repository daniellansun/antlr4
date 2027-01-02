/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNDeserializationOptions;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNStaticSummary;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.ParseInfo;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.PredictionContextCache;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.ProfilingATNSimulator;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.pattern.ParseTreePattern;
import org.antlr.v4.runtime.tree.pattern.ParseTreePatternMatcher;

import java.io.PrintStream;
import java.lang.ref.SoftReference;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.function.Supplier;

/**
 * Package-private cold diagnostics, pattern compilation, expected-token query,
 * and slow-path helpers extracted from {@link Parser} so {@link Parser} stays
 * focused on hot parsing state and rule/match execution.
 */
final class ParserDiagnostics {

	/**
	 * Maps a serialized ATN string to a softly referenced {@link ATN} with
	 * rule-bypass transitions enabled, allowing GC reclamation under memory
	 * pressure without pinning bypass ATNs on {@link ClassValue}.
	 */
	private static final Map<String, SoftReference<ATN>> bypassAltsAtnCache =
		new WeakHashMap<String, SoftReference<ATN>>();

	private static final ClassValue<Recognizer.IdentityCacheSlot> bypassAltsClassCache =
		Recognizer.IdentityCacheSlot.newClassCache();

	private ParserDiagnostics() {
	}

	@NotNull
	static ATN getATNWithBypassAlts(@NotNull Parser parser) {
		String serializedAtn = parser.getSerializedATN();
		if (serializedAtn == null) {
			throw new UnsupportedOperationException("The current parser does not support an ATN with bypass alternatives.");
		}

		Recognizer.IdentityCacheSlot slot = bypassAltsClassCache.get(parser.getClass());
		Object state = slot.state;
		if (state instanceof Recognizer.IdentityCacheSlot.Entry) {
			Recognizer.IdentityCacheSlot.Entry entry = (Recognizer.IdentityCacheSlot.Entry) state;
			if (entry.keyRef.get() == serializedAtn) {
				Object cached = entry.valueRef.get();
				if (cached != null) {
					return (ATN) cached;
				}
			}
		}
		return getATNWithBypassAltsSlow(serializedAtn, slot, state);
	}

	@NotNull
	private static ATN getATNWithBypassAltsSlow(String serializedAtn, Recognizer.IdentityCacheSlot slot, Object state) {
		slot.markDynamicIfDistinctKey(state, serializedAtn);

		ATN result;
		synchronized (bypassAltsAtnCache) {
			SoftReference<ATN> ref = bypassAltsAtnCache.get(serializedAtn);
			result = ref != null ? ref.get() : null;
			if (result == null) {
				ATNDeserializationOptions deserializationOptions = new ATNDeserializationOptions();
				deserializationOptions.setGenerateRuleBypassTransitions(true);
				result = new ATNDeserializer(deserializationOptions).deserialize(serializedAtn);
				bypassAltsAtnCache.put(serializedAtn, new SoftReference<ATN>(result));
			}
		}
		slot.publishOrRefresh(state, serializedAtn, result, true);
		return result;
	}

	static ParseTreePattern compileParseTreePattern(@NotNull Parser parser, String pattern, int patternRuleIndex) {
		if (parser.getInputStream() != null) {
			TokenSource tokenSource = parser.getInputStream().getTokenSource();
			if (tokenSource instanceof Lexer) {
				Lexer lexer = (Lexer) tokenSource;
				// Preserve virtual dispatch for subclasses overriding the 3-arg overload.
				return parser.compileParseTreePattern(pattern, patternRuleIndex, lexer);
			}
		}
		throw new UnsupportedOperationException("Parser can't discover a lexer to use");
	}

	static ParseTreePattern compileParseTreePattern(@NotNull Parser parser, String pattern, int patternRuleIndex, Lexer lexer) {
		ParseTreePatternMatcher m = new ParseTreePatternMatcher(lexer, parser);
		return m.compile(pattern, patternRuleIndex);
	}

	static void notifyErrorListeners(@NotNull Parser parser,
									 @NotNull Token offendingToken,
									 @NotNull String msg,
									 @Nullable RecognitionException e)
	{
		parser._syntaxErrors++;
		int line = -1;
		int charPositionInLine = -1;
		if (offendingToken != null) {
			line = offendingToken.getLine();
			charPositionInLine = offendingToken.getCharPositionInLine();
		}

		ANTLRErrorListener<? super Token> listener = parser.getErrorListenerDispatch();
		listener.syntaxError(parser, offendingToken, line, charPositionInLine, msg, e);
	}

	static void consumeBuildTreeSlow(@NotNull Parser parser,
									 @NotNull Token o,
									 @Nullable List<ParseTreeListener> listeners)
	{
		parser.ensureErrorHandlerSynced();
		boolean recovering = parser.reportMatchRequired
			? parser._errHandler.inErrorRecoveryMode(parser)
			: parser.errorRecoveryMode;
		if (recovering) {
			ErrorNode node = parser._ctx.addErrorNode(parser.createErrorNode(parser._ctx, o));
			if (listeners != null) {
				for (int i = 0, n = listeners.size(); i < n; i++) {
					listeners.get(i).visitErrorNode(node);
				}
			}
		}
		else {
			TerminalNode node = parser.createTerminalNode(parser._ctx, o);
			parser._ctx.addChild(node);
			if (listeners != null) {
				for (int i = 0, n = listeners.size(); i < n; i++) {
					listeners.get(i).visitTerminal(node);
				}
			}
		}
	}

	static void enterLeftFactoredRule(@NotNull Parser parser, ParserRuleContext localctx, int state, int ruleIndex) {
		parser.setState(state);
		if (parser._buildParseTrees) {
			ParserRuleContext factoredContext = (ParserRuleContext) parser._ctx.getChild(parser._ctx.getChildCount() - 1);
			parser._ctx.removeLastChild();
			factoredContext.parent = localctx;
			localctx.addChild(factoredContext);
		}

		parser._ctx = localctx;
		parser._ctx.start = parser._input.LT(1);
		if (parser._buildParseTrees) {
			parser.addContextToParseTree();
		}
		else {
			parser.clearRootLastConsumed();
		}

		if (parser._parseListeners != null) {
			parser.triggerEnterRuleEvent();
		}
	}

	static void exitRuleSlow(@NotNull Parser parser) {
		if (parser.matchedEOF) {
			// if we have matched EOF, it cannot consume past EOF so we use LT(1) here
			parser._ctx.stop = parser._input.LT(1);
		}
		else if (parser.lastConsumed != null && parser.lastConsumed.getType() != Token.EOF) {
			parser._ctx.stop = parser.lastConsumed;
		}
		else {
			parser._ctx.stop = parser._input.LT(-1);
		}
		// trigger event on _ctx, before it reverts to parent
		if (parser._parseListeners != null) {
			parser.triggerExitRuleEvent();
		}
		parser.setState(parser._ctx.invokingState);
		parser._restoreContext((ParserRuleContext) parser._ctx.parent);
	}

	static void rollbackDeferredEnter(@NotNull Parser parser, @NotNull ParserRuleContext entered, boolean restoreState) {
		if (parser._parseListeners != null && parser._ctx == entered) {
			parser.triggerExitRuleEvent();
		}
		ParserRuleContext parent = (ParserRuleContext) entered.parent;
		if (parser._buildParseTrees && parent != null && parent.children != null
				&& !parent.children.isEmpty()
				&& parent.children.get(parent.children.size() - 1) == entered) {
			parent.removeLastChild();
		}
		if (restoreState) {
			parser.setState(entered.invokingState);
		}
		parser._restoreContext(parent);
	}

	static void setTrimParseTree(@NotNull Parser parser, boolean trimParseTrees) {
		if (trimParseTrees) {
			if (!parser.getTrimParseTree()) {
				parser.addParseListener(Parser.TrimToSizeListener.INSTANCE);
			}
		}
		else {
			parser.removeParseListener(Parser.TrimToSizeListener.INSTANCE);
		}
	}

	static void addParseListener(@NotNull Parser parser, @NotNull ParseTreeListener listener) {
		Objects.requireNonNull(listener, "listener");
		if (parser._parseListeners == null) {
			parser._parseListeners = new ArrayList<>();
		}
		parser._parseListeners.add(listener);
	}

	static void removeParseListener(@NotNull Parser parser, @Nullable ParseTreeListener listener) {
		if (parser._parseListeners != null
				&& parser._parseListeners.remove(listener)
				&& parser._parseListeners.isEmpty()) {
			parser._parseListeners = null;
		}
	}

	static ParserRuleContext getInvokingContext(@NotNull Parser parser, int ruleIndex) {
		ParserRuleContext p = parser._ctx;
		while (p != null) {
			if (p.getRuleIndex() == ruleIndex) {
				return p;
			}
			p = (ParserRuleContext) p.parent;
		}
		return null;
	}

	static boolean isExpectedToken(@NotNull Parser parser, int symbol) {
		return isExpectedToken(parser.getInterpreter().atn, parser.getState(), parser._ctx, symbol);
	}

	/**
	 * Zero-allocation membership test equivalent to
	 * {@code atn.getExpectedTokens(stateNumber, ctx).contains(symbol)} (and
	 * {@code atn.nextTokens(state, PredictionContext.fromRuleContext(atn, ctx)).contains(symbol)}),
	 * walking cached per-state {@link ATN#nextTokens(ATNState)} sets up {@code ctx}.
	 */
	static boolean isExpectedToken(@NotNull ATN atn, int stateNumber, @Nullable RuleContext ctx, int symbol) {
		if (symbol == Token.EPSILON || stateNumber < 0 || stateNumber >= atn.states.size()) {
			return false;
		}
		ATNState s = atn.states.get(stateNumber);
		return s != null && isExpectedToken(atn, s, ctx, symbol);
	}

	/**
	 * Zero-allocation membership test starting directly at {@code s}, avoiding
	 * redundant {@link ATN#states} indexing when the caller already holds the state.
	 */
	static boolean isExpectedToken(@NotNull ATN atn, @NotNull ATNState s, @Nullable RuleContext ctx, int symbol) {
		if (symbol == Token.EPSILON) {
			return false;
		}
		ATNStaticSummary summary = atn.getStaticSummary();
		if (summary != null && s.stateNumber >= 0 && s.stateNumber < summary.getStateCount()) {
			int curState = s.stateNumber;
			if (summary.stateAcceptsToken(curState, symbol)) {
				return true;
			}
			boolean reachesEps = summary.stateReachesEpsilon(curState);
			if (!reachesEps) {
				return false;
			}
			int numStates = atn.states.size();
			while (ctx != null && ctx.invokingState >= 0 && reachesEps) {
				if (ctx.invokingState >= numStates) {
					break;
				}
				ATNState invokingState = atn.states.get(ctx.invokingState);
				if (invokingState == null || invokingState.getNumberOfTransitions() == 0) {
					break;
				}
				RuleTransition rt = (RuleTransition) invokingState.transition(0);
				if (rt.followState == null) {
					break;
				}
				int followNum = rt.followState.stateNumber;
				if (summary.stateAcceptsToken(followNum, symbol)) {
					return true;
				}
				reachesEps = summary.stateReachesEpsilon(followNum);
				ctx = ctx.parent;
			}
			return reachesEps && symbol == Token.EOF;
		}

		IntervalSet following = atn.nextTokens(s);
		if (following.contains(symbol)) {
			return true;
		}
		if (!following.contains(Token.EPSILON)) {
			return false;
		}

		while (ctx != null && ctx.invokingState >= 0 && following.contains(Token.EPSILON)) {
			if (ctx.invokingState >= atn.states.size()) {
				break;
			}
			ATNState invokingState = atn.states.get(ctx.invokingState);
			if (invokingState == null || invokingState.getNumberOfTransitions() == 0) {
				break;
			}
			RuleTransition rt = (RuleTransition) invokingState.transition(0);
			if (rt.followState == null) {
				break;
			}
			following = atn.nextTokens(rt.followState);
			if (following.contains(symbol)) {
				return true;
			}

			ctx = ctx.parent;
		}

		return following.contains(Token.EPSILON) && symbol == Token.EOF;
	}

	/**
	 * Formats an expected token set by greedily condensing rule {@code FIRST}
	 * subsets (of at least 4 tokens) into rule names when an
	 * {@link ATNStaticSummary} is available, falling back to standard
	 * {@link IntervalSet#toString(Vocabulary)} formatting otherwise.
	 */
	@NotNull
	static String formatExpectedSummary(@NotNull Parser parser, @NotNull IntervalSet expecting) {
		Vocabulary vocab = parser.getVocabulary();
		ATN atn = parser.getATN();
		ATNStaticSummary summary = atn != null ? atn.getStaticSummary() : null;
		String[] ruleNames = parser.getRuleNames();
		if (summary == null || ruleNames == null || expecting.isNil() || expecting.size() < 4) {
			return expecting.toString(vocab);
		}
		long[] remaining = new long[summary.getWordStride()];
		List<Interval> ivs = expecting.getIntervals();
		for (int i = 0, n = ivs.size(); i < n; i++) {
			Interval iv = ivs.get(i);
			for (int t = iv.a; t <= iv.b; t++) {
				summary.setBit(remaining, t);
			}
		}
		int ruleCount = Math.min(summary.getRuleCount(), ruleNames.length);
		List<String> condensed = new ArrayList<String>();
		while (true) {
			int bestRule = -1;
			int bestSize = 3;
			for (int r = 0; r < ruleCount; r++) {
				int sz = summary.ruleFirstSize(r);
				if (sz > bestSize && summary.isRuleFirstSubsetOf(r, remaining)) {
					bestSize = sz;
					bestRule = r;
				}
			}
			if (bestRule < 0) {
				break;
			}
			condensed.add(ruleNames[bestRule]);
			summary.clearRuleFirstFrom(bestRule, remaining);
		}
		if (condensed.isEmpty()) {
			return expecting.toString(vocab);
		}
		for (int i = 0, n = ivs.size(); i < n; i++) {
			Interval iv = ivs.get(i);
			for (int t = iv.a; t <= iv.b; t++) {
				if (summary.testBit(remaining, t)) {
					condensed.add(t == Token.EOF ? "<EOF>" : vocab.getDisplayName(t));
				}
			}
		}
		if (condensed.size() == 1) {
			return condensed.get(0);
		}
		StringBuilder sb = new StringBuilder();
		sb.append('{');
		for (int i = 0, n = condensed.size(); i < n; i++) {
			if (i > 0) {
				sb.append(", ");
			}
			sb.append(condensed.get(i));
		}
		sb.append('}');
		return sb.toString();
	}

	@NotNull
	static IntervalSet getExpectedTokens(@NotNull Parser parser) {
		return parser.getATN().getExpectedTokens(parser.getState(), parser.getContext());
	}

	@NotNull
	static IntervalSet getExpectedTokensWithinCurrentRule(@NotNull Parser parser) {
		ATN atn = parser.getInterpreter().atn;
		ATNState s = atn.states.get(parser.getState());
		return atn.nextTokens(s);
	}

	static int getRuleIndex(@NotNull Parser parser, String ruleName) {
		Integer ruleIndex = parser.getRuleIndexMap().get(ruleName);
		return ruleIndex != null ? ruleIndex : -1;
	}

	static List<String> getRuleInvocationStack(@NotNull Parser parser) {
		// Preserve virtual dispatch for subclasses overriding getRuleInvocationStack(RuleContext).
		return parser.getRuleInvocationStack(parser._ctx);
	}

	static List<String> getRuleInvocationStack(@NotNull Parser parser, RuleContext p) {
		String[] ruleNames = parser.getRuleNames();
		List<String> stack = new ArrayList<String>();
		while (p != null) {
			int ruleIndex = p.getRuleIndex();
			if (ruleIndex < 0) {
				stack.add("n/a");
			}
			else {
				stack.add(ruleNames[ruleIndex]);
			}
			p = p.parent;
		}
		return stack;
	}

	static List<String> getDFAStrings(@NotNull Parser parser) {
		List<String> s = new ArrayList<String>();
		for (int d = 0; d < parser._interp.atn.decisionToDFA.length; d++) {
			DFA dfa = parser._interp.atn.decisionToDFA[d];
			s.add(dfa.toString(parser.getVocabulary(), parser.getRuleNames()));
		}
		return s;
	}

	static void dumpDFA(@NotNull Parser parser) {
		dumpDFA(parser, System.out);
	}

	static void dumpDFA(@NotNull Parser parser, @NotNull PrintStream out) {
		boolean seenOne = false;
		for (int d = 0; d < parser._interp.atn.decisionToDFA.length; d++) {
			DFA dfa = parser._interp.atn.decisionToDFA[d];
			if (!dfa.isEmpty()) {
				if (seenOne) {
					out.println();
				}
				out.println("Decision " + dfa.decision + ":");
				out.print(dfa.toString(parser.getVocabulary(), parser.getRuleNames()));
				seenOne = true;
			}
		}
	}

	@Nullable
	static ParseInfo getParseInfo(@NotNull Parser parser) {
		ParserATNSimulator interp = parser.getInterpreter();
		if (interp instanceof ProfilingATNSimulator) {
			return new ParseInfo((ProfilingATNSimulator) interp);
		}
		return null;
	}

	static void setProfile(@NotNull Parser parser, boolean profile) {
		ParserATNSimulator interp = parser.getInterpreter();
		if (profile) {
			if (!(interp instanceof ProfilingATNSimulator)) {
				parser.setInterpreter(new ProfilingATNSimulator(parser));
			}
		}
		else if (interp instanceof ProfilingATNSimulator) {
			parser.setInterpreter(new ParserATNSimulator(parser, parser.getATN()));
		}
		parser.getInterpreter().setPredictionMode(interp.getPredictionMode());
	}

	static void setTrace(@NotNull Parser parser, boolean trace) {
		if (!trace) {
			parser.removeParseListener(parser._tracer);
			parser._tracer = null;
		}
		else {
			if (parser._tracer != null) {
				parser.removeParseListener(parser._tracer);
			}
			else {
				parser._tracer = parser.new TraceListener();
			}
			parser.addParseListener(parser._tracer);
		}
	}

	static boolean isTrace(@NotNull Parser parser) {
		return parser._tracer != null;
	}

	/**
	 * Computes expected continuation token types for a {@link NoViableAltException}
	 * without adding any happy-path cost: uses static {@code 0xFF} certificates
	 * directly when present, else collects predicate-filtered continuations from
	 * {@code deadEndConfigs} (with caller-context {@link LL1Analyzer#LOOK} on
	 * epsilon-reaching or {@link RuleStopState} configs), falling back to
	 * {@link RecognitionException#getExpectedTokens()}.
	 */
	@Nullable
	static IntervalSet getExpectedContinuationTokens(@NotNull NoViableAltException e) {
		IntervalSet staticExpected = e.getStaticExpectedTokens();
		if (staticExpected != null && !staticExpected.isNil()) {
			return staticExpected;
		}
		ATNConfigSet deadEnds = e.getDeadEndConfigs();
		Recognizer<?, ?> recognizer = e.getRecognizer();
		ATN atn = recognizer != null ? recognizer.getATN() : null;
		if (deadEnds == null || deadEnds.isEmpty() || atn == null) {
			return e.getExpectedTokens();
		}
		IntervalSet expected = collectDeadEndContinuations(e, deadEnds, recognizer, atn);
		return expected.isNil() ? e.getExpectedTokens() : expected;
	}

	@NotNull
	private static IntervalSet collectDeadEndContinuations(@NotNull NoViableAltException e,
														   @NotNull ATNConfigSet deadEnds,
														   @NotNull Recognizer<?, ?> recognizer,
														   @NotNull ATN atn) {
		IntervalSet expected = new IntervalSet();
		ATNStaticSummary summary = atn.getStaticSummary();
		RuleContext ruleCtx = e.getContext();
		boolean appendOuter = !deadEnds.isOutermostConfigSet() && ruleCtx != null;
		PredictionContext outerPredCtx = appendOuter ? PredictionContext.fromRuleContext(atn, ruleCtx) : null;
		PredictionContextCache cache = appendOuter ? new PredictionContextCache() : null;
		LL1Analyzer ll1 = null;
		for (ATNConfig cfg : deadEnds) {
			SemanticContext sem = cfg.getSemanticContext();
			if (sem != SemanticContext.NONE && !sem.eval(recognizer, ruleCtx)) {
				continue;
			}
			ATNState s = cfg.getState();
			if (canUseSummaryNextTokens(summary, s)) {
				expected.addAll(summary.getStateNextTokens(s.stateNumber));
				continue;
			}
			if (ll1 == null) {
				ll1 = new LL1Analyzer(atn);
			}
			PredictionContext effectiveCtx = resolveContinuationContext(cfg.getContext(), outerPredCtx, cache);
			IntervalSet look = ll1.LOOK(s, null, effectiveCtx);
			look.remove(Token.EPSILON);
			expected.addAll(look);
		}
		return expected;
	}

	@NotNull
	private static PredictionContext resolveContinuationContext(@NotNull PredictionContext cfgCtx,
																@Nullable PredictionContext outerPredCtx,
																@Nullable PredictionContextCache cache) {
		if (outerPredCtx != null && cache != null && reachesEmptyLocal(cfgCtx)) {
			return cfgCtx.appendContext(outerPredCtx, cache);
		}
		return cfgCtx;
	}

	/**
	 * Iterative DAG-safe check returning {@code true} iff {@code root} is
	 * {@link PredictionContext#EMPTY_LOCAL} or has an ancestor path ending in
	 * {@link PredictionContext#EMPTY_LOCAL} (strictly excluding {@code EMPTY_FULL}).
	 */
	private static boolean reachesEmptyLocal(@NotNull PredictionContext root) {
		if (root.isEmpty()) {
			return PredictionContext.isEmptyLocal(root);
		}
		ArrayList<PredictionContext> stack = new ArrayList<>(8);
		IdentityHashMap<PredictionContext, Boolean> seen = new IdentityHashMap<>();
		stack.add(root);
		seen.put(root, Boolean.TRUE);
		while (!stack.isEmpty()) {
			PredictionContext cur = stack.remove(stack.size() - 1);
			if (PredictionContext.isEmptyLocal(cur)) {
				return true;
			}
			for (int i = 0, n = cur.size(); i < n; i++) {
				if (cur.getReturnState(i) == PredictionContext.EMPTY_LOCAL_STATE_KEY) {
					return true;
				}
				PredictionContext parent = cur.getParent(i);
				if (parent != null && seen.put(parent, Boolean.TRUE) == null) {
					stack.add(parent);
				}
			}
		}
		return false;
	}

	private static boolean canUseSummaryNextTokens(@Nullable ATNStaticSummary summary, @NotNull ATNState s) {
		return summary != null
			&& !(s instanceof RuleStopState)
			&& s.stateNumber >= 0
			&& s.stateNumber < summary.getStateCount()
			&& !summary.stateReachesEpsilon(s.stateNumber);
	}

	/**
	 * Extracts the source line containing {@code charIndex} without any
	 * precomputed line table. Supports {@link CodePointCharStream} and
	 * {@link ANTLRInputStream}; returns {@code null} on unsupported streams
	 * (such as {@link UnbufferedCharStream}) or negative {@code charIndex}.
	 */
	@Nullable
	static String getSourceLine(@Nullable CharStream input, int charIndex) {
		if (input == null || charIndex < 0) {
			return null;
		}
		int size = bufferedStreamSize(input);
		if (size < 0) {
			return null;
		}
		int lineStart = findLineStart(input, size, charIndex);
		int lineEnd = findLineEnd(input, size, lineStart);
		return extractLineText(input, lineStart, lineEnd);
	}

	/**
	 * Formats the source line containing {@code charIndex} followed by a
	 * {@code tabSize}-aware caret line pointing at {@code charIndex}.
	 */
	@Nullable
	static String formatSourceCaret(@Nullable CharStream input, int charIndex, int tabSize) {
		if (input == null || charIndex < 0) {
			return null;
		}
		int size = bufferedStreamSize(input);
		if (size < 0) {
			return null;
		}
		int effectiveTab = tabSize > 0 ? tabSize : 4;
		int lineStart = findLineStart(input, size, charIndex);
		int lineEnd = findLineEnd(input, size, lineStart);
		String line = extractLineText(input, lineStart, lineEnd);
		int caretLimit = Math.min(charIndex, lineEnd);
		int visualCol = 0;
		for (int i = lineStart; i < caretLimit; i++) {
			int cp = bufferedCodePointAt(input, i);
			visualCol = cp == '\t' ? visualCol + (effectiveTab - (visualCol % effectiveTab)) : visualCol + 1;
		}
		StringBuilder sb = new StringBuilder(line.length() + visualCol + 2);
		sb.append(line).append('\n');
		for (int i = 0; i < visualCol; i++) {
			sb.append(' ');
		}
		sb.append('^');
		return sb.toString();
	}

	@SuppressWarnings("deprecation")
	private static int bufferedStreamSize(@NotNull CharStream input) {
		if (input instanceof CodePointCharStream) {
			return input.size();
		}
		if (input instanceof ANTLRInputStream) {
			return ((ANTLRInputStream) input).n;
		}
		return -1;
	}

	@SuppressWarnings("deprecation")
	private static int bufferedCodePointAt(@NotNull CharStream input, int index) {
		if (input instanceof CodePointCharStream) {
			return ((CodePointCharStream) input).codePointAt(index);
		}
		return ((ANTLRInputStream) input).data[index];
	}

	private static int findLineStart(@NotNull CharStream input, int size, int charIndex) {
		int startScan = Math.min(charIndex, size) - 1;
		// When charIndex lands on '\n' of a '\r\n' pair, keep it on the preceding line.
		if (charIndex < size && bufferedCodePointAt(input, charIndex) == '\n'
			&& startScan >= 0 && bufferedCodePointAt(input, startScan) == '\r') {
			startScan--;
		}
		int i = startScan;
		while (i >= 0) {
			int cp = bufferedCodePointAt(input, i);
			if (cp == '\n' || cp == '\r') {
				break;
			}
			i--;
		}
		return i + 1;
	}

	private static int findLineEnd(@NotNull CharStream input, int size, int lineStart) {
		int j = lineStart;
		while (j < size) {
			int cp = bufferedCodePointAt(input, j);
			if (cp == '\n' || cp == '\r') {
				break;
			}
			j++;
		}
		return j;
	}

	@NotNull
	private static String extractLineText(@NotNull CharStream input, int lineStart, int lineEnd) {
		StringBuilder sb = new StringBuilder(lineEnd - lineStart);
		for (int i = lineStart; i < lineEnd; i++) {
			sb.appendCodePoint(bufferedCodePointAt(input, i));
		}
		return sb.toString();
	}

	/**
	 * Cold ATN-inferred missing-separator detection for greedy, non-precedence
	 * {@code (SEP elem)*} loops: inspects {@code state} (a
	 * {@link StarLoopbackState} or {@link StarLoopEntryState}) to check if the
	 * loop body starts with a deterministic {@link AtomTransition} separator
	 * followed by a loop-body {@code FIRST} set containing {@code LA(1)}.
	 *
	 * @return the missing separator token type, or {@link Token#INVALID_TYPE}
	 */
	static int detectMissingSeparator(@NotNull Parser recognizer, @Nullable ATNState state) {
		ATN atn = recognizer.getATN();
		StarLoopEntryState entry = resolveGreedyLoopEntry(state);
		if (atn == null || entry == null || entry.getNumberOfTransitions() == 0) {
			return Token.INVALID_TYPE;
		}
		ATNState loopBody = entry.transition(0).target;
		if (!(loopBody instanceof BlockStartState)) {
			return Token.INVALID_TYPE;
		}
		BlockStartState blkStart = (BlockStartState) loopBody;
		BlockEndState blkEnd = blkStart.endState;
		if (blkEnd == null || blkStart.getNumberOfTransitions() != 1) {
			return Token.INVALID_TYPE;
		}
		AtomTransition sep = findLeadingAtomSeparator(blkStart, blkEnd);
		if (sep == null || sep.label == Token.EOF || sep.target == null) {
			return Token.INVALID_TYPE;
		}
		TokenStream input = recognizer.getInputStream();
		int la1 = input != null ? input.LA(1) : Token.EOF;
		if (la1 == Token.EOF || la1 == sep.label) {
			return Token.INVALID_TYPE;
		}
		IntervalSet bodyFirst = new LL1Analyzer(atn).LOOK(sep.target, blkEnd, PredictionContext.EMPTY_LOCAL);
		bodyFirst.remove(Token.EPSILON);
		return bodyFirst.contains(la1) ? sep.label : Token.INVALID_TYPE;
	}

	@Nullable
	private static StarLoopEntryState resolveGreedyLoopEntry(@Nullable ATNState state) {
		StarLoopEntryState entry = null;
		if (state instanceof StarLoopbackState && state.getNumberOfTransitions() > 0) {
			ATNState target = state.transition(0).target;
			if (target instanceof StarLoopEntryState) {
				entry = (StarLoopEntryState) target;
			}
		}
		else if (state instanceof StarLoopEntryState) {
			entry = (StarLoopEntryState) state;
		}
		return (entry != null && !entry.nonGreedy && !entry.precedenceRuleDecision) ? entry : null;
	}

	@Nullable
	private static AtomTransition findLeadingAtomSeparator(@NotNull ATNState start, @NotNull ATNState blkEnd) {
		BitSet visited = new BitSet();
		ATNState cur = start;
		while (cur != null && cur != blkEnd && cur.stateNumber >= 0 && cur.getNumberOfTransitions() == 1) {
			if (visited.get(cur.stateNumber)) {
				return null;
			}
			visited.set(cur.stateNumber);
			Transition t = cur.transition(0);
			if (t instanceof AtomTransition) {
				return (AtomTransition) t;
			}
			// Advance strictly across pure EpsilonTransition; never cross RuleTransition, predicates, or actions.
			if (t.getClass() != EpsilonTransition.class) {
				return null;
			}
			cur = t.target;
		}
		return null;
	}

	static boolean consumeUntilRecoveryBits(@NotNull Parser recognizer,
											@NotNull TokenStream input,
											@NotNull ATN atn,
											@Nullable RuleContext ctx,
											int extraStateNum,
											@NotNull DefaultErrorStrategy strategy)
	{
		int la = input.LA(1);
		if (la == Token.EOF) {
			return true;
		}
		ATNStaticSummary summary = atn.getStaticSummary();
		if (summary == null) {
			return false;
		}
		if (extraStateNum >= 0 && summary.stateAcceptsToken(extraStateNum, la)) {
			return true;
		}
		int numWords = summary.getWordStride();
		long[] bits = strategy.obtainRecoveryBits(numWords);
		if (extraStateNum >= 0 && !summary.orStateNextInto(extraStateNum, bits)) {
			return false;
		}
		int numStates = atn.states.size();
		RuleContext cur = ctx;
		while (cur != null && cur.invokingState >= 0) {
			if (cur.invokingState >= numStates) {
				break;
			}
			ATNState invokingState = atn.states.get(cur.invokingState);
			if (invokingState == null || invokingState.getNumberOfTransitions() == 0) {
				break;
			}
			RuleTransition rt = (RuleTransition) invokingState.transition(0);
			if (rt.followState != null && !summary.orStateNextInto(rt.followState.stateNumber, bits)) {
				return false;
			}
			cur = cur.parent;
		}
		int ttype = la;
		while (ttype != Token.EOF && !summary.testBit(bits, ttype)) {
			recognizer.consume();
			ttype = input.LA(1);
		}
		return true;
	}

	static void replaceOuterAltContext(@NotNull Parser parser, @NotNull ParserRuleContext localctx) {
		if (parser._buildParseTrees) {
			ParserRuleContext parent = (ParserRuleContext) parser._ctx.parent;
			if (parent != null) {
				parent.replaceLastChild(localctx);
			}
		}
		parser._ctx = localctx;
	}

	static void unrollRecursionContextsSlow(@NotNull Parser parser,
											@Nullable ParserRuleContext parentctx,
											@NotNull ParserRuleContext retctx)
	{
		if (parser._parseListeners != null) {
			while (parser._ctx != parentctx) {
				parser.triggerExitRuleEvent();
				parser._ctx = (ParserRuleContext) parser._ctx.parent;
			}
		}
		retctx.parent = parentctx;
		if (parser._buildParseTrees && parentctx != null) {
			parser._ctx = parentctx;
			parentctx.addChild(retctx);
		}
		else {
			parser._restoreContext(parentctx);
		}
	}

	static <T> T parseTwoStage(@NotNull Parser parser, @NotNull Supplier<T> entryRule) {
		Objects.requireNonNull(entryRule, "entryRule");
		ParserATNSimulator interp = parser._interp;
		if (parser._ctx != null
			|| parser._input == null
			|| (parser._parseListeners != null && !parser._parseListeners.isEmpty())
			|| interp == null
			|| interp.getClass() != ParserATNSimulator.class
			|| interp.getPredictionMode() != PredictionMode.LL
			|| interp.reportAmbiguities) {
			return entryRule.get();
		}

		final PredictionMode prevMode = interp.getPredictionMode();
		final ANTLRErrorStrategy prevHandler = parser._errHandler;
		final int startIdx = parser._input.index();
		final int prevSyntaxErrors = parser._syntaxErrors;
		try {
			interp.setPredictionMode(PredictionMode.SLL);
			parser.setErrorHandler(ParserErrorDispatchSupport.SilentBailErrorStrategy.INSTANCE);
			return entryRule.get();
		}
		catch (ParserErrorDispatchSupport.TwoStageBailException ignored) {
			// Fall through to full-LL Stage 2 after finally restores mode and handler.
		}
		finally {
			interp.setPredictionMode(prevMode);
			parser.setErrorHandler(prevHandler);
		}

		parser._ctx = null;
		parser.matchedEOF = false;
		parser.errorRecoveryMode = false;
		parser.lastConsumed = null;
		parser._syntaxErrors = prevSyntaxErrors;
		parser.setState(-1);
		parser._precedenceStack.clear();
		parser._precedenceStack.push(0);
		prevHandler.reset(parser);
		interp.reset();
		parser._input.seek(startIdx >= 0 ? startIdx : 0);
		return entryRule.get();
	}
}
