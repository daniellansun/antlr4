/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.runtime.tree.PureSemanticSpec;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Deque;

/** A parser simulator that mimics what ANTLR's generated
 *  parser code does. A ParserATNSimulator is used to make
 *  predictions via adaptivePredict but this class moves a pointer through the
 *  ATN to simulate parsing. ParserATNSimulator just
 *  makes us efficient rather than having to backtrack, for example.
 *
 *  This properly creates parse trees even for left recursive rules.
 *
 *  We rely on the left recursive rule invocation and special predicate
 *  transitions to make left recursive rules work.
 *
 *  See TestParserInterpreter for examples.
 */
public class ParserInterpreter extends Parser {
	private static final int HOOK_VISIT_STATE = 1;
	private static final int HOOK_VISIT_DECISION = 2;
	private static final int HOOK_VISIT_STOP = 4;
	private static final int HOOK_CREATE_CTX = 8;
	private static final int HOOK_ENTER_REC = 16;
	private static final int MAX_RETAINED_FAST_PARENTS = 256;

	private static final ClassValue<Integer> INTERP_HOOK_FLAGS = new ClassValue<Integer>() {
		@Override
		/**
		 * Returns which protected and public hooks {@code type} overrides.
		 * {@link ParserInterpreter} itself returns 0.
		 * @param type interpreter class to inspect
		 * @return the hook bitmask
		 */
		protected Integer computeValue(Class<?> type) {
			if (type == ParserInterpreter.class) {
				return Integer.valueOf(0);
			}
			int flags = 0;
			if (overridesProtected(type, "visitState", ATNState.class)) {
				flags |= HOOK_VISIT_STATE;
			}
			if (overridesProtected(type, "visitDecisionState", DecisionState.class)) {
				flags |= HOOK_VISIT_DECISION;
			}
			if (overridesProtected(type, "visitRuleStopState", ATNState.class)) {
				flags |= HOOK_VISIT_STOP;
			}
			if (overridesProtected(type, "createInterpreterRuleContext", ParserRuleContext.class, int.class, int.class)) {
				flags |= HOOK_CREATE_CTX;
			}
			if (overridesPublic(type, "enterRecursionRule", ParserRuleContext.class, int.class, int.class, int.class)) {
				flags |= HOOK_ENTER_REC;
			}
			return Integer.valueOf(flags);
		}
	};

	private static boolean overridesProtected(Class<?> type, String name, Class<?>... params) {
		Class<?> c = type;
		while (c != null && c != ParserInterpreter.class) {
			try {
				c.getDeclaredMethod(name, params);
				return true;
			}
			catch (NoSuchMethodException ignored) {
				c = c.getSuperclass();
			}
		}
		return false;
	}

	private static boolean overridesPublic(Class<?> type, String name, Class<?>... params) {
		try {
			return type.getMethod(name, params).getDeclaringClass() != ParserInterpreter.class;
		}
		catch (NoSuchMethodException ignored) {
			return true;
		}
	}

	/**
	 * Grammar file name returned by {@link #getGrammarFileName()}.
	 */
	protected final String grammarFileName;

	/**
	 * Parser ATN returned by {@link #getATN()}.
	 */
	protected final ATN atn;
	/** This identifies StarLoopEntryState's that begin the (...)*
	 *  precedence loops of left recursive rules.
	 */
	protected final BitSet pushRecursionContextStates;

	/**
	 * Display names copied from the vocabulary.
	 * @deprecated Use {@link #getVocabulary()} instead.
	 */
	@Deprecated
	protected final String[] tokenNames;

	/**
	 * Rule names returned by {@link #getRuleNames()}.
	 */
	protected final String[] ruleNames;
	@NotNull
	private final Vocabulary vocabulary;

	/** This stack corresponds to the _parentctx, _parentState pair of locals
	 *  that would exist on call stack frames with a recursive descent parser;
	 *  in the generated function for a left-recursive rule you'd see:
	 *
	 *  private EContext e(int _p) throws RecognitionException {
	 *      ParserRuleContext _parentctx = _ctx;    // Pair.a
	 *      int _parentState = getState();          // Pair.b
	 *      ...
	 *  }
	 *
	 *  Those values are used to create new recursive rule invocation contexts
	 *  associated with left operand of an alt like "expr '*' expr".
	 */
	protected final Deque<Tuple2<ParserRuleContext, Integer>> _parentContextStack =
		new ArrayDeque<>();

