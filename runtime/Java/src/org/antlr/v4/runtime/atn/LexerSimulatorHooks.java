/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * Cold reflective hook-override inspection, lazy line-coordinate resync
 * ({@code EF3}), and cold DFA state construction extracted from
 * {@link LexerATNSimulator} so helper-only subclasses stay fast-DFA eligible
 * without pinning classloaders or growing {@link LexerATNSimulator}.
 */
final class LexerSimulatorHooks {

	private static final Class<?> STRING_CHAR_STREAM_CLASS =
		org.antlr.v4.runtime.CharStreams.fromString("").getClass();

	private LexerSimulatorHooks() {
	}

	static boolean hasNoHookOverrides(Class<?> actual) {
		return NO_HOOK_OVERRIDES.get(actual);
	}

	/**
	 * Synchronizes {@code sim.line} and {@code sim.charPositionInLine} from
	 * {@code sim.recog._input} when {@code sim.lazyLineDirty} was set by
	 * line-free flat scanning ({@code EF3}), handling mid-stream split
	 * {@code "\r\n"} boundaries identically to {@link LexerATNSimulator#consume}.
	 */
	static void syncLazyLinePos(@NotNull LexerATNSimulator sim) {
		sim.lazyLineDirty = false;
		Lexer recog = sim.recog;
		CharStream raw = recog != null ? recog._input : null;
		if (raw == null) {
			return;
		}
		int pos = raw.index();
		if (pos <= 0) {
			sim.line = 1;
			sim.charPositionInLine = 0;
			return;
		}
		if (raw.getClass() == STRING_CHAR_STREAM_CLASS) {
			String s = raw.toString();
			if (pos <= s.length()) {
				syncLazyLinePosFromString(sim, s, pos);
				return;
			}
		}
		boolean nextIsLf = (raw.LA(1) == '\n');
		int line = 1;
		int col = 0;
		for (int offset = -pos; offset < 0; offset++) {
			int c = raw.LA(offset);
			if (c == '\n') {
				line++;
				col = 0;
			}
			else if (c == '\r') {
				boolean followedByLf = (offset + 1 < 0) ? (raw.LA(offset + 1) == '\n') : nextIsLf;
				if (followedByLf) {
					col++;
				}
				else {
					line++;
					col = 0;
				}
			}
			else {
				col++;
			}
		}
		sim.line = line;
		sim.charPositionInLine = col;
	}

	private static void syncLazyLinePosFromString(@NotNull LexerATNSimulator sim,
												  @NotNull String s,
												  int pos)
	{
		final int strLen = s.length();
		int line = 1;
		int lastStart = 0;
		int nextCr = s.indexOf('\r');
		if (nextCr < 0 || nextCr >= pos) {
			int p = s.indexOf('\n');
			while (p >= 0 && p < pos) {
				line++;
				lastStart = p + 1;
				p = lastStart < pos ? s.indexOf('\n', lastStart) : -1;
			}
			sim.line = line;
			sim.charPositionInLine = pos - lastStart;
			return;
		}
		int nextLf = s.indexOf('\n');
		if (nextLf >= pos) {
			nextLf = -1;
		}
		while (nextLf >= 0 || nextCr >= 0) {
			if (nextLf >= 0 && (nextCr < 0 || nextLf < nextCr)) {
				line++;
				lastStart = nextLf + 1;
				nextLf = lastStart < pos ? s.indexOf('\n', lastStart) : -1;
				if (nextLf >= pos) {
					nextLf = -1;
				}
			}
			else if (nextCr + 1 < strLen && s.charAt(nextCr + 1) == '\n') {
				if (nextCr + 1 >= pos) {
					// Split "\r\n" right at pos: '\n' not yet consumed, stays on current line.
					break;
				}
				line++;
				lastStart = nextCr + 2;
				nextLf = lastStart < pos ? s.indexOf('\n', lastStart) : -1;
				nextCr = lastStart < pos ? s.indexOf('\r', lastStart) : -1;
				if (nextLf >= pos) {
					nextLf = -1;
				}
				if (nextCr >= pos) {
					nextCr = -1;
				}
			}
			else {
				line++;
				lastStart = nextCr + 1;
				nextCr = lastStart < pos ? s.indexOf('\r', lastStart) : -1;
				if (nextCr >= pos) {
					nextCr = -1;
				}
			}
		}
		sim.line = line;
		sim.charPositionInLine = pos - lastStart;
	}