	/**
	 * Map from {@code (decision, inputIndex) -> forced alt} used when computing
	 * ambiguous parse trees. Currently supports a single active override.
	 */
	protected int overrideDecision = -1;
	/**
	 * Input index at which {@link #overrideDecision} is forced. {@code -1} means unset.
	 */
	protected int overrideDecisionInputIndex = -1;

	/**
	 * Alternative forced by {@link #addDecisionOverride}. {@code -1} means unset.
	 */
	protected int overrideDecisionAlt = -1;

	/**
	 * Set after the override has been applied once.
	 */
	protected boolean overrideDecisionReached = false; // latch and only override once; error might trigger infinite loop

	/** What is the current context when we override a decisions?  This tells
	 *  us what the root of the parse tree is when using override
	 *  for an ambiguity/lookahead check.
	 */
	protected InterpreterRuleContext overrideDecisionRoot = null;

	/**
	 * Root context of the current parse, or {@code null} before parsing and after {@link #reset()}.
	 */
	protected InterpreterRuleContext rootContext;

	/** Fine-grained virtual hook override bitmask cached via {@link #INTERP_HOOK_FLAGS}. */
	private final int hookFlags = INTERP_HOOK_FLAGS.get(getClass()).intValue();

	/**
	 * Parallel primitive/reference parent stack avoiding {@link Tuple2} and
	 * {@link Integer} boxing on left-recursive rules.
	 */
	private ParserRuleContext[] fastParentCtxs;
	private int[] fastParentStates;
	private int fastParentTop;

	/** A copy constructor that creates a new parser interpreter by reusing
	 *  the fields of a previous interpreter.
	 *
	 *  @param old The interpreter to copy
	 *
	 *  @since 4.5
	 */
	public ParserInterpreter(@NotNull ParserInterpreter old) {
		super(old.getInputStream());
		this.grammarFileName = old.grammarFileName;
		this.atn = old.atn;
		this.pushRecursionContextStates = old.pushRecursionContextStates;
		this.tokenNames = old.tokenNames;
		this.ruleNames = old.ruleNames;
		this.vocabulary = old.vocabulary;
		setInterpreter(new ParserATNSimulator(this, atn));
	}

	/**
	 * Creates an interpreter from token display names.
	 * @param grammarFileName grammar file name stored by this interpreter
	 * @param tokenNames token names passed to {@link VocabularyImpl#fromTokenNames}
	 * @param ruleNames parser rule names
	 * @param atn parser ATN
	 * @param input token stream to parse
	 * @deprecated Use {@link #ParserInterpreter(String, Vocabulary, Collection, ATN, TokenStream)} instead.
	 */
	@Deprecated
	public ParserInterpreter(String grammarFileName, Collection<String> tokenNames,
							 Collection<String> ruleNames, ATN atn, TokenStream input) {
		this(grammarFileName, VocabularyImpl.fromTokenNames(tokenNames.toArray(new String[0])), ruleNames, atn, input);
	}

	/**
	 * Creates an interpreter for {@code atn} and {@code input}.
	 * Star-loop entry states of precedence rules are recorded for left recursion.
	 * @param grammarFileName grammar file name stored by this interpreter
	 * @param vocabulary token vocabulary
	 * @param ruleNames parser rule names
	 * @param atn parser ATN
	 * @param input token stream to parse
	 */
	public ParserInterpreter(String grammarFileName, @NotNull Vocabulary vocabulary,
							 Collection<String> ruleNames, ATN atn, TokenStream input)
	{
		super(input);
		this.grammarFileName = grammarFileName;
		this.atn = atn;
		this.tokenNames = new String[atn.maxTokenType];
		for (int i = 0; i < tokenNames.length; i++) {
			tokenNames[i] = vocabulary.getDisplayName(i);
		}

		this.ruleNames = ruleNames.toArray(new String[0]);
		this.vocabulary = vocabulary;

		// identify the ATN states where pushNewRecursionContext() must be called
		this.pushRecursionContextStates = new BitSet(atn.states.size());
		for (ATNState state : atn.states) {
			if (!(state instanceof StarLoopEntryState)) {
				continue;
			}

			if (((StarLoopEntryState)state).precedenceRuleDecision) {
				this.pushRecursionContextStates.set(state.stateNumber);
			}
		}

		// get atn simulator that knows how to do predictions
		setInterpreter(new ParserATNSimulator(this, atn));
	}

	/**
	 * Clears the override latch, root context, and left-recursion parent stacks.
	 */
	@Override
	public void reset() {
		super.reset();
		overrideDecisionReached = false;
		overrideDecisionRoot = null;
		rootContext = null;
		if (_parentContextStack != null) {
			_parentContextStack.clear();
		}
		clearFastParents();
	}

	private void pushFastParent(ParserRuleContext ctx, int invokingState) {
		ParserRuleContext[] ctxs = fastParentCtxs;
		int top = fastParentTop;
		if (ctxs == null) {
			ctxs = new ParserRuleContext[8];
			fastParentCtxs = ctxs;
			fastParentStates = new int[8];
		}
		else if (top == ctxs.length) {
			int newCap = UnbufferedCharStream.growBufferLength(top, top + 1);
			ParserRuleContext[] newCtxs = Arrays.copyOf(ctxs, newCap);
			int[] newStates = Arrays.copyOf(fastParentStates, newCap);
			fastParentCtxs = newCtxs;
			fastParentStates = newStates;
			ctxs = newCtxs;
		}
		ctxs[top] = ctx;
		fastParentStates[top] = invokingState;
		fastParentTop = top + 1;
	}

	private void clearFastParents() {
		if (fastParentCtxs != null && fastParentCtxs.length > MAX_RETAINED_FAST_PARENTS) {
			fastParentCtxs = null;
			fastParentStates = null;
			fastParentTop = 0;
			return;
		}
		if (fastParentTop > 0) {
			Arrays.fill(fastParentCtxs, 0, fastParentTop, null);
			fastParentTop = 0;
		}
	}

	/**
	 * Returns {@link #atn}.
	 * @return the parser ATN
	 */
	@Override
	public ATN getATN() {
		return atn;
	}

	/**
	 * Returns {@link #tokenNames}.
	 * @return the token display names
	 * @deprecated Use {@link #getVocabulary()} instead.
	 */
	@Override
	@Deprecated
	public String[] getTokenNames() {
		return tokenNames;
	}

	/**
	 * Returns the vocabulary passed to the constructor.
	 * @return the token vocabulary
	 */
	@Override
	public Vocabulary getVocabulary() {
		return vocabulary;
	}

	/**
	 * Returns {@link #ruleNames}.
	 * @return the parser rule names
	 */
	@Override
	public String[] getRuleNames() {
		return ruleNames;
	}

	/**
	 * Returns {@link #grammarFileName}.
	 * @return the grammar file name
	 */
	@Override
	public String getGrammarFileName() {
		return grammarFileName;
	}