	/**
	 * Cold DFA state lookup/construction extracted from
	 * {@link LexerATNSimulator#addDFAState(ATNConfigSet, boolean)}.
	 */
	@NotNull
	static DFAState addDFAState(@NotNull LexerATNSimulator sim,
								@NotNull ATNConfigSet configs,
								boolean staticStart)
	{
		assert !configs.hasSemanticContext();

		final ATN atn = sim.atn;
		final int mode = sim.mode;
		final DFA dfa = atn.modeToDFA[mode];
		if (!dfa.states.isEmpty()) {
			DFAState proposed = new DFAState(dfa, configs);
			DFAState existing = dfa.states.get(proposed);
			if (existing != null) {
				if (staticStart && !existing.isStaticLexerStart()) {
					existing.markStaticLexerStart();
					LexerStaticFastPathAnalyzer.computeStaticFastSkipAndHidden(sim, dfa, existing);
				}
				return existing;
			}
		}

		configs.optimizeConfigs(sim);
		DFAState newState = new DFAState(dfa, configs.clone(true));

		ATNConfig firstConfigWithRuleStopState = null;
		for (int i = 0, n = configs.size(); i < n; i++) {
			ATNConfig c = configs.get(i);
			if (c.getState().stateType == ATNState.RULE_STOP) {
				firstConfigWithRuleStopState = c;
				break;
			}
		}

		if (firstConfigWithRuleStopState != null) {
			int prediction = atn.ruleToTokenType[firstConfigWithRuleStopState.getState().ruleIndex];
			LexerActionExecutor lexerActionExecutor = firstConfigWithRuleStopState.getLexerActionExecutor();
			newState.setAcceptState(new AcceptStateInfo(prediction, lexerActionExecutor));
			if (lexerActionExecutor == null) {
				LexerKeywordTable.markIfKeywordAccept(atn, mode, newState, prediction);
			}
		}

		newState.initStaticAsciiSelfLoop(0L, 0L, false);
		if (staticStart) {
			newState.markStaticLexerStart();
			LexerStaticFastPathAnalyzer.analyzeStaticStartState(sim, dfa, newState);
		}
		else if (sim.isFastDFAEligible()) {
			LexerStaticFastPathAnalyzer.analyzeState(sim, newState);
		}
		else if (newState.getAcceptKind() == DFAState.ACCEPT_TERMINAL) {
			newState.markStaticAcyclic();
			newState.markStaticEofError();
		}

		return dfa.addState(newState);
	}

	/**
	 * Cold reachable-config step extracted from
	 * {@link LexerATNSimulator#getReachableConfigSet}.
	 */
	static void getReachableConfigSet(@NotNull LexerATNSimulator sim,
									  @NotNull CharStream input,
									  @NotNull ATNConfigSet closure,
									  @NotNull ATNConfigSet reach,
									  int t)
	{
		// Skip lower-priority configs once an alternative already reached an accept state.
		int skipAlt = ATN.INVALID_ALT_NUMBER;
		for (int ci = 0, cn = closure.size(); ci < cn; ci++) {
			ATNConfig c = closure.get(ci);
			boolean currentAltReachedAcceptState = c.getAlt() == skipAlt;
			if (currentAltReachedAcceptState && c.hasPassedThroughNonGreedyDecision()) {
				continue;
			}

			final ATNState state = c.getState();
			if (sim.useFastExec) {
				if (state.noNonEpsilonOptimizedTransitions) {
					continue;
				}
				Transition single = state.singleNonEpsilonTransition;
				if (single != null) {
					if (single.matches(t, Lexer.MIN_CHAR_VALUE, Lexer.MAX_CHAR_VALUE)) {
						if (closeReachTarget(sim, input, c, single.target, reach, currentAltReachedAcceptState, t)) {
							skipAlt = c.getAlt();
						}
					}
					continue;
				}
			}
			final Transition[] frozen = state.frozenOptimizedTransitions();
			final int n = frozen != null ? frozen.length : state.getNumberOfOptimizedTransitions();
			for (int ti = 0; ti < n; ti++) {
				Transition trans = frozen != null ? frozen[ti] : state.getOptimizedTransition(ti);
				if (sim.useFastExec && trans.epsilon) {
					continue;
				}
				ATNState target = sim.getReachableTarget(trans, t);
				if (target != null) {
					if (closeReachTarget(sim, input, c, target, reach, currentAltReachedAcceptState, t)) {
						skipAlt = c.getAlt();
						break;
					}
				}
			}
		}
	}