	/**
	 * Begin parsing at {@code startRuleIndex}.
	 *
	 * <p>Uses a single unified ATN execution loop that preserves all
	 * subclass overrides (via fine-grained {@link ClassValue} hook probing,
	 * including {@code GrammarParserInterpreter}), eliminates per-entry
	 * {@link Tuple2} boxing on left-recursive rules, fast-forwards single-edge
	 * epsilon chains, and enforces a visited-rule active-spine cycle guard
	 * against zero-consumption indirect left-recursion cycles.</p>
	 *
	 * @param startRuleIndex rule index at which to start
	 * @return the root context of the parse
	 */
	public ParserRuleContext parse(int startRuleIndex) {
		final ATN atn = this.atn;
		final RuleStartState startRuleStartState = atn.ruleToStartState[startRuleIndex];
		final int maxSym = atn.maxTokenType > 0 ? atn.maxTokenType : 65535;
		final int flags = this.hookFlags;
		final boolean directLoop = (flags & (HOOK_VISIT_STATE | HOOK_VISIT_STOP | HOOK_ENTER_REC)) == 0;
		final boolean customCreateCtx = (flags & HOOK_CREATE_CTX) != 0;
		final boolean customVisitDecision = (flags & HOOK_VISIT_DECISION) != 0;

		clearFastParents();
		rootContext = newInterpreterContext(null, ATNState.INVALID_STATE_NUMBER, startRuleIndex, customCreateCtx);
		ATNState p = startRuleStartState;
		if (startRuleStartState.isPrecedenceRule) {
			if (directLoop) {
				pushFastParent(_ctx, rootContext.invokingState);
				super.enterRecursionRule(rootContext, p.stateNumber, startRuleIndex, 0);
			}
			else {
				enterRecursionRule(rootContext, p.stateNumber, startRuleIndex, 0);
			}
		}
		else {
			enterRule(rootContext, p.stateNumber, startRuleIndex);
		}

		// Visited-rule active-spine guard for zero-consumption indirect left-recursion cycles.
		long activeSpineLow = startRuleIndex < 64 ? (1L << startRuleIndex) : 0L;
		BitSet activeSpineHigh = null;
		if (startRuleIndex >= 64) {
			activeSpineHigh = new BitSet();
			activeSpineHigh.set(startRuleIndex);
		}
		int spineTokenIndex = _input != null ? _input.index() : -1;

		try {
			while (true) {
				if (directLoop) {
					while (p.getStateType() != ATNState.RULE_STOP && p.getNumberOfTransitions() == 1) {
						Transition t = p.transition(0);
						if (t.getSerializationType() != Transition.EPSILON) {
							break;
						}
						if (pushRecursionContextStates.get(p.stateNumber) && !(t.target instanceof LoopEndState)) {
							setState(p.stateNumber);
							pushLeftRecursionContextDirect(p, customCreateCtx);
						}
						p = t.target;
					}
				}
				else {
					p = getATNState();
				}

				if (p.getStateType() == ATNState.RULE_STOP) {
					if (directLoop) {
						setState(p.stateNumber);
					}
					if (_ctx.isEmpty()) {
						if (startRuleStartState.isPrecedenceRule) {
							ParserRuleContext result = _ctx;
							ParserRuleContext parentCtx;
							if (directLoop) {
								int idx = --fastParentTop;
								parentCtx = fastParentCtxs[idx];
								fastParentCtxs[idx] = null;
							}
							else {
								parentCtx = _parentContextStack.pop().getItem1();
							}
							unrollRecursionContexts(parentCtx);
							return result;
						}
						else {
							exitRule();
							return rootContext;
						}
					}

					int exitedRule = p.ruleIndex;
					if (exitedRule >= 0 && exitedRule < 64) {
						activeSpineLow &= ~(1L << exitedRule);
					}
					else if (exitedRule >= 64 && activeSpineHigh != null) {
						activeSpineHigh.clear(exitedRule);
					}

					if (directLoop) {
						RuleStartState rss = atn.ruleToStartState[exitedRule];
						int invokingState;
						if (rss.isPrecedenceRule) {
							int idx = --fastParentTop;
							ParserRuleContext parentCtx = fastParentCtxs[idx];
							fastParentCtxs[idx] = null;
							invokingState = fastParentStates[idx];
							unrollRecursionContexts(parentCtx);
							setState(invokingState);
						}
						else {
							exitRule();
							invokingState = getState();
						}
						RuleTransition rt = (RuleTransition) atn.states.get(invokingState).transition(0);
						p = rt.followState;
						setState(p.stateNumber);
					}
					else {
						visitRuleStopState(p);
					}
					continue;
				}

				try {
					if (!directLoop) {
						visitState(p);
						continue;
					}
					setState(p.stateNumber);
					int predictedAlt = 1;
					if (p.getNumberOfTransitions() > 1) {
						if (customVisitDecision) {
							predictedAlt = visitDecisionState((DecisionState) p);
						}
						else {
							predictedAlt = predictDecisionDirect((DecisionState) p);
						}
					}

					Transition transition = p.transition(predictedAlt - 1);
					switch (transition.getSerializationType()) {
						case Transition.EPSILON:
							if (pushRecursionContextStates.get(p.stateNumber) && !(transition.target instanceof LoopEndState)) {
								pushLeftRecursionContextDirect(p, customCreateCtx);
							}
							p = transition.target;
							setState(p.stateNumber);
							break;

						case Transition.ATOM: {
							int label = ((AtomTransition) transition).label;
							if (label == Token.EOF) {
								_matchEOF();
							}
							else {
								_match(label);
							}
							p = transition.target;
							setState(p.stateNumber);
							break;
						}

						case Transition.RULE: {
							RuleStartState ruleStartState = (RuleStartState) transition.target;
							int ruleIndex = ruleStartState.ruleIndex;
							int curTokIdx = _input.index();
							if (curTokIdx != spineTokenIndex) {
								spineTokenIndex = curTokIdx;
								activeSpineLow = 0L;
								if (activeSpineHigh != null) {
									activeSpineHigh.clear();
								}
							}
							else if (isRuleInSpine(ruleIndex, activeSpineLow, activeSpineHigh)) {
								String rname = (ruleIndex >= 0 && ruleIndex < ruleNames.length)
									? ruleNames[ruleIndex] : ("rule#" + ruleIndex);
								throw new IllegalStateException("Zero-consumption left-recursive cycle detected at rule '" + rname + "'");
							}
							if (ruleIndex >= 0 && ruleIndex < 64) {
								activeSpineLow |= (1L << ruleIndex);
							}
							else if (ruleIndex >= 64) {
								if (activeSpineHigh == null) {
									activeSpineHigh = new BitSet();
								}
								activeSpineHigh.set(ruleIndex);
							}

							InterpreterRuleContext newctx = newInterpreterContext(_ctx, p.stateNumber, ruleIndex, customCreateCtx);
							if (ruleStartState.isPrecedenceRule) {
								pushFastParent(_ctx, newctx.invokingState);
								super.enterRecursionRule(newctx, ruleStartState.stateNumber, ruleIndex, ((RuleTransition) transition).precedence);
							}
							else {
								enterRule(newctx, ruleStartState.stateNumber, ruleIndex);
							}
							p = ruleStartState;
							break;
						}

						default:
							applyCommonTransition(transition, maxSym);
							p = transition.target;
							setState(p.stateNumber);
							break;
					}
				}
				catch (RecognitionException e) {
					setState(atn.ruleToStopState[p.ruleIndex].stateNumber);
					getContext().exception = e;
					getErrorHandler().reportError(this, e);
					recover(e);
					activeSpineLow = 0L;
					if (activeSpineHigh != null) {
						activeSpineHigh.clear();
					}
					spineTokenIndex = -1;
					if (directLoop) {
						p = atn.states.get(getState());
					}
				}
			}
		}
		finally {
			clearFastParents();
		}
	}