	private static boolean closeReachTarget(@NotNull LexerATNSimulator sim,
											@NotNull CharStream input,
											@NotNull ATNConfig c,
											@NotNull ATNState target,
											@NotNull ATNConfigSet reach,
											boolean currentAltReachedAcceptState,
											int t)
	{
		LexerActionExecutor lexerActionExecutor = c.getLexerActionExecutor();
		if (lexerActionExecutor != null) {
			LexerActionExecutor fixed = lexerActionExecutor.fixOffsetBeforeMatch(input.index() - sim.startIndex);
			if (fixed != lexerActionExecutor) {
				if (sim.predTrace != null) {
					sim.predTrace.recordAbort = true;
				}
				lexerActionExecutor = fixed;
			}
		}
		return sim.closure(input, c.transform(target, lexerActionExecutor, true), reach,
			currentAltReachedAcceptState, true, t == CharStream.EOF);
	}

	/**
	 * Cold start-state closure computation extracted from
	 * {@link LexerATNSimulator#computeStartState}.
	 */
	@NotNull
	static ATNConfigSet computeStartState(@NotNull LexerATNSimulator sim,
										  @NotNull CharStream input,
										  @NotNull ATNState p)
	{
		PredictionContext initialContext = PredictionContext.EMPTY_FULL;
		int transitionCount = p.getNumberOfTransitions();
		ATNConfigSet configs = new OrderedATNConfigSet(ATNConfigSet.scratchCapacity(transitionCount));
		LexerKeywordTable kw = LexerKeywordTable.getForModeStart(sim.atn, sim.mode, p);
		for (int i = 0; i < transitionCount; i++) {
			if (kw != null && kw.isSuppressedAlt(i)) {
				continue;
			}
			ATNState target = p.transition(i).target;
			ATNConfig c = ATNConfig.create(target, i + 1, initialContext);
			sim.closure(input, c, configs, false, false, false);
		}
		return configs;
	}