	/**
	 * Parses starting at {@code startRuleIndex} and evaluates the resulting
	 * materialized parse tree bottom-up post-parse using
	 * {@link PureSemanticSpec}, throwing {@link IllegalStateException} if
	 * {@link PureSemanticSpec#validateAlt} rejects any rule node (no
	 * speculative rollback).
	 *
	 * @param startRuleIndex start rule index
	 * @param spec post-parse semantic evaluation and validation callback
	 * @param <V> semantic value type
	 * @return the reduced semantic value of the start rule
	 * @since 4.13.2.21
	 */
	@Nullable
	public <V> V parseAndEvaluate(int startRuleIndex, @NotNull PureSemanticSpec<V> spec) {
		boolean prevBuild = getBuildParseTree();
		setBuildParseTree(true);
		try {
			ParserRuleContext root = parse(startRuleIndex);
			return org.antlr.v4.runtime.tree.Trees.evaluatePureTree(root, spec);
		}
		finally {
			setBuildParseTree(prevBuild);
		}
	}

	private void applyCommonTransition(Transition transition, int maxSym) {
		switch (transition.getSerializationType()) {
			case Transition.RANGE:
			case Transition.SET:
			case Transition.NOT_SET:
				matchSetTransition(transition, maxSym);
				break;
			case Transition.WILDCARD:
				matchWildcard();
				break;
			case Transition.PREDICATE: {
				PredicateTransition pt = (PredicateTransition) transition;
				if (!sempred(_ctx, pt.ruleIndex, pt.predIndex)) {
					throw new FailedPredicateException(this);
				}
				break;
			}
			case Transition.ACTION: {
				ActionTransition at = (ActionTransition) transition;
				action(_ctx, at.ruleIndex, at.actionIndex);
				break;
			}
			case Transition.PRECEDENCE: {
				int prec = ((PrecedencePredicateTransition) transition).precedence;
				if (!precpred(_ctx, prec)) {
					throw new FailedPredicateException(this, String.format("precpred(_ctx, %d)", prec));
				}
				break;
			}
			default:
				throw new UnsupportedOperationException("Unrecognized ATN transition type.");
		}
	}