	/**
	 * Cold epsilon-target computation extracted from
	 * {@link LexerATNSimulator#getEpsilonTarget}.
	 */
	@Nullable
	static ATNConfig getEpsilonTarget(@NotNull LexerATNSimulator sim,
									  @NotNull CharStream input,
									  @NotNull ATNConfig config,
									  @NotNull Transition t,
									  @NotNull ATNConfigSet configs,
									  boolean speculative,
									  boolean treatEofAsEpsilon)
	{
		switch (t.serializationType) {
		case Transition.EPSILON:
			return config.transform(t.target, true);

		case Transition.RULE:
			RuleTransition ruleTransition = (RuleTransition) t;
			if (sim.optimize_tail_calls && ruleTransition.optimizedTailCall && !config.getContext().hasEmpty()) {
				return config.transform(t.target, true);
			}
			PredictionContext newContext = config.getContext().getChild(ruleTransition.followState.stateNumber);
			return config.transform(t.target, newContext, true);

		case Transition.ACTION:
			if (config.getContext().hasEmpty()) {
				LexerActionExecutor lexerActionExecutor = LexerActionExecutor.append(
					config.getLexerActionExecutor(), sim.atn.lexerActions[((ActionTransition) t).actionIndex]);
				return config.transform(t.target, lexerActionExecutor, true);
			}
			return config.transform(t.target, true);

		case Transition.PREDICATE:
			PredicateTransition pt = (PredicateTransition) t;
			configs.markExplicitSemanticContext();
			boolean predResult;
			LexerPredEdgeTable.PredTrace trace = sim.predTrace;
			if (trace != null && trace.captureActive) {
				predResult = trace.evaluateOrReplay(sim, input, pt.ruleIndex, pt.predIndex, speculative);
			}
			else {
				predResult = sim.evaluatePredicate(input, pt.ruleIndex, pt.predIndex, speculative);
			}
			return predResult ? config.transform(t.target, true) : null;

		case Transition.ATOM:
		case Transition.RANGE:
		case Transition.SET:
			if (treatEofAsEpsilon
					&& t.matches(CharStream.EOF, Lexer.MIN_CHAR_VALUE, Lexer.MAX_CHAR_VALUE)) {
				return config.transform(t.target, false);
			}
			return null;

		case Transition.PRECEDENCE:
			throw new UnsupportedOperationException("Precedence predicates are not supported in lexers.");

		default:
			return null;
		}
	}

	/**
	 * Cold start-state ATN matching extracted from {@link LexerATNSimulator#matchATN}.
	 */
	static int matchATN(@NotNull LexerATNSimulator sim, @NotNull CharStream input) {
		final DFA dfa = sim.atn.modeToDFA[sim.mode];
		final int startEpoch = dfa.getClearEpoch();
		ATNState startState = sim.atn.modeToStartState.get(sim.mode);
		ATNConfigSet s0_closure = sim.computeStartState(input, startState);
		boolean suppressEdge = s0_closure.hasSemanticContext();
		if (suppressEdge) {
			s0_closure.clearExplicitSemanticContext();
		}

		DFAState next;
		if (!suppressEdge && sim.isFastDFAEligible()) {
			next = sim.addStaticStartDFAState(s0_closure);
		}
		else {
			next = sim.addDFAState(s0_closure);
			if (!suppressEdge) {
				next.markStaticLexerStart();
			}
		}
		if (!suppressEdge) {
			next = ColdDfaSupport.publishStartState(dfa, false, next, startEpoch);
		}
		return sim.execATN(input, next);
	}

	/**
	 * Cold speculative lexer predicate evaluation extracted from
	 * {@link LexerATNSimulator#evaluatePredicate}.
	 */
	static boolean evaluatePredicate(@NotNull LexerATNSimulator sim,
									 @NotNull CharStream input,
									 int ruleIndex,
									 int predIndex,
									 boolean speculative)
	{
		if (sim.recog == null) {
			return true;
		}
		if (!speculative) {
			return sim.recog.sempred(null, ruleIndex, predIndex);
		}
		int savedCharPositionInLine = sim.charPositionInLine;
		int savedLine = sim.line;
		if (sim.isFastDFAEligible() && input instanceof org.antlr.v4.runtime.CodePointCharStream) {
			org.antlr.v4.runtime.CodePointCharStream cs = (org.antlr.v4.runtime.CodePointCharStream) input;
			int index = cs.index();
			try {
				sim.consume(cs, cs.LA(1));
				return sim.recog.sempred(null, ruleIndex, predIndex);
			}
			finally {
				sim.charPositionInLine = savedCharPositionInLine;
				sim.line = savedLine;
				cs.seek(index);
			}
		}
		int index = input.index();
		int marker = input.mark();
		try {
			sim.consume(input);
			return sim.recog.sempred(null, ruleIndex, predIndex);
		}
		finally {
			sim.charPositionInLine = savedCharPositionInLine;
			sim.line = savedLine;
			input.seek(index);
			input.release(marker);
		}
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