	private static boolean isRuleInSpine(int ruleIndex, long activeSpineLow, @Nullable BitSet activeSpineHigh) {
		if (ruleIndex < 0) {
			return false;
		}
		if (ruleIndex < 64) {
			return (activeSpineLow & (1L << ruleIndex)) != 0L;
		}
		return activeSpineHigh != null && activeSpineHigh.get(ruleIndex);
	}

	private InterpreterRuleContext newInterpreterContext(ParserRuleContext parent, int invokingState,
														 int ruleIndex, boolean customCreateCtx) {
		return customCreateCtx
			? createInterpreterRuleContext(parent, invokingState, ruleIndex)
			: new InterpreterRuleContext(parent, invokingState, ruleIndex);
	}

	private int predictDecisionDirect(DecisionState ds) {
		_sync();
		return predictDecisionAlt(ds.decision);
	}

	private int predictDecisionAlt(int decision) {
		if (decision == overrideDecision && _input.index() == overrideDecisionInputIndex && !overrideDecisionReached) {
			overrideDecisionReached = true;
			return overrideDecisionAlt;
		}
		ParserATNSimulator interp = getInterpreter();
		int predictedAlt = interp.tryFastLl1(_input, decision);
		return predictedAlt != 0 ? predictedAlt : interp.adaptivePredict(_input, decision, _ctx);
	}

	private void pushLeftRecursionContextDirect(ATNState p, boolean customCreateCtx) {
		int top = fastParentTop - 1;
		InterpreterRuleContext localctx = newInterpreterContext(
			fastParentCtxs[top], fastParentStates[top], _ctx.getRuleIndex(), customCreateCtx);
		pushNewRecursionContext(localctx,
								atn.ruleToStartState[p.ruleIndex].stateNumber,
								_ctx.getRuleIndex());
	}

	private void matchSetTransition(Transition transition, int maxSym) {
		Token t = _input.LT(1);
		int ttype = t.getType();
		if (transition.matches(ttype, Token.MIN_USER_TOKEN_TYPE, maxSym)) {
			if (ttype == Token.EOF) {
				matchedEOF = true;
				if (reportMatchRequired || errorRecoveryMode) {
					_errHandler.reportMatch(this);
				}
				consume(t);
			}
			else {
				_matchSet(t, true);
			}
		}
		else {
			Token recovered = recoverInline();
			if (_buildParseTrees && recovered != null && recovered.getTokenIndex() == -1) {
				_ctx.addErrorNode(createErrorNode(_ctx, recovered));
			}
		}
	}

	/**
	 * Records the parent context and invoking state, then enters the recursive rule.
	 * @param localctx context for this recursive invocation
	 * @param state invoking state
	 * @param ruleIndex rule being entered
	 * @param precedence precedence of this invocation
	 */
	@Override
	public void enterRecursionRule(ParserRuleContext localctx, int state, int ruleIndex, int precedence) {
		_parentContextStack.push(Tuple.create(_ctx, localctx.invokingState));
		super.enterRecursionRule(localctx, state, ruleIndex, precedence);
	}

	/**
	 * Returns the ATN state for {@link #getState()}.
	 * @return the current ATN state
	 */
	protected ATNState getATNState() {
		return atn.states.get(getState());
	}

	/**
	 * Follows one transition out of {@code p}, predicting when {@code p} has more than one.
	 * @param p state being visited
	 */
	protected void visitState(ATNState p) {
		int predictedAlt = 1;
		if (p.getNumberOfTransitions() > 1) {
			predictedAlt = visitDecisionState((DecisionState) p);
		}

		Transition transition = p.transition(predictedAlt - 1);
		switch (transition.getSerializationType()) {
			case Transition.EPSILON:
				if (pushRecursionContextStates.get(p.stateNumber) && !(transition.target instanceof LoopEndState)) {
					pushLeftRecursionContext(p);
				}
				break;

			case Transition.ATOM:
				match(((AtomTransition) transition).label);
				break;

			case Transition.RULE:
				visitRuleTransition(p, transition);
				break;

			default:
				applyCommonTransition(transition, atn.maxTokenType > 0 ? atn.maxTokenType : 65535);
				break;
		}

		setState(transition.target.stateNumber);
	}

	private void visitRuleTransition(ATNState p, Transition transition) {
		RuleStartState ruleStartState = (RuleStartState) transition.target;
		int ruleIndex = ruleStartState.ruleIndex;
		InterpreterRuleContext newctx = createInterpreterRuleContext(_ctx, p.stateNumber, ruleIndex);
		if (ruleStartState.isPrecedenceRule) {
			enterRecursionRule(newctx, ruleStartState.stateNumber, ruleIndex, ((RuleTransition) transition).precedence);
		}
		else {
			enterRule(newctx, transition.target.stateNumber, ruleIndex);
		}
	}

	private void pushLeftRecursionContext(ATNState p) {
		// We are at the start of a left recursive rule's (...)* loop
		// and we're not taking the exit branch of loop.
		InterpreterRuleContext localctx =
			createInterpreterRuleContext(_parentContextStack.peek().getItem1(),
										 _parentContextStack.peek().getItem2(),
										 _ctx.getRuleIndex());
		pushNewRecursionContext(localctx,
								atn.ruleToStartState[p.ruleIndex].stateNumber,
								_ctx.getRuleIndex());
	}

	/** Method visitDecisionState() is called when the interpreter reaches
	 *  a decision state (instance of DecisionState). It gives an opportunity
	 *  for subclasses to track interesting things.
	 * @param p decision state being visited
	 * @return the predicted alternative, counting from 1
	 */
	protected int visitDecisionState(DecisionState p) {
		int predictedAlt = 1;
		if (p.getNumberOfTransitions() > 1) {
			getErrorHandler().sync(this);
			predictedAlt = predictDecisionAlt(p.decision);
		}
		return predictedAlt;
	}

	/**
	 * Provide simple "factory" for InterpreterRuleContext's.
	 * @param parent parent context
	 * @param invokingStateNumber invoking ATN state
	 * @param ruleIndex rule index stored on the context
	 * @return a new interpreter context
	 * @since 4.5.1
	 */
	protected InterpreterRuleContext createInterpreterRuleContext(
		ParserRuleContext parent,
		int invokingStateNumber,
		int ruleIndex)
	{
		return new InterpreterRuleContext(parent, invokingStateNumber, ruleIndex);
	}

	/**
	 * Exits the rule that stopped at {@code p} and moves to the invoking follow state.
	 * A precedence rule unrolls the recursion context instead.
	 * @param p rule-stop state
	 */
	protected void visitRuleStopState(ATNState p) {
		RuleStartState ruleStartState = atn.ruleToStartState[p.ruleIndex];
		if (ruleStartState.isPrecedenceRule) {
			Tuple2<ParserRuleContext, Integer> parentContext = _parentContextStack.pop();
			unrollRecursionContexts(parentContext.getItem1());
			setState(parentContext.getItem2());
		}
		else {
			exitRule();
		}

		RuleTransition ruleTransition = (RuleTransition)atn.states.get(getState()).transition(0);
		setState(ruleTransition.followState.stateNumber);
	}

	/** Override this parser interpreters normal decision-making process
	 *  at a particular decision and input token index. Instead of
	 *  allowing the adaptive prediction mechanism to choose the
	 *  first alternative within a block that leads to a successful parse,
	 *  force it to take the alternative, 1..n for n alternatives.
	 *
	 *  As an implementation limitation right now, you can only specify one
	 *  override. This is sufficient to allow construction of different
	 *  parse trees for ambiguous input. It means re-parsing the entire input
	 *  in general because you're never sure where an ambiguous sequence would
	 *  live in the various parse trees. For example, in one interpretation,
	 *  an ambiguous input sequence would be matched completely in expression
	 *  but in another it could match all the way back to the root.
	 *
	 *  s : e '!'? ;
	 *  e : ID
	 *    | ID '!'
	 *    ;
	 *
	 *  Here, x! can be matched as (s (e ID) !) or (s (e ID !)). In the first
	 *  case, the ambiguous sequence is fully contained only by the root.
	 *  In the second case, the ambiguous sequences fully contained within just
	 *  e, as in: (e ID !).
	 *
	 *  Rather than trying to optimize this and make
	 *  some intelligent decisions for optimization purposes, I settled on
	 *  just re-parsing the whole input and then using
	 *  {link Trees#getRootOfSubtreeEnclosingRegion} to find the minimal
	 *  subtree that contains the ambiguous sequence. I originally tried to
	 *  record the call stack at the point the parser detected and ambiguity but
	 *  left recursive rules create a parse tree stack that does not reflect
	 *  the actual call stack. That impedance mismatch was enough to make
	 *  it it challenging to restart the parser at a deeply nested rule
	 *  invocation.
	 *
	 *  Only parser interpreters can override decisions so as to avoid inserting
	 *  override checking code in the critical ALL(*) prediction execution path.
	 *
	 * @param decision decision number to override
	 * @param tokenIndex input index at which the override applies
	 * @param forcedAlt alternative to force, counting from 1
	 * @since 4.5
	 */
	public void addDecisionOverride(int decision, int tokenIndex, int forcedAlt) {
		overrideDecision = decision;
		overrideDecisionInputIndex = tokenIndex;
		overrideDecisionAlt = forcedAlt;
	}

	/**
	 * Returns the context that was current when the decision override was applied.
	 * @return that context, or {@code null} when no override has been reached
	 */
	public InterpreterRuleContext getOverrideDecisionRoot() {
		return overrideDecisionRoot;
	}

	/** Rely on the error handler for this parser but, if no tokens are consumed
	 *  to recover, add an error node. Otherwise, nothing is seen in the parse
	 *  tree.
	 * @param e exception being recovered from
	 */
	protected void recover(RecognitionException e) {
		int i = _input.index();
		getErrorHandler().recover(this, e);
		if ( _input.index()==i ) {
			// no input consumed, better add an error node
			Token tok = e.getOffendingToken();
			int expectedTokenType = Token.INVALID_TYPE;
			if ( e instanceof InputMismatchException ) {
				InputMismatchException ime = (InputMismatchException)e;
				if ( !ime.getExpectedTokens().isNil() ) {
					expectedTokenType = ime.getExpectedTokens().getMinElement(); // get any element
				}
			}
			TokenSource tokenSource = tok != null ? tok.getTokenSource() : null;
			CharStream inputStream = tokenSource != null ? tokenSource.getInputStream() : null;
			String text = tok != null ? tok.getText() : null;
			int line = tok != null ? tok.getLine() : 0;
			int charPositionInLine = tok != null ? tok.getCharPositionInLine() : -1;
			Token errToken =
				getTokenFactory().create(Tuple.create(tokenSource, inputStream),
			                             expectedTokenType, text,
			                             Token.DEFAULT_CHANNEL,
			                            -1, -1, // invalid start/stop
			                             line, charPositionInLine);
			_ctx.addErrorNode(createErrorNode(_ctx, errToken));
		}
	}

	/**
	 * Asks the error handler for an inline recovery token.
	 * @return the token returned by the error handler
	 */
	protected Token recoverInline() {
		return _errHandler.recoverInline(this);
	}

	/** Return the root of the parse, which can be useful if the parser
	 *  bails out. You still can access the top node. Note that,
	 *  because of the way left recursive rules add children, it's possible
	 *  that the root will not have any children if the start rule immediately
	 *  called and left recursive rule that fails.
	 *
	 * @return {@link #rootContext}
	 * @since 4.5.1
	 */
	public InterpreterRuleContext getRootContext() {
		return rootContext;
	}
}
