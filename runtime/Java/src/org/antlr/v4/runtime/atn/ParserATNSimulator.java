/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BailErrorStrategy;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ConsoleErrorListener;
import org.antlr.v4.runtime.FailedPredicateException;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserErrorListener;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;

import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.PredDecisionTree;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Tuple2;

import java.lang.ref.SoftReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiPredicate;

/**
 * The embodiment of the adaptive LL(*), ALL(*), parsing strategy.
 *
 * <p>
 * The basic complexity of the adaptive strategy makes it harder to understand.
 * We begin with ATN simulation to build paths in a DFA. Subsequent prediction
 * requests go through the DFA first. If they reach a state without an edge for
 * the current symbol, the algorithm fails over to the ATN simulation to
 * complete the DFA path for the current input (until it finds a conflict state
 * or uniquely predicting state).</p>
 *
 * <p>
 * All of that is done without using the outer context because we want to create
 * a DFA that is not dependent upon the rule invocation stack when we do a
 * prediction. One DFA works in all contexts. We avoid using context not
 * necessarily because it's slower, although it can be, but because of the DFA
 * caching problem. The closure routine only considers the rule invocation stack
 * created during prediction beginning in the decision rule. For example, if
 * prediction occurs without invoking another rule's ATN, there are no context
 * stacks in the configurations. When lack of context leads to a conflict, we
 * don't know if it's an ambiguity or a weakness in the strong LL(*) parsing
 * strategy (versus full LL(*)).</p>
 *
 * <p>
 * When SLL yields a configuration set with conflict, we rewind the input and
 * retry the ATN simulation, this time using full outer context without adding
 * to the DFA. Configuration context stacks will be the full invocation stacks
 * from the start rule. If we get a conflict using full context, then we can
 * definitively say we have a true ambiguity for that input sequence. If we
 * don't get a conflict, it implies that the decision is sensitive to the outer
 * context. (It is not context-sensitive in the sense of context-sensitive
 * grammars.)</p>
 *
 * <p>
 * The next time we reach this DFA state with an SLL conflict, through DFA
 * simulation, we will again retry the ATN simulation using full context mode.
 * This is slow because we can't save the results and have to "interpret" the
 * ATN each time we get that input.</p>
 *
 * <p>
 * <strong>CACHING FULL CONTEXT PREDICTIONS</strong></p>
 *
 * <p>
 * We could cache results from full context to predicted alternative easily and
 * that saves a lot of time but doesn't work in presence of predicates. The set
 * of visible predicates from the ATN start state changes depending on the
 * context, because closure can fall off the end of a rule. I tried to cache
 * tuples (stack context, semantic context, predicted alt) but it was slower
 * than interpreting and much more complicated. Also required a huge amount of
 * memory. The goal is not to create the world's fastest parser anyway. I'd like
 * to keep this algorithm simple. By launching multiple threads, we can improve
 * the speed of parsing across a large number of files.</p>
 *
 * <p>
 * There is no strict ordering between the amount of input used by SLL vs LL,
 * which makes it really hard to build a cache for full context. Let's say that
 * we have input A B C that leads to an SLL conflict with full context X. That
 * implies that using X we might only use A B but we could also use A B C D to
 * resolve conflict. Input A B C D could predict alternative 1 in one position
 * in the input and A B C E could predict alternative 2 in another position in
 * input. The conflicting SLL configurations could still be non-unique in the
 * full context prediction, which would lead us to requiring more input than the
 * original A B C.	To make a	prediction cache work, we have to track	the exact
 * input	used during the previous prediction. That amounts to a cache that maps
 * X to a specific DFA for that context.</p>
 *
 * <p>
 * Something should be done for left-recursive expression predictions. They are
 * likely LL(1) + pred eval. Easier to do the whole SLL unless error and retry
 * with full LL thing Sam does.</p>
 *
 * <p>
 * <strong>AVOIDING FULL CONTEXT PREDICTION</strong></p>
 *
 * <p>
 * We avoid doing full context retry when the outer context is empty, we did not
 * dip into the outer context by falling off the end of the decision state rule,
 * or when we force SLL mode.</p>
 *
 * <p>
 * As an example of the not dip into outer context case, consider as super
 * constructor calls versus function calls. One grammar might look like
 * this:</p>
 *
 * <pre>
 * ctorBody
 *   : '{' superCall? stat* '}'
 *   ;
 * </pre>
 *
 * <p>
 * Or, you might see something like</p>
 *
 * <pre>
 * stat
 *   : superCall ';'
 *   | expression ';'
 *   | ...
 *   ;
 * </pre>
 *
 * <p>
 * In both cases I believe that no closure operations will dip into the outer
 * context. In the first case ctorBody in the worst case will stop at the '}'.
 * In the 2nd case it should stop at the ';'. Both cases should stay within the
 * entry rule and not dip into the outer context.</p>
 *
 * <p>
 * <strong>PREDICATES</strong></p>
 *
 * <p>
 * Predicates are always evaluated if present in either SLL or LL both. SLL and
 * LL simulation deals with predicates differently. SLL collects predicates as
 * it performs closure operations like ANTLR v3 did. It delays predicate
 * evaluation until it reaches and accept state. This allows us to cache the SLL
 * ATN simulation whereas, if we had evaluated predicates on-the-fly during
 * closure, the DFA state configuration sets would be different and we couldn't
 * build up a suitable DFA.</p>
 *
 * <p>
 * When building a DFA accept state during ATN simulation, we evaluate any
 * predicates and return the sole semantically valid alternative. If there is
 * more than 1 alternative, we report an ambiguity. If there are 0 alternatives,
 * we throw an exception. Alternatives without predicates act like they have
 * true predicates. The simple way to think about it is to strip away all
 * alternatives with false predicates and choose the minimum alternative that
 * remains.</p>
 *
 * <p>
 * When we start in the DFA and reach an accept state that's predicated, we test
 * those and return the minimum semantically viable alternative. If no
 * alternatives are viable, we throw an exception.</p>
 *
 * <p>
 * During full LL ATN simulation, closure always evaluates predicates and
 * on-the-fly. This is crucial to reducing the configuration set size during
 * closure. It hits a landmine when parsing with the Java grammar, for example,
 * without this on-the-fly evaluation.</p>
 *
 * <p>
 * <strong>SHARING DFA</strong></p>
 *
 * <p>
 * All instances of the same parser share the same decision DFAs through a
 * static field. Each instance gets its own ATN simulator but they share the
 * same {@link ATN#decisionToDFA} field. They also share a
 * {@link PredictionContextCache} object that makes sure that all
 * {@link PredictionContext} objects are shared among the DFA states. This makes
 * a big size difference.</p>
 *
 * <p>
 * <strong>THREAD SAFETY</strong></p>
 *
 * <p>
 * The {@link ParserATNSimulator} locks on the {@link ATN#decisionToDFA} field when
 * it adds a new DFA object to that array. {@link #addDFAEdge}
 * locks on the DFA for the current decision when setting the
 * {@link DFAState#edges} field. {@link #addDFAState} locks on
 * the DFA for the current decision when looking up a DFA state to see if it
 * already exists. We must make sure that all requests to add DFA states that
 * are equivalent result in the same shared DFA object. This is because lots of
 * threads will be trying to update the DFA at once. The
 * {@link #addDFAState} method also locks inside the DFA lock
 * but this time on the shared context cache when it rebuilds the
 * configurations' {@link PredictionContext} objects using cached
 * subgraphs/nodes. No other locking occurs, even during DFA simulation. This is
 * safe as long as we can guarantee that all threads referencing
 * {@code s.edge[t]} get the same physical target {@link DFAState}, or
 * {@code null}. Once into the DFA, the DFA simulation does not reference the
 * {@link DFA#states} map. It follows the {@link DFAState#edges} field to new
 * targets. The DFA simulator will either find {@link DFAState#edges} to be
 * {@code null}, to be non-{@code null} and {@code dfa.edges[t]} null, or
 * {@code dfa.edges[t]} to be non-null. The
 * {@link #addDFAEdge} method could be racing to set the field
 * but in either case the DFA simulator works; if {@code null}, and requests ATN
 * simulation. It could also race trying to get {@code dfa.edges[t]}, but either
 * way it will work because it's not doing a test and set operation.</p>
 *
 * <p>
 * <strong>Starting with SLL then failing to combined SLL/LL (Two-Stage
 * Parsing)</strong></p>
 *
 * <p>
 * Sam pointed out that if SLL does not give a syntax error, then there is no
 * point in doing full LL, which is slower. We only have to try LL if we get a
 * syntax error. For maximum speed, Sam starts the parser set to pure SLL
 * mode with the {@link BailErrorStrategy}:</p>
 *
 * <pre>
 * parser.{@link Parser#getInterpreter() getInterpreter()}.{@link #setPredictionMode setPredictionMode}{@code (}{@link PredictionMode#SLL}{@code )};
 * parser.{@link Parser#setErrorHandler setErrorHandler}(new {@link BailErrorStrategy}());
 * </pre>
 *
 * <p>
 * If it does not get a syntax error, then we're done. If it does get a syntax
 * error, we need to retry with the combined SLL/LL strategy.</p>
 *
 * <p>
 * The reason this works is as follows. If there are no SLL conflicts, then the
 * grammar is SLL (at least for that input set). If there is an SLL conflict,
 * the full LL analysis must yield a set of viable alternatives which is a
 * subset of the alternatives reported by SLL. If the LL set is a singleton,
 * then the grammar is LL but not SLL. If the LL set is the same size as the SLL
 * set, the decision is SLL. If the LL set has size &gt; 1, then that decision
 * is truly ambiguous on the current input. If the LL set is smaller, then the
 * SLL conflict resolution might choose an alternative that the full LL would
 * rule out as a possibility based upon better context information. If that's
 * the case, then the SLL parse will definitely get an error because the full LL
 * analysis says it's not viable. If SLL conflict resolution chooses an
 * alternative within the LL set, them both SLL and LL would choose the same
 * alternative because they both choose the minimum of multiple conflicting
 * alternatives.</p>
 *
 * <p>
 * Let's say we have a set of SLL conflicting alternatives {@code {1, 2, 3}} and
 * a smaller LL set called <em>s</em>. If <em>s</em> is {@code {2, 3}}, then SLL
 * parsing will get an error because SLL will pursue alternative 1. If
 * <em>s</em> is {@code {1, 2}} or {@code {1, 3}} then both SLL and LL will
 * choose the same alternative because alternative one is the minimum of either
 * set. If <em>s</em> is {@code {2}} or {@code {3}} then SLL will get a syntax
 * error. If <em>s</em> is {@code {1}} then SLL will succeed.</p>
 *
 * <p>
 * Of course, if the input is invalid, then we will get an error for sure in
 * both SLL and LL parsing. Erroneous input will therefore require 2 passes over
 * the input.</p>
 */
public class ParserATNSimulator extends ATNSimulator {
	public static final boolean debug = false;
	public static final boolean dfa_debug = false;
	public static final boolean retry_debug = false;

	@NotNull
	private PredictionMode predictionMode = PredictionMode.LL;
	public boolean force_global_context = false;
	public boolean always_try_local_context = true;

	/**
	 * Determines whether the DFA is used for full-context predictions. When
	 * {@code true}, the DFA stores transition information for both full-context
	 * and SLL parsing; otherwise, the DFA only stores SLL transition
	 * information.
	 *
	 * <p>
	 * For some grammars, enabling the full-context DFA can result in a
	 * substantial performance improvement. However, this improvement typically
	 * comes at the expense of memory used for storing the cached DFA states,
	 * configuration sets, and prediction contexts.</p>
	 *
	 * <p>
	 * The default value is {@code false}.</p>
	 */
	public boolean enable_global_context_dfa = false;
	public boolean optimize_unique_closure = true;
	public boolean optimize_ll1 = true;
	/**
	 * @deprecated This flag is not currently used by the ATN simulator.
	 */
	@Deprecated
	public boolean optimize_hidden_conflicted_configs = false;
	public boolean optimize_tail_calls = true;
	public boolean tail_call_preserves_sll = true;
	public boolean treat_sllk1_conflict_as_ambiguity = false;

	@Nullable
	protected final Parser parser;

	/**
	 * Exact base-class gate ({@code getClass() == ParserATNSimulator.class}).
	 * Package-private so {@link EpsilonClosure} and {@link ReachComputation}
	 * take monomorphic direct paths only on the base simulator, while any
	 * overriding subclass always observes every protected hook.
	 */
	final boolean isBaseSimulator = getClass() == ParserATNSimulator.class;

	/**
	 * When {@code true}, ambiguous alternatives are reported when they are
	 * encountered within {@link #execATN}. When {@code false}, these messages
	 * are suppressed. The default is {@code false}.
	 * <p>
	 * When messages about ambiguous alternatives are not required, setting this
	 * to {@code false} enables additional internal optimizations which may lose
	 * this information.
	 */
	public boolean reportAmbiguities = false;

	/** By default we do full context-sensitive LL(*) parsing not
	 *  Strong LL(*) parsing. If we fail with Strong LL(*) we
	 *  try full LL(*). That means we rewind and use context information
	 *  when closure operations fall off the end of the rule that
	 *  holds the decision were evaluating.
	 */
	protected boolean userWantsCtxSensitive = true;

	private DFA dfa;

	/** Maximum backing-table capacity retained in the per-thread scratch pool. */
	private static final int MAX_POOLED_SCRATCH_CAPACITY = 4096;

	/**
	 * Maximum retained {@link PredictionContextCache} table capacity in
	 * {@link ThreadScratch}, matching {@code PredictionContextCache.MAX_RETAINED_CAPACITY}
	 * so large Groovy expression/statement closures do not discard and repeatedly
	 * rehash from capacity 64 across decisions (still soft-referenced).
	 */
	private static final int MAX_POOLED_CONTEXT_CACHE_CAPACITY = 16384;

	/**
	 * Bounded per-thread pool of stateless ATN-simulation scratch buffers
	 * (zero references to {@link Parser}, {@link ATN}, {@link DFA}, or
	 * {@link ParserATNSimulator}), checked out on cold prediction entry and
	 * cleared + returned in {@code finally} so per-file parser instances reuse
	 * warm {@link PredictionContextCache} / {@link ConflictDetector} /
	 * {@link ContextIdentityMap} tables across files without GC churn or
	 * re-entrancy hazards.
	 */
	private static final ThreadLocal<SoftReference<ThreadScratch>> THREAD_SCRATCH = new ThreadLocal<>();

	/**
	 * Fixed-capacity (16-entry) per-decision deduplication filter for semantic
	 * predicates whose text matches {@link PredicateAllowListMatcher}'s closed
	 * allow-list across a single decision's SLL-to-LL failover at
	 * {@code startIndex}.
	 *
	 * <p>This is strictly a syntactic allow-list deduplication filter — it is
	 * not a proof that a predicate is a pure function of an RHS semantic tuple.
	 * Predicates outside the closed allow-list are never stored and are always
	 * re-evaluated. Re-entrant {@link #adaptivePredict} invocations push a
	 * separate child frame on the stack so they never read, write, or clear an
	 * enclosing decision's entries. Beyond capacity 16, when
	 * {@link #reportAmbiguities} is {@code true}, or on non-base simulator
	 * subclasses, {@link Parser#sempred} may be re-evaluated.</p>
	 */
	private static final class PurePredicateMemo implements BiPredicate<Recognizer<?, ?>, SemanticContext.Predicate> {
		private static final int CAPACITY = 16;
		private final long[] keys = new long[CAPACITY];
		private final byte[] vals = new byte[CAPACITY];
		int startIndex = Integer.MIN_VALUE;
		private int count;
		@Nullable PurePredicateMemo parent;
		@Nullable PurePredicateMemo child;

		void resetForFrame(int index) {
			count = 0;
			startIndex = index;
		}

		void clear() {
			count = 0;
			startIndex = Integer.MIN_VALUE;
		}

		boolean eval(@NotNull Recognizer<?, ?> parser, @NotNull SemanticContext.Predicate pred) {
			if (!PredicateAllowListMatcher.isAllowListed(parser, pred)) {
				return pred.eval(parser, null);
			}
			final long key = (((long) pred.ruleIndex) << 32) | (pred.predIndex & 0xFFFFFFFFL);
			final int n = count;
			for (int i = 0; i < n; i++) {
				if (keys[i] == key) {
					return vals[i] != 0;
				}
			}
			boolean res = pred.eval(parser, null);
			if (n < CAPACITY) {
				keys[n] = key;
				vals[n] = (byte) (res ? 1 : 0);
				count = n + 1;
			}
			return res;
		}

		@Override
		public boolean test(Recognizer<?, ?> parser, SemanticContext.Predicate pred) {
			return eval(parser, pred);
		}
	}

	private static final class ThreadScratch {
		static final int DIRTY_EC = 1;
		static final int DIRTY_RC = 1 << 1;
		static final int DIRTY_CTX = 1 << 2;
		static final int DIRTY_OPT = 1 << 3;
		static final int DIRTY_CD = 1 << 4;
		static final int DIRTY_START = 1 << 5;
		static final int DIRTY_PREC = 1 << 6;
		static final int DIRTY_PREC_ALT1 = 1 << 7;
		static final int DIRTY_PRED_MEMO = 1 << 8;
		static final int DIRTY_START_RET = 1 << 9;
		static final int DIRTY_LL = 1 << 10;

		final SoftReference<ThreadScratch> selfRef = new SoftReference<>(this);
		int dirtyMask;
		@Nullable EpsilonClosure epsilonClosure;
		@Nullable ReachComputation reachComputation;
		@Nullable PredictionContextCache contextCache;
		@Nullable ContextIdentityMap optimizeVisited;
		@Nullable ConflictDetector conflictDetector;
		@Nullable RetainedConfigSet startConfigs;
		@Nullable RetainedConfigSet precedenceConfigs;
		@Nullable ClearableIntObjectHashMap<PredictionContext> precedenceAlt1;
		@Nullable PurePredicateMemo predMemoRoot;
		@Nullable PurePredicateMemo activePredMemo;
		@Nullable int[] startReturnStates;
		@Nullable ATNConfigSet llBufA;
		@Nullable ATNConfigSet llBufB;
		@Nullable ATNConfigSet llBufInter;
		boolean llBuffersInUse;

		@NotNull
		EpsilonClosure epsilonClosure(@NotNull ParserATNSimulator sim) {
			dirtyMask |= DIRTY_EC;
			EpsilonClosure ec = epsilonClosure;
			if (ec == null) {
				ec = new EpsilonClosure(sim);
				epsilonClosure = ec;
			}
			else {
				ec.rebind(sim);
			}
			return ec;
		}

		@NotNull
		ReachComputation reachComputation(@NotNull ParserATNSimulator sim) {
			dirtyMask |= DIRTY_RC;
			ReachComputation rc = reachComputation;
			if (rc == null) {
				rc = new ReachComputation(sim);
				reachComputation = rc;
			}
			else {
				rc.rebind(sim);
			}
			return rc;
		}

		@NotNull
		PredictionContextCache contextCache() {
			dirtyMask |= DIRTY_CTX;
			PredictionContextCache c = contextCache;
			if (c == null) {
				c = new PredictionContextCache();
				contextCache = c;
			}
			return c;
		}

		@NotNull
		ConflictDetector conflictDetector() {
			dirtyMask |= DIRTY_CD;
			ConflictDetector cd = conflictDetector;
			if (cd == null) {
				cd = new ConflictDetector();
				conflictDetector = cd;
			}
			return cd;
		}

		@NotNull
		PurePredicateMemo pushPredMemoFrame(int startIndex) {
			dirtyMask |= DIRTY_PRED_MEMO;
			PurePredicateMemo cur = activePredMemo;
			PurePredicateMemo frame;
			if (cur == null) {
				frame = predMemoRoot;
				if (frame == null) {
					frame = new PurePredicateMemo();
					predMemoRoot = frame;
				}
				frame.parent = null;
			}
			else {
				frame = cur.child;
				if (frame == null) {
					frame = new PurePredicateMemo();
					cur.child = frame;
				}
				frame.parent = cur;
			}
			frame.resetForFrame(startIndex);
			activePredMemo = frame;
			return frame;
		}

		void popPredMemoFrame(@NotNull PurePredicateMemo frame) {
			PurePredicateMemo parent = frame.parent;
			frame.clear();
			frame.parent = null;
			activePredMemo = parent;
		}

		@Nullable
		PurePredicateMemo currentPredMemo(int startIndex) {
			PurePredicateMemo cur = activePredMemo;
			return (cur != null && cur.startIndex == startIndex) ? cur : null;
		}

		void clearAndTrim() {
			final int mask = dirtyMask;
			if (mask == 0) {
				return;
			}
			dirtyMask = 0;
			if ((mask & DIRTY_EC) != 0 && epsilonClosure != null) {
				epsilonClosure.unbind();
				if (epsilonClosure.isOversized(MAX_POOLED_SCRATCH_CAPACITY)) {
					epsilonClosure = null;
				}
			}
			if ((mask & DIRTY_RC) != 0 && reachComputation != null) {
				reachComputation.unbind();
			}
			if ((mask & DIRTY_CTX) != 0 && contextCache != null) {
				contextCache.clear();
				if (contextCache.isOversized(MAX_POOLED_CONTEXT_CACHE_CAPACITY)) {
					contextCache = null;
				}
			}
			if ((mask & DIRTY_OPT) != 0 && optimizeVisited != null) {
				if (optimizeVisited.capacity() > MAX_POOLED_SCRATCH_CAPACITY) {
					optimizeVisited = null;
				}
				else {
					optimizeVisited.clear();
				}
			}
			if ((mask & DIRTY_CD) != 0 && conflictDetector != null && conflictDetector.isOversized()) {
				conflictDetector = null;
			}
			if ((mask & DIRTY_START) != 0 && startConfigs != null) {
				startConfigs.release();
			}
			if ((mask & DIRTY_PREC) != 0 && precedenceConfigs != null) {
				precedenceConfigs.release();
			}
			if ((mask & DIRTY_PREC_ALT1) != 0 && precedenceAlt1 != null) {
				precedenceAlt1.clear();
			}
			if ((mask & DIRTY_PRED_MEMO) != 0) {
				if (predMemoRoot != null) {
					predMemoRoot.clear();
					predMemoRoot.parent = null;
					predMemoRoot.child = null;
				}
				activePredMemo = null;
			}
			if ((mask & DIRTY_START_RET) != 0 && startReturnStates != null && startReturnStates.length > MAX_POOLED_SCRATCH_CAPACITY) {
				startReturnStates = null;
			}
			if ((mask & DIRTY_LL) != 0) {
				if (llBufA != null) {
					llBufA.clear();
					if (llBufA.isOversized(MAX_POOLED_SCRATCH_CAPACITY)) {
						llBufA = null;
					}
				}
				if (llBufB != null) {
					llBufB.clear();
					if (llBufB.isOversized(MAX_POOLED_SCRATCH_CAPACITY)) {
						llBufB = null;
					}
				}
				if (llBufInter != null) {
					llBufInter.clear();
					if (llBufInter.isOversized(MAX_POOLED_SCRATCH_CAPACITY)) {
						llBufInter = null;
					}
				}
				llBuffersInUse = false;
			}
		}
	}

	/**
	 * Lazily allocated holder for all cold-path / ATN-simulation scratch
	 * buffers. Kept as a single reference so warm-DFA simulator instances stay
	 * 40 bytes smaller with zero cold-path object allocations.
	 */
	@Nullable
	private SimulatorScratch scratch;

	private static final class SimulatorScratch {
		@Nullable EpsilonClosure epsilonClosure;
		@Nullable ReachComputation reachComputation;
		@Nullable PredictionContextCache retainedContextCache;
		@Nullable ContextIdentityMap retainedOptimizeVisited;
		@Nullable ConflictDetector conflictDetector;
		@Nullable int[] startReturnStates;
		@Nullable RetainedConfigSet retainedStartConfigs;
		@Nullable RetainedConfigSet retainedStartIntermediate;
		@Nullable RetainedConfigSet retainedPrecedenceConfigs;
		@Nullable RetainedConfigSet retainedContextConfigs;
		@Nullable ClearableIntObjectHashMap<PredictionContext> retainedPrecedenceAlt1;
		@Nullable ATNConfigSet llBufA;
		@Nullable ATNConfigSet llBufB;
		@Nullable ATNConfigSet llBufInter;
		boolean llBuffersInUse;
		@Nullable ThreadScratch activePool;
	}

	/** Testing only! */
	public ParserATNSimulator(@NotNull ATN atn) {
		this(null, atn);
	}

	public ParserATNSimulator(@Nullable Parser parser, @NotNull ATN atn) {
		super(atn);
		this.parser = parser;
	}

	@NotNull
	private SimulatorScratch scratch() {
		SimulatorScratch sc = scratch;
		if (sc == null) {
			sc = new SimulatorScratch();
			scratch = sc;
		}
		return sc;
	}

	private boolean enterPoolSession() {
		if (!isBaseSimulator) {
			return false;
		}
		SimulatorScratch sc = scratch();
		if (sc.activePool != null) {
			return false;
		}
		SoftReference<ThreadScratch> ref = THREAD_SCRATCH.get();
		ThreadScratch ts = ref != null ? ref.get() : null;
		if (ts != null) {
			THREAD_SCRATCH.set(null);
		}
		else {
			ts = new ThreadScratch();
		}
		sc.activePool = ts;
		return true;
	}

	private void exitPoolSession(boolean owned) {
		if (!owned) {
			return;
		}
		SimulatorScratch sc = scratch;
		if (sc != null) {
			ThreadScratch ts = sc.activePool;
			if (ts != null) {
				sc.activePool = null;
				ts.clearAndTrim();
				THREAD_SCRATCH.set(ts.selfRef);
			}
		}
	}

	/**
	 * Current DFA under construction during prediction, if any. Package-private
	 * for {@link EpsilonClosure} precedence-filter suppression.
	 */
	@Nullable
	final DFA getDfaForClosure() {
		return dfa;
	}

	/**
	 * Package-private access to the epsilon-closure engine (same-package tests
	 * and {@link ReachComputation}). Prefers the active {@link ThreadScratch}
	 * pooled instance so per-file simulators avoid redundant scratch allocation.
	 */
	@NotNull
	final EpsilonClosure epsilonClosure() {
		SimulatorScratch sc = scratch();
		if (sc.activePool != null) {
			return sc.activePool.epsilonClosure(this);
		}
		EpsilonClosure ec = sc.epsilonClosure;
		if (ec == null) {
			ec = new EpsilonClosure(this);
			sc.epsilonClosure = ec;
		}
		return ec;
	}

	@NotNull
	private ReachComputation reachComputation() {
		SimulatorScratch sc = scratch();
		if (sc.activePool != null) {
			return sc.activePool.reachComputation(this);
		}
		ReachComputation rc = sc.reachComputation;
		if (rc == null) {
			rc = new ReachComputation(this);
			sc.reachComputation = rc;
		}
		return rc;
	}

	@NotNull
	private ConflictDetector conflictDetector() {
		SimulatorScratch sc = scratch();
		if (sc.activePool != null) {
			return sc.activePool.conflictDetector();
		}
		ConflictDetector cd = sc.conflictDetector;
		if (cd == null) {
			cd = new ConflictDetector();
			sc.conflictDetector = cd;
		}
		return cd;
	}

	@NotNull
	public final PredictionMode getPredictionMode() {
		return predictionMode;
	}

	public final void setPredictionMode(@NotNull PredictionMode predictionMode) {
		this.predictionMode = predictionMode;
	}

	@NotNull
	ContextIdentityMap borrowOptimizeVisited() {
		SimulatorScratch sc = scratch;
		if (sc != null) {
			ThreadScratch pool = sc.activePool;
			if (pool != null) {
				ContextIdentityMap pm = pool.optimizeVisited;
				if (pm != null) {
					pool.optimizeVisited = null;
					return pm;
				}
			}
			ContextIdentityMap m = sc.retainedOptimizeVisited;
			if (m != null) {
				sc.retainedOptimizeVisited = null;
				return m;
			}
		}
		return new ContextIdentityMap(16);
	}

	void returnOptimizeVisited(@NotNull ContextIdentityMap m) {
		if (m.capacity() <= MAX_POOLED_SCRATCH_CAPACITY) {
			m.clear();
			SimulatorScratch sc = scratch();
			ThreadScratch pool = sc.activePool;
			if (pool != null && pool.optimizeVisited == null) {
				pool.optimizeVisited = m;
				pool.dirtyMask |= ThreadScratch.DIRTY_OPT;
			}
			else {
				sc.retainedOptimizeVisited = m;
			}
		}
	}

	@Override
	public void reset() {
		SimulatorScratch sc = scratch;
		if (sc != null) {
			if (sc.retainedContextCache != null) {
				sc.retainedContextCache.clear();
			}
			sc.retainedOptimizeVisited = null;
		}
	}

	public int adaptivePredict(@NotNull TokenStream input, int decision,
							   @Nullable ParserRuleContext outerContext)
	{
		if (isBaseSimulator && optimize_ll1 && always_try_local_context && !force_global_context && !debug && !dfa_debug) {
			ATN.Ll1Table table = atn.ll1Table;
			if (table != null) {
				int la = input.LA(1);
				int stride = table.stride;
				if (decision >= 0 && decision < table.decisionCount && la >= 0 && la < stride) {
					byte[] dense = table.dense;
					int idx = decision * stride + la;
					if (idx < dense.length) {
						byte b = dense[idx];
						if (b > 0) {
							return b;
						}
						if (b < 0) {
							return resolveNegativeLl1Dense(b, input, decision, outerContext);
						}
					}
				}
				return adaptivePredictAfterLl1(input, decision, outerContext, la);
			}
		}
		return adaptivePredict(input, decision, outerContext, false);
	}

	/** Outlined handler for unsigned dense LL(1) entries {@code 128..254} and {@link ATN#LL1_NO_VIABLE_ALT}. */
	private int resolveNegativeLl1Dense(byte b, @NotNull TokenStream input, int decision, @Nullable ParserRuleContext outerContext) {
		int alt = b & 0xFF;
		return alt <= ATN.MAX_LL1_DENSE_ALT ? alt : throwStaticNoViableAlt(input, decision, outerContext);
	}

	/** Outlined O(1) error path for Vermillion {@link ATN#LL1_NO_VIABLE_ALT} negative certificates. */
	private int throwStaticNoViableAlt(@NotNull TokenStream input, int decision, @Nullable ParserRuleContext outerContext) {
		int idx = input.index();
		DFAState s0 = (decision >= 0 && decision < atn.decisionToDFA.length) ? atn.decisionToDFA[decision].s0.get() : null;
		ATNConfigSet deadConfigs = s0 != null ? s0.configs : ATNConfigSet.EMPTY_READONLY;
		ParserRuleContext ctx = outerContext != null ? outerContext : ParserRuleContext.emptyContext();
		if (isBaseSimulator) {
			IntervalSet expected = computeStaticRejectExpectedTokens(decision);
			throw new NoViableAltException(parser, input, input.get(idx), input.LT(1), deadConfigs, ctx, expected);
		}
		throw noViableAlt(input, ctx, deadConfigs, idx);
	}

	@NotNull
	private IntervalSet computeStaticRejectExpectedTokens(int decision) {
		ATNStaticSummary summary = atn.staticSummary;
		if (summary == null || decision < 0 || decision >= atn.decisionToState.size()) {
			return IntervalSet.EMPTY_SET;
		}
		DecisionState ds = atn.decisionToState.get(decision);
		return ds != null ? summary.getStateNextTokens(ds.stateNumber) : IntervalSet.EMPTY_SET;
	}

	/**
	 * Fast single-token LL(1) table probe for generated parsers ({@link Parser}).
	 * Returns a non-zero predicted alternative when the base simulator has LL(1)
	 * prediction enabled and {@code ATN.ll1Table} already holds a proven
	 * alternative for {@code (decision, input.LA(1))}, or {@code 0} on miss,
	 * static reject certificate ({@code ATN.LL1_NO_VIABLE_ALT}), or whenever
	 * subclass overrides, debug tracing, or forced full-context require
	 * {@link #adaptivePredict}.
	 *
	 * @since 4.13.2.20
	 */
	public final int tryFastLl1(@NotNull TokenStream input, int decision) {
		if (!isBaseSimulator || !optimize_ll1 || !always_try_local_context || force_global_context || debug || dfa_debug) {
			return 0;
		}
		ATN.Ll1Table table = atn.ll1Table;
		if (table != null) {
			int la = input.LA(1);
			int stride = table.stride;
			if (decision >= 0 && decision < table.decisionCount && la >= 0 && la < stride) {
				byte[] dense = table.dense;
				int idx = decision * stride + la;
				if (idx < dense.length) {
					byte b = dense[idx];
					if (b > 0) {
						return b;
					}
					if (b < 0 && b != (byte) ATN.LL1_NO_VIABLE_ALT) {
						return b & 0xFF;
					}
				}
			}
		}
		return 0;
	}

	/**
	 * Zero-allocation LL(1) and warm SLL DFA probe for deferred rule-context
	 * prediction ({@link Parser#_syncPredictDeferred}). Never builds DFA states,
	 * never evaluates context-dependent semantic predicates, never invokes error
	 * listeners, never throws {@link NoViableAltException}, and never mutates
	 * the token stream cursor. Returns a positive alternative only when the
	 * cached LL(1) table, warm unpredicated SLL DFA, or warm SLL DFA carrying
	 * exclusively context-independent semantic predicates (whose
	 * {@link SemanticContext.Predicate#isCtxDependent} is {@code false}) proves
	 * the exact ALL(*) outcome; returns {@code 0} on any cold miss, static
	 * reject certificate, conflict requiring full context, context-dependent or
	 * failing/ambiguous predicate, error, or debug/subclass override so the
	 * caller allocates the authentic rule context before invoking
	 * {@link #adaptivePredict}.
	 *
	 * @since 4.13.2.20
	 */
	public final int tryFastSll(@NotNull TokenStream input, int decision) {
		if (!isBaseSimulator || !always_try_local_context || force_global_context
			|| debug || dfa_debug || predictionMode == PredictionMode.LL_EXACT_AMBIG_DETECTION) {
			return 0;
		}
		final int la = input.LA(1);
		if (optimize_ll1) {
			ATN.Ll1Table table = atn.ll1Table;
			if (table != null) {
				int stride = table.stride;
				if (decision >= 0 && decision < table.decisionCount && la >= 0 && la < stride) {
					byte[] dense = table.dense;
					int idx = decision * stride + la;
					if (idx < dense.length) {
						byte b = dense[idx];
						if (b > 0) {
							return b;
						}
						if (b < 0 && b != (byte) ATN.LL1_NO_VIABLE_ALT) {
							return b & 0xFF;
						}
					}
				}
			}
		}
		DFA dfa = atn.decisionToDFA[decision];
		if (dfa.isPrecedenceDfa() || (optimize_ll1 && atn.ll1Overflow != null)) {
			return tryFastSllWithOverflowOrPrec(input, decision, dfa, la);
		}
		DFAState s0 = dfa.s0.get();
		if (s0 == null) {
			return 0;
		}
		return walkFastSllFromStart(input, dfa, s0, la);
	}

	private int tryFastSllWithOverflowOrPrec(@NotNull TokenStream input, int decision, @NotNull DFA dfa, int la) {
		final boolean precedence = dfa.isPrecedenceDfa();
		int prec = Integer.MIN_VALUE;
		if (optimize_ll1) {
			if (!precedence) {
				if (la >= 0 && la <= atn.maxTokenType) {
					int ll1Alt = atn.getLl1Overflow(decision, la);
					if (ll1Alt != ATN.INVALID_ALT_NUMBER) {
						return ll1Alt;
					}
				}
			}
			else if (parser != null && la >= 0) {
				prec = parser.getPrecedence();
				if (prec >= 0) {
					int precAlt = atn.cachedPrecedenceAlt(decision, prec, la);
					if (precAlt != ATN.INVALID_ALT_NUMBER) {
						return precAlt;
					}
				}
			}
		}
		DFAState s0 = precedence ? getWarmPrecedenceStartState(dfa, prec) : dfa.s0.get();
		if (s0 == null) {
			return 0;
		}
		return walkFastSllFromStart(input, dfa, s0, la);
	}

	private int walkFastSllFromStart(@NotNull TokenStream input, @NotNull DFA dfa, @NotNull DFAState s0, int la) {
		final boolean ctxSensitive = predictionMode != PredictionMode.SLL && !dfa.isSllDecision();
		if (s0.isAcceptState()) {
			return acceptFastSll(s0, ctxSensitive);
		}
		DFAState target = s0.getTarget(la);
		if (target == null || target == ERROR) {
			return 0;
		}
		if (target.isAcceptState()) {
			return acceptFastSll(target, ctxSensitive);
		}
		if (input.getClass() != CommonTokenStream.class) {
			return 0;
		}
		return walkFastSllMultiToken((CommonTokenStream) input, target, la, ctxSensitive);
	}

	private int acceptFastSll(@NotNull DFAState s, boolean ctxSensitive) {
		DFAState.PredPrediction[] preds = s.predicates;
		if (preds == null) {
			int fastAlt = s.getUnconflictedPrediction();
			if (fastAlt > 0) {
				return fastAlt;
			}
			return ctxSensitive ? 0 : s.getPrediction();
		}
		if (parser == null) {
			return 0;
		}
		PredDecisionTree tree = s.getPredTree();
		if (tree != null) {
			int res = tree.eval(parser, ParserRuleContext.emptyContext(), ctxSensitive);
			return res > 0 ? res : 0;
		}
		for (int i = 0; i < preds.length; i++) {
			if (!isContextIndependent(preds[i].pred)) {
				return 0;
			}
		}
		int res = evalPredicatesFast(preds, null, ParserRuleContext.emptyContext(), ctxSensitive, null);
		return res > 0 ? res : 0;
	}

	private static boolean isContextIndependent(@NotNull SemanticContext sc) {
		if (sc == SemanticContext.NONE || sc instanceof SemanticContext.PrecedencePredicate) {
			return true;
		}
		if (sc instanceof SemanticContext.Predicate) {
			return !((SemanticContext.Predicate) sc).isCtxDependent;
		}
		if (sc instanceof SemanticContext.AND) {
			SemanticContext[] ops = ((SemanticContext.AND) sc).opnds;
			for (int i = 0; i < ops.length; i++) {
				if (!isContextIndependent(ops[i])) {
					return false;
				}
			}
			return true;
		}
		if (sc instanceof SemanticContext.OR) {
			SemanticContext[] ops = ((SemanticContext.OR) sc).opnds;
			for (int i = 0; i < ops.length; i++) {
				if (!isContextIndependent(ops[i])) {
					return false;
				}
			}
			return true;
		}
		if (sc instanceof SemanticContext.Operator) {
			for (SemanticContext op : ((SemanticContext.Operator) sc).getOperands()) {
				if (!isContextIndependent(op)) {
					return false;
				}
			}
			return true;
		}
		return false;
	}

	private int walkFastSllMultiToken(@NotNull CommonTokenStream cts,
									  @NotNull DFAState s,
									  int t,
									  boolean ctxSensitive)
	{
		int bufIdx = cts.index();
		boolean sawEof = false;
		while (true) {
			if (t != IntStream.EOF) {
				Token tok = cts.nextOnChannel(bufIdx);
				int nextIdx;
				if (tok.getClass() != CommonToken.class
					|| (nextIdx = tok.getTokenIndex()) <= bufIdx
					|| (nextIdx != bufIdx + 1 && !matchesBufferSlot(cts, tok, nextIdx))) {
					return 0;
				}
				bufIdx = nextIdx;
				t = tok.getType();
			}
			else if (sawEof) {
				return 0;
			}
			else {
				sawEof = true;
			}
			DFAState target = s.getTarget(t);
			if (target == null || target == ERROR) {
				return 0;
			}
			s = target;
			if (s.isAcceptState()) {
				return acceptFastSll(s, ctxSensitive);
			}
		}
	}

	/**
	 * Continuation of 3-arg {@link #adaptivePredict} after {@link ATN#ll1Table}
	 * missed, reusing the already-fetched {@code la} without a second
	 * {@link TokenStream#LA(int)} call or dense table probe.
	 */
	private int adaptivePredictAfterLl1(@NotNull TokenStream input,
										int decision,
										@Nullable ParserRuleContext outerContext,
										int la)
	{
		DFA dfa = atn.decisionToDFA[decision];
		final boolean precedence = dfa.isPrecedenceDfa();
		int prec = Integer.MIN_VALUE;
		if (!precedence) {
			if (atn.ll1Overflow != null && la >= 0 && la <= atn.maxTokenType) {
				int ll1Alt = atn.getLl1Overflow(decision, la);
				if (ll1Alt != ATN.INVALID_ALT_NUMBER) {
					return ll1Alt;
				}
			}
		}
		else if (parser != null && la >= 0) {
			prec = parser.getPrecedence();
			if (prec >= 0) {
				int precAlt = atn.cachedPrecedenceAlt(decision, prec, la);
				if (precAlt != ATN.INVALID_ALT_NUMBER) {
					return precAlt;
				}
			}
		}

		final boolean ctxSensitive = predictionMode != PredictionMode.SLL && outerContext != null && !dfa.isSllDecision();
		if (userWantsCtxSensitive != ctxSensitive) {
			userWantsCtxSensitive = ctxSensitive;
		}

		DFAState warmS0 = precedence ? getWarmPrecedenceStartState(dfa, prec) : dfa.s0.get();
		if (warmS0 != null) {
			if (outerContext == null) {
				outerContext = ParserRuleContext.emptyContext();
			}
			return execDFASllWarm(dfa, input, outerContext, warmS0, la, ctxSensitive);
		}

		return adaptivePredictSlow(dfa, input, outerContext, false, precedence, false);
	}

	public int adaptivePredict(@NotNull TokenStream input,
							   int decision,
							   @Nullable ParserRuleContext outerContext,
							   boolean useContext)
	{
		return adaptivePredictInternal(input, decision, outerContext, useContext, false);
	}

	private int adaptivePredictInternal(@NotNull TokenStream input,
										int decision,
										@Nullable ParserRuleContext outerContext,
										boolean useContext,
										boolean inheritMemoFrame)
	{
		DFA dfa = atn.decisionToDFA[decision];
		final boolean precedence = dfa.isPrecedenceDfa();
		if (force_global_context) {
			useContext = true;
		}
		else if (!always_try_local_context) {
			useContext |= dfa.isContextSensitive();
		}

		int la = Integer.MIN_VALUE;
		int prec = Integer.MIN_VALUE;
		if (optimize_ll1 && !useContext && !debug && !dfa_debug) {
			if (!precedence) {
				la = input.LA(1);
				int ll1Alt = tryLL1Prediction(la, decision);
				if (ll1Alt != ATN.INVALID_ALT_NUMBER) {
					return ll1Alt <= ATN.MAX_LL1_DENSE_ALT ? ll1Alt : throwStaticNoViableAlt(input, decision, outerContext);
				}
			}
			else if (parser != null) {
				la = input.LA(1);
				if (la >= 0) {
					prec = parser.getPrecedence();
					int ll1Alt = tryPrecedenceLL1Prediction(la, decision, prec);
					if (ll1Alt != ATN.INVALID_ALT_NUMBER) {
						return ll1Alt;
					}
				}
			}
		}

		final boolean ctxSensitive = useContext || (predictionMode != PredictionMode.SLL && outerContext != null && !dfa.isSllDecision());
		if (userWantsCtxSensitive != ctxSensitive) {
			userWantsCtxSensitive = ctxSensitive;
		}

		if (!useContext && isBaseSimulator && !debug && !dfa_debug) {
			DFAState warmS0 = precedence ? getWarmPrecedenceStartState(dfa, prec) : dfa.s0.get();
			if (warmS0 != null) {
				if (outerContext == null) {
					outerContext = ParserRuleContext.emptyContext();
				}
				if (la == Integer.MIN_VALUE) {
					la = input.LA(1);
				}
				return execDFASllWarm(dfa, input, outerContext, warmS0, la, ctxSensitive);
			}
		}

		return adaptivePredictSlow(dfa, input, outerContext, useContext, precedence, inheritMemoFrame);
	}

	private int tryPrecedenceLL1Prediction(int la, int decision, int prec) {
		int ll1Alt = tryLL1Prediction(la, decision);
		if (ll1Alt != ATN.INVALID_ALT_NUMBER && ll1Alt <= ATN.MAX_LL1_DENSE_ALT) {
			return ll1Alt;
		}
		return prec >= 0 ? atn.cachedPrecedenceAlt(decision, prec, la) : ATN.INVALID_ALT_NUMBER;
	}

	@Nullable
	private DFAState getWarmPrecedenceStartState(@NotNull DFA dfa, int prec) {
		if (parser == null) {
			return null;
		}
		return dfa.getPrecedenceStartState(prec != Integer.MIN_VALUE ? prec : parser.getPrecedence(), false);
	}

	/**
	 * Cold/full-context prediction path outlined from {@link #adaptivePredict}
	 * so the hot LL(1) and warm SLL dispatch stays compact ({@code <= 325 B},
	 * zero {@code try/finally}) for HotSpot C2 inlining.
	 */
	private int adaptivePredictSlow(@NotNull DFA dfa,
									@NotNull TokenStream input,
									@Nullable ParserRuleContext outerContext,
									boolean useContext,
									boolean precedence,
									boolean inheritMemoFrame)
	{
		final DFA prevDfa = this.dfa;
		this.dfa = dfa;
		if (outerContext == null) {
			outerContext = ParserRuleContext.emptyContext();
		}

		final boolean poolOwned = enterPoolSession();
		final int m = input.mark();
		final int index = input.index();
		final PurePredicateMemo pushedMemo = (!inheritMemoFrame && isBaseSimulator && !debug && !dfa_debug && parser != null)
			? pushPredMemoFrame(index)
			: null;
		try {
			if (useContext && !enable_global_context_dfa && isBaseSimulator
				&& !debug && !dfa_debug && !snapshotStartState()) {
				boolean hasExistingFullS0 = precedence
					? (parser != null && dfa.getPrecedenceStartState(parser.getPrecedence(), true) != null)
					: (dfa.s0full.get() != null);
				if (!hasExistingFullS0) {
					int alt = execTransientFullContextLL(dfa, input, index, outerContext, precedence);
					publishStaticLl1Seeds();
					return alt;
				}
			}

			final boolean dfaEmpty = precedence
				? dfa.isEmpty()
				: (dfa.s0.get() == null && dfa.s0full.get() == null);

			SimulatorState state = null;
			DFAState warmS0 = null;
			if (!dfaEmpty) {
				if (!useContext && isBaseSimulator && !snapshotStartState()) {
					warmS0 = precedence
						? (parser != null ? dfa.getPrecedenceStartState(parser.getPrecedence(), false) : null)
						: dfa.s0.get();
				}
				else {
					state = getStartState(dfa, input, outerContext, useContext);
				}
			}

			if (warmS0 == null && state == null) {
				state = computeStartState(dfa, outerContext, useContext);
			}

			int alt = warmS0 != null
				? execDFA(dfa, input, index, outerContext, warmS0, useContext, outerContext)
				: execDFA(dfa, input, index, state);
			publishStaticLl1Seeds();
			return alt;
		}
		finally {
			if (pushedMemo != null) {
				popPredMemoFrame(pushedMemo);
			}
			this.dfa = prevDfa;
			exitPoolSession(poolOwned);
			if (input.index() != index) {
				input.seek(index);
			}
			input.release(m);
		}
	}

	/**
	 * Merges the static LL(1) seeds into a fresh {@link ATN.Ll1Table} snapshot
	 * after the first slow-path prediction of a {@link ATN#clearDFA()} cycle,
	 * under the same conditions that let {@link #adaptivePredict} consult the
	 * LL(1) table. One slow prediction publishes the whole static template
	 * globally and does not preserve each decision's first DFA edge.
	 */
	private void publishStaticLl1Seeds() {
		if (!atn.staticLl1Seeded && optimize_ll1 && !force_global_context
			&& predictionMode != PredictionMode.LL_EXACT_AMBIG_DETECTION && !debug && !dfa_debug) {
			atn.ensureStaticLl1Seeded();
		}
	}

	/**
	 * Single-token LL(1) cache probe against the dense {@link ATN#ll1Table}
	 * snapshot (one volatile load, no hash, no boxing), falling back to
	 * {@link ATN#ll1Overflow} only when the dense table is absent or out of range.
	 *
	 * @return predicted alternative ({@code 1..254}), {@link ATN#LL1_NO_VIABLE_ALT}
	 * ({@code 255}) for a proven static reject, or {@link ATN#INVALID_ALT_NUMBER}
	 * ({@code 0}) on miss
	 */
	private int tryLL1Prediction(int ll_1, int decision) {
		if (ll_1 < 0 || ll_1 > atn.maxTokenType) {
			return ATN.INVALID_ALT_NUMBER;
		}
		ATN.Ll1Table table = atn.ll1Table;
		if (table != null) {
			int stride = table.stride;
			if (decision >= 0 && decision < table.decisionCount && ll_1 < stride) {
				byte[] dense = table.dense;
				int idx = decision * stride + ll_1;
				if (idx < dense.length) {
					return dense[idx] & 0xFF;
				}
			}
		}
		return atn.getLl1Overflow(decision, ll_1);
	}

	/**
	 * Cursorless warm SLL DFA walk for the base {@link ParserATNSimulator}.
	 * Handles both 1-token and multi-token warm SLL hits in a single C2 root
	 * without {@code mark}/{@code consume}/{@code seek}/{@code release},
	 * {@code try/finally}, or {@code this.dfa} write barriers, reading
	 * multi-token lookahead via {@link CommonTokenStream#nextOnChannel(int)}
	 * so {@code cachedLTMinus1} stays intact. Intentionally stays just above
	 * HotSpot C2's {@code FreqInlineSize} (325 bytes) so it compiles as its
	 * own C2 root with full inline budget for {@link DFAState#getTarget} and
	 * {@link CommonTokenStream#nextOnChannel}, while all cold paths
	 * ({@link #execDFASllWarmSlow} and {@link #completeAccept}) stay strictly
	 * out-of-line ({@code > 325 B}).
	 */
	private int execDFASllWarm(@NotNull DFA dfa,
							   @NotNull TokenStream input,
							   @NotNull ParserRuleContext outerContext,
							   @NotNull DFAState s0,
							   int t,
							   boolean ctxSensitive)
	{
		if (s0.isAcceptState()) {
			int fastAlt = s0.getUnconflictedPrediction();
			if (fastAlt > 0 && s0.predicates == null) {
				return fastAlt;
			}
			return execDFASllWarmSlow(dfa, input, outerContext, s0, s0, -1, -1, ctxSensitive, 0);
		}

		DFAState target = s0.getTarget(t);
		if (target != null && target != ERROR) {
			if (target.isAcceptState()) {
				int fastAlt = target.getUnconflictedPrediction();
				if (fastAlt > 0 && target.predicates == null) {
					return fastAlt;
				}
				if (!ctxSensitive && target.predicates == null) {
					return target.getPrediction();
				}
				int idx = input.index();
				return completeAccept(dfa, input, outerContext, outerContext, target, idx, idx, false, ctxSensitive, true);
			}
			if (input.getClass() == CommonTokenStream.class) {
				final CommonTokenStream cts = (CommonTokenStream) input;
				final int startIndex = cts.index();
				int bufIdx = startIndex;
				DFAState s = target;
				ArrayList<DFAState> eofStates = null;
				while (true) {
					if (t != IntStream.EOF) {
						Token tok = cts.nextOnChannel(bufIdx);
						int nextIdx;
						if (tok.getClass() != CommonToken.class
							|| (nextIdx = tok.getTokenIndex()) <= bufIdx
							|| (nextIdx != bufIdx + 1 && !matchesBufferSlot(cts, tok, nextIdx))) {
							return execDFASllWarmSlow(dfa, input, outerContext, s0, null, -1, -1, ctxSensitive, 1);
						}
						bufIdx = nextIdx;
						t = tok.getType();
					}
					else if (repeatedEof(eofStates = eofStates == null ? new ArrayList<DFAState>() : eofStates,
							null, s, outerContext, false)) {
						return execDFASllWarmSlow(dfa, cts, outerContext, s, ERROR, startIndex, bufIdx, ctxSensitive, 2);
					}

					target = s.getTarget(t);
					if (target == null || target == ERROR) {
						return execDFASllWarmSlow(dfa, cts, outerContext, s, target, startIndex, bufIdx, ctxSensitive, 2);
					}
					s = target;
					if (s.isAcceptState()) {
						int fastAlt = s.getUnconflictedPrediction();
						if (fastAlt > 0 && s.predicates == null) {
							return fastAlt;
						}
						if (!ctxSensitive && s.predicates == null) {
							return s.getPrediction();
						}
						return completeAccept(dfa, cts, outerContext, outerContext, s, startIndex, bufIdx, false, ctxSensitive, true);
					}
				}
			}
			return execDFASllWarmSlow(dfa, input, outerContext, s0, null, -1, -1, ctxSensitive, 1);
		}

		if (input.getClass() == CommonTokenStream.class) {
			int startIndex = input.index();
			return execDFASllWarmSlow(dfa, input, outerContext, s0, target, startIndex, startIndex, ctxSensitive, 2);
		}
		return execDFASllWarmSlow(dfa, input, outerContext, s0, null, -1, -1, ctxSensitive, 1);
	}

	private static boolean matchesBufferSlot(@NotNull CommonTokenStream cts, @NotNull Token tok, int nextIdx) {
		return nextIdx < cts.size() && cts.get(nextIdx) == tok;
	}

	/**
	 * Unified out-of-line slow handler for {@link #execDFASllWarm}: handles
	 * {@code s0} accept ({@code kind == 0}), non-{@link CommonTokenStream} /
	 * non-{@link CommonToken} fallback reusing {@link #execDFA} ({@code kind == 1}),
	 * and cold DFA misses / errors / repeated EOF ({@code kind == 2}).
	 * Keeping all three cold paths together keeps this method above HotSpot
	 * C2's {@code FreqInlineSize} (325 bytes) so {@code try/finally} and
	 * {@link SimulatorState} allocation are never inlined into the warm loop.
	 */
	private int execDFASllWarmSlow(@NotNull DFA dfa,
								   @NotNull TokenStream input,
								   @NotNull ParserRuleContext outerContext,
								   @NotNull DFAState s,
								   @Nullable DFAState target,
								   int startIndex,
								   int bufIdx,
								   boolean ctxSensitive,
								   int kind)
	{
		if (kind == 0) {
			if (!ctxSensitive && s.predicates == null) {
				return s.getPrediction();
			}
			int idx = input.index();
			return completeAccept(dfa, input, outerContext, outerContext, s, idx, idx, false, ctxSensitive, true);
		}
		if (kind == 1) {
			final boolean poolOwned = enterPoolSession();
			final int m = input.mark();
			final int idx = input.index();
			final DFA prevDfa = this.dfa;
			this.dfa = dfa;
			final PurePredicateMemo pushedMemo = (isBaseSimulator && !debug && !dfa_debug && parser != null)
				? pushPredMemoFrame(idx)
				: null;
			try {
				return execDFA(dfa, input, idx, outerContext, s, false, outerContext);
			}
			finally {
				if (pushedMemo != null) {
					popPredMemoFrame(pushedMemo);
				}
				this.dfa = prevDfa;
				exitPoolSession(poolOwned);
				if (input.index() != idx) {
					input.seek(idx);
				}
				input.release(m);
			}
		}
		final boolean poolOwned = enterPoolSession();
		final int m = input.mark();
		final DFA prevDfa = this.dfa;
		this.dfa = dfa;
		final PurePredicateMemo pushedMemo = (isBaseSimulator && !debug && !dfa_debug && parser != null)
			? pushPredMemoFrame(startIndex)
			: null;
		try {
			if (bufIdx != startIndex) {
				input.seek(bufIdx);
			}
			SimulatorState simState = new SimulatorState(outerContext, s, false, outerContext);
			if (target == null) {
				return execATN(dfa, input, startIndex, simState);
			}
			return handleNoViableAlt(input, startIndex, simState);
		}
		finally {
			if (pushedMemo != null) {
				popPredMemoFrame(pushedMemo);
			}
			this.dfa = prevDfa;
			exitPoolSession(poolOwned);
			if (input.index() != startIndex) {
				input.seek(startIndex);
			}
			input.release(m);
		}
	}

	/**
	 * Unified accept-state completion shared by {@link #execDFASllWarm} and
	 * {@link #execDFA}. Handles SLL conflict full-context failover, semantic
	 * predicate evaluation (zero-allocation on base simulator when not debugging),
	 * and ambiguity reporting. Intentionally kept above HotSpot C2's
	 * {@code FreqInlineSize} (325 bytes) so cold conflict/predicate IR does not
	 * inline into {@link #execDFASllWarm}.
	 */
	private int completeAccept(@NotNull DFA dfa,
							   @NotNull TokenStream input,
							   @NotNull ParserRuleContext outerContext,
							   @NotNull ParserRuleContext remainingOuterContext,
							   @NotNull DFAState s,
							   int startIndex,
							   int stopIndex,
							   boolean useContext,
							   boolean ctxSensitive,
							   boolean restoreStartOnReturn)
	{
		final boolean fastPreds = isBaseSimulator && !debug && !dfa_debug;
		try {
			if (!useContext && ctxSensitive && s.configs.getConflictInfo() != null
				&& dfa.atnStartState instanceof DecisionState) {
				if ((s.configs.getDipsIntoOuterContext() || !s.configs.isExactConflict())
					&& (!treat_sllk1_conflict_as_ambiguity || stopIndex != startIndex)) {
					DFAState.PredPrediction[] predicates = s.predicates;
					final boolean useFailoverMemo = predicates != null && !reportAmbiguities && fastPreds && parser != null;
					final boolean predPoolOwned = useFailoverMemo && enterPoolSession();
					final PurePredicateMemo pushedMemo = useFailoverMemo ? pushPredMemoFrame(startIndex) : null;
					try {
						BitSet conflictingAlts = null;
						if (predicates != null) {
							if (input.index() != startIndex) {
								input.seek(startIndex);
							}
							if (!reportAmbiguities && fastPreds) {
								int uniqueAlt = evalPredicatesFast(predicates, s.getPredTree(), outerContext, true, pushedMemo);
								if (uniqueAlt > 0) {
									return uniqueAlt;
								}
							}
							else {
								conflictingAlts = evalSemanticContext(predicates, outerContext, true);
								if (conflictingAlts.cardinality() == 1) {
									return conflictingAlts.nextSetBit(0);
								}
							}
							if (input.index() != stopIndex) {
								input.seek(stopIndex);
							}
						}

						if (reportAmbiguities) {
							if (input.index() != stopIndex) {
								input.seek(stopIndex);
							}
							SimulatorState conflictState = new SimulatorState(outerContext, s, useContext, remainingOuterContext);
							reportAttemptingFullContext(dfa, conflictingAlts, conflictState, startIndex, stopIndex);
						}

						if (input.index() != startIndex) {
							input.seek(startIndex);
						}
						if (isBaseSimulator) {
							return adaptivePredictInternal(input, dfa.decision, outerContext, true, pushedMemo != null);
						}
						return adaptivePredict(input, dfa.decision, outerContext, true);
					}
					finally {
						if (pushedMemo != null) {
							popPredMemoFrame(pushedMemo);
						}
						exitPoolSession(predPoolOwned);
					}
				}
			}

			DFAState.PredPrediction[] predicates = s.predicates;
			if (predicates != null) {
				if (input.index() != startIndex) {
					input.seek(startIndex);
				}

				boolean complete = reportAmbiguities && predictionMode == PredictionMode.LL_EXACT_AMBIG_DETECTION;
				if (!complete && fastPreds) {
					PurePredicateMemo memo = useContext ? activePredMemo(startIndex) : null;
					int alt = evalPredicatesFast(predicates, s.getPredTree(), outerContext, false, memo);
					if (alt == ATN.INVALID_ALT_NUMBER) {
						throw noViableAlt(input, outerContext, s.configs, startIndex);
					}
					return alt;
				}

				BitSet alts = evalSemanticContext(predicates, outerContext, complete);
				switch (alts.cardinality()) {
				case 0:
					throw noViableAlt(input, outerContext, s.configs, startIndex);
				case 1:
					return alts.nextSetBit(0);
				default:
					if (input.index() != stopIndex) {
						input.seek(stopIndex);
					}
					reportAmbiguity(dfa, s, startIndex, stopIndex, s.configs.isExactConflict(), alts, s.configs);
					return alts.nextSetBit(0);
				}
			}

			if (dfa_debug) {
				System.out.println("DFA decision " + dfa.decision + " predicts " + s.getPrediction());
			}
			return s.getPrediction();
		}
		finally {
			if (restoreStartOnReturn && input.index() != startIndex) {
				input.seek(startIndex);
			}
		}
	}

	@Nullable
	private PurePredicateMemo pushPredMemoFrame(int startIndex) {
		SimulatorScratch sc = scratch;
		if (sc != null && sc.activePool != null) {
			return sc.activePool.pushPredMemoFrame(startIndex);
		}
		return null;
	}

	private void popPredMemoFrame(@NotNull PurePredicateMemo frame) {
		SimulatorScratch sc = scratch;
		if (sc != null && sc.activePool != null) {
			sc.activePool.popPredMemoFrame(frame);
		}
	}

	@Nullable
	private PurePredicateMemo activePredMemo(int startIndex) {
		SimulatorScratch sc = scratch;
		if (sc != null && sc.activePool != null && parser != null) {
			return sc.activePool.currentPredMemo(startIndex);
		}
		return null;
	}

	/**
	 * Unified zero-allocation predicate evaluator for the base simulator when
	 * {@link #evalSemanticContext(SemanticContext, ParserRuleContext, int)} is
	 * not overridden. Uses a compiled {@link PredDecisionTree} whenever
	 * available (never suppressing the tree for non-allow-listed predicates)
	 * and consults {@code memo} strictly for predicates matching
	 * {@link PredicateAllowListMatcher}'s closed allow-list.
	 */
	private int evalPredicatesFast(@NotNull DFAState.PredPrediction[] predPredictions,
								   @Nullable PredDecisionTree tree,
								   @Nullable ParserRuleContext outerContext,
								   boolean needUnique,
								   @Nullable PurePredicateMemo memo)
	{
		if (tree != null && parser != null) {
			return memo == null
				? tree.eval(parser, outerContext, needUnique)
				: tree.eval(parser, needUnique, memo);
		}
		int matchedAlt = ATN.INVALID_ALT_NUMBER;
		for (int i = 0, n = predPredictions.length; i < n; i++) {
			DFAState.PredPrediction pair = predPredictions[i];
			if (pair.pred == SemanticContext.NONE || evalWithMemo(pair.pred, outerContext, memo)) {
				if (!needUnique) {
					return pair.alt;
				}
				if (matchedAlt == ATN.INVALID_ALT_NUMBER) {
					matchedAlt = pair.alt;
				}
				else if (pair.alt != matchedAlt) {
					return -1;
				}
			}
		}
		return matchedAlt;
	}

	private boolean evalWithMemo(@NotNull SemanticContext sc,
								 @Nullable ParserRuleContext outerContext,
								 @Nullable PurePredicateMemo memo)
	{
		if (memo == null || parser == null) {
			return sc.eval(parser, outerContext);
		}
		if (sc instanceof SemanticContext.Predicate) {
			SemanticContext.Predicate pred = (SemanticContext.Predicate) sc;
			return pred.isCtxDependent ? pred.eval(parser, outerContext) : memo.eval(parser, pred);
		}
		if (sc instanceof SemanticContext.AND) {
			SemanticContext[] ops = ((SemanticContext.AND) sc).opnds;
			for (int i = 0; i < ops.length; i++) {
				if (!evalWithMemo(ops[i], outerContext, memo)) {
					return false;
				}
			}
			return true;
		}
		if (sc instanceof SemanticContext.OR) {
			SemanticContext[] ops = ((SemanticContext.OR) sc).opnds;
			for (int i = 0; i < ops.length; i++) {
				if (evalWithMemo(ops[i], outerContext, memo)) {
					return true;
				}
			}
			return false;
		}
		return sc.eval(parser, outerContext);
	}

	/**
	 * Local- or full-context DFA start, or {@code null} if it is not yet built.
	 * Returns a new {@link SimulatorState} (or {@code null}); never a recycled
	 * instance.
	 */
	protected SimulatorState getStartState(@NotNull DFA dfa,
										@NotNull TokenStream input,
										@NotNull ParserRuleContext outerContext,
										boolean useContext) {

		if (!useContext) {
			if (dfa.isPrecedenceDfa()) {
				// the start state for a precedence DFA depends on the current
				// parser precedence, and is provided by a DFA method.
				DFAState state = dfa.getPrecedenceStartState(parser.getPrecedence(), false);
				if (state == null) {
					return null;
				}

				return new SimulatorState(outerContext, state, false, outerContext);
			}
			else {
				// PERF: Single volatile load — s0 is stable for the warm DFA path.
				DFAState s0State = dfa.s0.get();
				if (s0State == null) {
					return null;
				}

				return new SimulatorState(outerContext, s0State, false, outerContext);
			}
		}

		if (!enable_global_context_dfa) {
			return null;
		}

		ParserRuleContext remainingContext = outerContext;
		assert outerContext != null;
		DFAState s0;
		if (dfa.isPrecedenceDfa()) {
			s0 = dfa.getPrecedenceStartState(parser.getPrecedence(), true);
		}
		else {
			s0 = dfa.s0full.get();
		}

		while (remainingContext != null && s0 != null && s0.isContextSensitive()) {
			remainingContext = skipTailCalls(remainingContext);
			s0 = s0.getContextTarget(getReturnState(remainingContext));
			if (remainingContext.isEmpty()) {
				assert s0 == null || !s0.isContextSensitive();
			}
			else {
				remainingContext = remainingContext.getParent();
			}
		}

		if (s0 == null) {
			return null;
		}

		return new SimulatorState(outerContext, s0, useContext, remainingContext);
	}

	/**
	 * Whether {@link #adaptivePredict} must call {@link #getStartState} so a
	 * subclass can observe the start snapshot. Production returns {@code false}
	 * and inlines the warm SLL DFA start.
	 */
	protected boolean snapshotStartState() {
		return false;
	}

	protected int execDFA(@NotNull DFA dfa,
					   @NotNull TokenStream input, int startIndex,
					   @NotNull SimulatorState state)
    {
		return execDFA(dfa, input, startIndex,
			state.outerContext, state.s0, state.useContext, state.remainingOuterContext);
	}

	/**
	 * DFA walk. Private so the warm SLL path can pass locals without a
	 * {@link SimulatorState} allocation; the protected overload unpacks one.
	 */
	private int execDFA(@NotNull DFA dfa,
						@NotNull TokenStream input, int startIndex,
						@NotNull ParserRuleContext outerContext,
						@NotNull DFAState s0,
						boolean useContext,
						ParserRuleContext remainingOuterContext)
    {
		if ( dfa_debug ) System.out.println("DFA decision "+dfa.decision+
											" exec LA(1)=="+ getLookaheadName(input) +
											", outerContext="+outerContext.toString(parser));
		if ( dfa_debug ) System.out.print(dfa.toString(parser.getVocabulary(), parser.getRuleNames()));
		DFAState s = s0;

		int t = input.LA(1);
		// Non-accept EOF edges do not consume. A repeated state on that walk
		// is a cycle; record it only after LA(1) is EOF so the token hot path
		// stays the existing compare.
		ArrayList<DFAState> eofStates = null;
		ArrayList<ParserRuleContext> eofContexts = null;

		while ( true ) {
			if ( dfa_debug ) System.out.println("DFA state "+s.stateNumber+" LA(1)=="+getLookaheadName(input));
			DFAState prefetched = null;
			if ( useContext ) {
				// One volatile edge load, then the plain context bit. A second
				// getTarget below would repeat that load on every LL state.
				prefetched = s.getTarget(t);
				while ( s.contextSymbolAfterEdge(t) ) {
					DFAState next = null;
					if (remainingOuterContext != null) {
						remainingOuterContext = skipTailCalls(remainingOuterContext);
						next = s.getContextTarget(getReturnState(remainingOuterContext));
					}

					if ( next == null ) {
						// fail over to ATN
						SimulatorState initialState = new SimulatorState(outerContext, s, useContext, remainingOuterContext);
						return execATN(dfa, input, startIndex, initialState);
					}

					assert remainingOuterContext != null;
					remainingOuterContext = remainingOuterContext.getParent();
					s = next;
					prefetched = s.getTarget(t);
				}
			}

			if ( isAcceptState(s, useContext) ) {
				if ( s.predicates!=null ) {
					if ( dfa_debug ) System.out.println("accept "+s);
				}
				else {
					if ( dfa_debug ) System.out.println("accept; predict "+s.getPrediction() +" in state "+s.stateNumber);
				}

				// keep going unless we're at EOF or state only has one alt number
				// mentioned in configs; check if something else could match
				// TODO: don't we always stop? only lexer would keep going
				// TODO: v3 dfa don't do this.
				break;
			}

			// t is not updated if one of these states is reached
			assert !isAcceptState(s, useContext);

			// if no edge, pop over to ATN interpreter, update DFA and return.
			// Full context already loaded the edge. Call the protected hook
			// only when a subclass overrides it, so the base LL walk does not
			// load the map again.
			DFAState target;
			if (!useContext) {
				target = getExistingTargetState(s, t);
			}
			else if (!isBaseSimulator) {
				target = getExistingTargetState(s, t);
			}
			else {
				target = prefetched;
			}
			if ( target == null ) {
				if ( dfa_debug && t>=0 ) System.out.println("no edge for "+parser.getVocabulary().getDisplayName(t));
				int alt;
				if ( dfa_debug ) {
					Interval interval = Interval.of(startIndex, parser.getInputStream().index());
					System.out.println("ATN exec upon "+
									   parser.getInputStream().getText(interval) +
									   " at DFA state "+s.stateNumber);
				}

				SimulatorState initialState = new SimulatorState(outerContext, s, useContext, remainingOuterContext);
				alt = execATN(dfa, input, startIndex, initialState);
				if ( dfa_debug ) {
					System.out.println("back from DFA update, alt="+alt+", dfa=\n"+dfa.toString(parser.getVocabulary(), parser.getRuleNames()));
					//dump(dfa);
				}
				// action already executed
				if ( dfa_debug ) System.out.println("DFA decision "+dfa.decision+
													" predicts "+alt);
				return alt; // we've updated DFA, exec'd action, and have our deepest answer
			}
			else if ( target == ERROR ) {
				SimulatorState errorState = new SimulatorState(outerContext, s, useContext, remainingOuterContext);
				return handleNoViableAlt(input, startIndex, errorState);
			}
			s = target;
			if (!isAcceptState(s, useContext)) {
				if (t != IntStream.EOF) {
					input.consume();
					t = input.LA(1);
				}
				else if (repeatedEof(eofStates = eofStates == null ? new ArrayList<DFAState>() : eofStates,
						eofContexts = eofContexts == null ? new ArrayList<ParserRuleContext>() : eofContexts,
						s, remainingOuterContext, useContext)) {
					SimulatorState errorState = new SimulatorState(outerContext, s, useContext, remainingOuterContext);
					return handleNoViableAlt(input, startIndex, errorState);
				}
			}
		}
//		if ( acceptState==null ) {
//			if ( debug ) System.out.println("!!! no viable alt in dfa");
//			return -1;
//		}

		return completeAccept(dfa, input, outerContext, remainingOuterContext, s, startIndex, input.index(),
			useContext, userWantsCtxSensitive, false);
	}

	/**
	 * Determines if a particular DFA state should be treated as an accept state
	 * for the current prediction mode. In addition to the {@code useContext}
	 * parameter, the {@link #getPredictionMode()} method provides the
	 * prediction mode controlling the prediction algorithm as a whole.
	 *
	 * <p>
	 * The default implementation simply returns the value of
	 * {@link DFAState#isAcceptState()} except for conflict states when
	 * {@code useContext} is {@code true} and {@link #getPredictionMode()} is
	 * {@link PredictionMode#LL_EXACT_AMBIG_DETECTION}. In that case, only
	 * conflict states where {@link ATNConfigSet#isExactConflict()} is
	 * {@code true} are considered accept states.
	 * </p>
	 *
	 * @param state The DFA state to check.
	 * @param useContext {@code true} if the prediction algorithm is currently
	 * considering the full parser context; otherwise, {@code false} if the
	 * algorithm is currently performing a local context prediction.
	 *
	 * @return {@code true} if the specified {@code state} is an accept state;
	 * otherwise, {@code false}.
	 */
	protected boolean isAcceptState(DFAState state, boolean useContext) {
		if (!state.isAcceptState()) {
			return false;
		}

		if (state.configs.getConflictingAlts() == null) {
			// unambiguous
			return true;
		}

		// More picky when we need exact conflicts
		if (useContext && predictionMode == PredictionMode.LL_EXACT_AMBIG_DETECTION) {
			return state.configs.isExactConflict();
		}

		return true;
	}

	/** Performs ATN simulation to compute a predicted alternative based
	 *  upon the remaining input, but also updates the DFA cache to avoid
	 *  having to traverse the ATN again for the same input sequence.

	 There are some key conditions we're looking for after computing a new
	 set of ATN configs (proposed DFA state):
	       * if the set is empty, there is no viable alternative for current symbol
	       * does the state uniquely predict an alternative?
	       * does the state have a conflict that would prevent us from
	         putting it on the work list?
	       * if in non-greedy decision is there a config at a rule stop state?

	 We also have some key operations to do:
	       * add an edge from previous DFA state to potentially new DFA state, D,
	         upon current symbol but only if adding to work list, which means in all
	         cases except no viable alternative (and possibly non-greedy decisions?)
	       * collecting predicates and adding semantic context to DFA accept states
	       * adding rule context to context-sensitive DFA accept states
	       * consuming an input symbol
	       * reporting a conflict
	       * reporting an ambiguity
	       * reporting a context sensitivity
	       * reporting insufficient predicates

	 We should isolate those operations, which are side-effecting, to the
	 main work loop. We can isolate lots of code into other functions, but
	 they should be side effect free. They can return package that
	 indicates whether we should report something, whether we need to add a
	 DFA edge, whether we need to augment accept state with semantic
	 context or rule invocation context. Actually, it seems like we always
	 add predicates if they exist, so that can simply be done in the main
	 loop for any accept state creation or modification request.

	 cover these cases:
	    dead end
	    single alt
	    single alt + preds
	    conflict
	    conflict + preds

	 TODO: greedy + those

	 */
	protected int execATN(@NotNull DFA dfa,
					   @NotNull TokenStream input, int startIndex,
					   @NotNull SimulatorState initialState)
	{
		/*if ( debug ) System.out.println("execATN decision "+dfa.decision+" exec LA(1)=="+ getLookaheadName(input));*/

		final ParserRuleContext outerContext = initialState.outerContext;
		final boolean useContext = initialState.useContext;

		int t = input.LA(1);

		SimulatorState previous = initialState;

		PredictionContextCache contextCache = obtainContextCache();
		ArrayList<DFAState> eofStates = null;
		ArrayList<ParserRuleContext> eofContexts = null;
		while (true) { // while more work
			SimulatorState nextState = computeReachSet(dfa, previous, t, contextCache);
			if (nextState == null) {
				// t is still LA(1): computeReachSet does not consume.
				if (!useContext || enable_global_context_dfa || !isBaseSimulator || previous.s0.stateNumber >= 0) {
					addDFAEdge(previous.s0, t, ERROR);
				}
				return handleNoViableAlt(input, startIndex, previous);
			}

			DFAState D = nextState.s0;

			// predicted alt => accept state
			assert D.isAcceptState() || D.getPrediction() == ATN.INVALID_ALT_NUMBER;
			// conflicted => accept state
			assert D.isAcceptState() || D.configs.getConflictInfo() == null;

			if (isAcceptState(D, useContext)) {
				BitSet conflictingAlts = D.configs.getConflictingAlts();
				int predictedAlt = conflictingAlts == null ? D.getPrediction() : ATN.INVALID_ALT_NUMBER;
				if ( predictedAlt!=ATN.INVALID_ALT_NUMBER ) {
					if (optimize_ll1
						&& !useContext
						&& input.index() == startIndex
						&& dfa.decision >= 0
						&& !D.configs.getDipsIntoOuterContext()
						&& !D.configs.hasSemanticContext())
					{
						if (t >= 0 && t <= atn.maxTokenType && predictedAlt > 0) {
							if (dfa.isPrecedenceDfa()) {
								if (parser != null) {
									atn.cachePrecedenceAlt(dfa.decision, parser.getPrecedence(), t, predictedAlt);
								}
							}
							else {
								atn.learnLl1Alt(dfa.decision, t, predictedAlt);
							}
						}
					}

					if (useContext && always_try_local_context) {
						reportContextSensitivity(dfa, predictedAlt, nextState, startIndex, input.index());
					}
				}

				predictedAlt = D.getPrediction();
//				int k = input.index() - startIndex + 1; // how much input we used
//				System.out.println("used k="+k);
				boolean attemptFullContext = conflictingAlts != null && userWantsCtxSensitive;
				if (attemptFullContext) {
					// Only exact conflicts are known to be ambiguous when local
					// prediction does not step out of the decision rule.
					attemptFullContext = !useContext
						&& (D.configs.getDipsIntoOuterContext() || !D.configs.isExactConflict())
						&& (!treat_sllk1_conflict_as_ambiguity || input.index() != startIndex);
				}

				if ( D.configs.hasSemanticContext() ) {
					DFAState.PredPrediction[] predPredictions = D.predicates;
					if (predPredictions != null) {
						int conflictIndex = input.index();
						if (conflictIndex != startIndex) {
							input.seek(startIndex);
						}

						if (isBaseSimulator && !debug && !dfa_debug && !reportAmbiguities) {
							PurePredicateMemo memo = (attemptFullContext || useContext) ? activePredMemo(startIndex) : null;
							int fastRes = evalPredicatesFast(predPredictions, D.getPredTree(), outerContext, attemptFullContext, memo);
							if (fastRes == ATN.INVALID_ALT_NUMBER) {
								throw noViableAlt(input, outerContext, D.configs, startIndex);
							}
							if (fastRes > 0) {
								return fastRes;
							}
						}
						else {
							// use complete evaluation here if we'll want to retry with full context if still ambiguous
							conflictingAlts = evalSemanticContext(predPredictions, outerContext, attemptFullContext || reportAmbiguities);
							switch (conflictingAlts.cardinality()) {
							case 0:
								throw noViableAlt(input, outerContext, D.configs, startIndex);

							case 1:
								return conflictingAlts.nextSetBit(0);

							default:
								break;
							}
						}

						if (conflictIndex != startIndex) {
							// restore the index so reporting the fallback to full
							// context occurs with the index at the correct spot
							input.seek(conflictIndex);
						}
					}
				}

				if (!attemptFullContext) {
					if (conflictingAlts != null) {
						if (reportAmbiguities && conflictingAlts.cardinality() > 1) {
							reportAmbiguity(dfa, D, startIndex, input.index(), D.configs.isExactConflict(), conflictingAlts, D.configs);
						}

						predictedAlt = conflictingAlts.nextSetBit(0);
					}

					return predictedAlt;
				}
				else {
					assert !useContext;
					assert isAcceptState(D, false);

					if (!enable_global_context_dfa && isBaseSimulator && !debug && !dfa_debug) {
						boolean hasExistingFullS0 = dfa.isPrecedenceDfa()
							? (parser != null && dfa.getPrecedenceStartState(parser.getPrecedence(), true) != null)
							: (dfa.s0full.get() != null);
						if (!hasExistingFullS0) {
							if (reportAmbiguities) {
								reportAttemptingFullContext(dfa, conflictingAlts, nextState, startIndex, input.index());
							}
							input.seek(startIndex);
							return execTransientFullContextLL(dfa, input, startIndex, outerContext, dfa.isPrecedenceDfa());
						}
					}

					/*if ( debug ) System.out.println("RETRY with outerContext="+outerContext);*/
					SimulatorState fullContextState = computeStartState(dfa, outerContext, true);
					if (reportAmbiguities) {
						reportAttemptingFullContext(dfa, conflictingAlts, nextState, startIndex, input.index());
					}

					input.seek(startIndex);
					return execATN(dfa, input, startIndex, fullContextState);
				}
			}

			SimulatorState source = previous;
			previous = nextState;

			if (t != IntStream.EOF) {
				input.consume();
				t = input.LA(1);
			}
			else if (repeatedEof(eofStates = eofStates == null ? new ArrayList<DFAState>() : eofStates,
					eofContexts = eofContexts == null ? new ArrayList<ParserRuleContext>() : eofContexts,
					D, nextState.remainingOuterContext, useContext)) {
				return handleNoViableAlt(input, startIndex, source);
			}
		}
	}

	/**
	 * Zero-allocation transient full-context LL(*) ATN interpreter for the base
	 * simulator when {@code !enable_global_context_dfa} and no full-context DFA
	 * start state exists. Operates directly on three reusable ping-pong
	 * {@link ATNConfigSet} buffers, eliminating per-token {@link DFAState},
	 * {@link ATNConfigSet#clone(boolean)}, {@link Tuple2}, and
	 * {@link SimulatorState} allocations and skipping accept-state
	 * materialization when {@link #reportContextSensitivity} is a provable no-op.
	 */
	private int execTransientFullContextLL(@NotNull DFA dfa,
										   @NotNull TokenStream input,
										   int startIndex,
										   @NotNull ParserRuleContext outerContext,
										   boolean precedence)
	{
		final SimulatorScratch sc = scratch();
		final ThreadScratch pool = sc.activePool;
		ATNConfigSet cur;
		ATNConfigSet next;
		ATNConfigSet inter;
		boolean borrowedFromPool = false;
		boolean borrowedFromSim = false;
		if (pool != null && !pool.llBuffersInUse) {
			pool.dirtyMask |= ThreadScratch.DIRTY_LL;
			pool.llBuffersInUse = true;
			borrowedFromPool = true;
			cur = pool.llBufA;
			if (cur == null) {
				cur = new ATNConfigSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);
				pool.llBufA = cur;
			}
			next = pool.llBufB;
			if (next == null) {
				next = new ATNConfigSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);
				pool.llBufB = next;
			}
			inter = pool.llBufInter;
			if (inter == null) {
				inter = new ATNConfigSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);
				pool.llBufInter = inter;
			}
		}
		else if (!sc.llBuffersInUse) {
			sc.llBuffersInUse = true;
			borrowedFromSim = true;
			cur = sc.llBufA;
			if (cur == null) {
				cur = new ATNConfigSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);
				sc.llBufA = cur;
			}
			next = sc.llBufB;
			if (next == null) {
				next = new ATNConfigSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);
				sc.llBufB = next;
			}
			inter = sc.llBufInter;
			if (inter == null) {
				inter = new ATNConfigSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);
				sc.llBufInter = inter;
			}
		}
		else {
			cur = new ATNConfigSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);
			next = new ATNConfigSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);
			inter = new ATNConfigSet(ATNConfigSet.SCRATCH_CAPACITY_FLOOR);
		}

		final ATNConfigSet bufA = cur;
		final ATNConfigSet bufB = next;
		final ATNConfigSet bufInter = inter;
		try {
			PredictionContextCache contextCache = obtainContextCache();
			PredictionContext initialContext = buildFullContextInitial(outerContext, contextCache);

			final EpsilonClosure ec = epsilonClosure();
			final ConflictDetector cd = conflictDetector();
			cur.clear();
			cur.setOutermostConfigSet(true);
			final boolean filterPrec = precedence && parser != null;
			ec.closeStartTransitions(dfa.atnStartState, initialContext, cur, false, contextCache, filterPrec, outerContext);
			if (filterPrec) {
				next.clear();
				next.setOutermostConfigSet(true);
				applyPrecedenceFilterInto(cur, outerContext, contextCache, next);
				ATNConfigSet tmp = cur;
				cur = next;
				next = tmp;
			}

			final boolean computeExact = reportAmbiguities || predictionMode == PredictionMode.LL_EXACT_AMBIG_DETECTION;
			int startUniqueAlt = cur.getUniqueAlt();
			ConflictInfo startConflict = null;
			if (startUniqueAlt == ATN.INVALID_ALT_NUMBER && cur.size() > 1) {
				startConflict = cd.detect(cur, contextCache, computeExact);
				if (startConflict != null) {
					cur.setConflictInfo(startConflict);
				}
			}
			if (startUniqueAlt != ATN.INVALID_ALT_NUMBER
				|| (startConflict != null && (predictionMode != PredictionMode.LL_EXACT_AMBIG_DETECTION || startConflict.isExact()))) {
				return finishTransientFullContextAccept(dfa, input, outerContext, cur, startIndex, startIndex, false);
			}

			int t = input.LA(1);
			ArrayList<ATNConfigSet> eofSeen = null;
			final ReachComputation rc = reachComputation();
			while (true) {
				ATNConfigSet reached = rc.stepTransientFullContext(cur, next, inter, t, contextCache, ec);
				if (reached == null) {
					return handleTransientNoViableAlt(dfa, input, startIndex, outerContext, cur);
				}

				int uniqueAlt = reached.getUniqueAlt();
				ConflictInfo conflictInfo = null;
				if (uniqueAlt == ATN.INVALID_ALT_NUMBER && reached.size() > 1) {
					conflictInfo = cd.detect(reached, contextCache, computeExact);
					if (conflictInfo != null) {
						reached.setConflictInfo(conflictInfo);
					}
				}

				if (uniqueAlt != ATN.INVALID_ALT_NUMBER
					|| (conflictInfo != null && (predictionMode != PredictionMode.LL_EXACT_AMBIG_DETECTION || conflictInfo.isExact()))) {
					return finishTransientFullContextAccept(dfa, input, outerContext, reached, startIndex, input.index(), true);
				}

				ATNConfigSet prev = cur;
				if (reached == next) {
					cur = next;
					next = prev;
				}
				else {
					cur = inter;
					inter = prev;
				}

				if (t != IntStream.EOF) {
					input.consume();
					t = input.LA(1);
				}
				else {
					if (eofSeen == null) {
						eofSeen = new ArrayList<>(4);
					}
					else {
						for (int i = 0, n = eofSeen.size(); i < n; i++) {
							if (eofSeen.get(i).equals(cur)) {
								return handleTransientNoViableAlt(dfa, input, startIndex, outerContext, prev);
							}
						}
					}
					eofSeen.add(cur.clone(true));
				}
			}
		}
		finally {
			bufA.clear();
			bufB.clear();
			bufInter.clear();
			if (borrowedFromPool) {
				pool.llBuffersInUse = false;
			}
			else if (borrowedFromSim) {
				sc.llBuffersInUse = false;
			}
		}
	}

	private boolean needsContextSensitivityReport() {
		if (debug || retry_debug) {
			return true;
		}
		if (parser == null) {
			return false;
		}
		ParserErrorListener dispatch = parser.getErrorListenerDispatch();
		Class<?> cls = dispatch.getClass();
		return cls != BaseErrorListener.class && cls != ConsoleErrorListener.class;
	}

	private int handleTransientNoViableAlt(@NotNull DFA dfa,
										   @NotNull TokenStream input,
										   int startIndex,
										   @NotNull ParserRuleContext outerContext,
										   @NotNull ATNConfigSet prevConfigs)
	{
		DFAState prevState = createDFAState(dfa, prevConfigs.clone(true));
		return handleNoViableAlt(input, startIndex, new SimulatorState(outerContext, prevState, true, null));
	}

	private int finishTransientFullContextAccept(@NotNull DFA dfa,
												 @NotNull TokenStream input,
												 @NotNull ParserRuleContext outerContext,
												 @NotNull ATNConfigSet reached,
												 int startIndex,
												 int stopIndex,
												 boolean fromStep)
	{
		BitSet conflictingAlts = reached.getConflictingAlts();
		int predictedAlt = conflictingAlts == null ? reached.getUniqueAlt() : ATN.INVALID_ALT_NUMBER;
		if (fromStep && predictedAlt != ATN.INVALID_ALT_NUMBER && always_try_local_context
			&& needsContextSensitivityReport()) {
			DFAState d = createDFAState(dfa, reached.clone(true));
			d.setAcceptState(acceptInfoForAlt(predictedAlt));
			if (reached.hasSemanticContext()) {
				predicateDFAState(d, reached, atn.getDecisionState(dfa.decision).getNumberOfTransitions());
			}
			reportContextSensitivity(dfa, predictedAlt, new SimulatorState(outerContext, d, true, null), startIndex, stopIndex);
		}

		if (predictedAlt == ATN.INVALID_ALT_NUMBER) {
			predictedAlt = conflictingAlts.nextSetBit(0);
		}

		if (reached.hasSemanticContext()) {
			DecisionState decisionState = atn.getDecisionState(dfa.decision);
			int nalts = decisionState.getNumberOfTransitions();
			BitSet predAlts = getConflictingAltsFromConfigSet(reached);
			SemanticContext[] altToPred = getPredsForAmbigAlts(predAlts, reached, nalts);
			DFAState.PredPrediction[] predPredictions = altToPred != null
				? getPredicatePredictions(predAlts, altToPred) : null;
			if (predPredictions != null) {
				if (stopIndex != startIndex) {
					input.seek(startIndex);
				}
				boolean complete = reportAmbiguities
					&& (fromStep || predictionMode == PredictionMode.LL_EXACT_AMBIG_DETECTION);
				if (!complete) {
					int fastAlt = evalPredicatesFast(predPredictions, null, outerContext, false, activePredMemo(startIndex));
					if (fastAlt == ATN.INVALID_ALT_NUMBER) {
						throw noViableAlt(input, outerContext, reached.clone(true), startIndex);
					}
					return fastAlt;
				}
				BitSet alts = evalSemanticContext(predPredictions, outerContext, true);
				switch (alts.cardinality()) {
				case 0:
					throw noViableAlt(input, outerContext, reached.clone(true), startIndex);
				case 1:
					return alts.nextSetBit(0);
				default:
					if (stopIndex != startIndex) {
						input.seek(stopIndex);
					}
					ATNConfigSet snapshot = reached.clone(true);
					DFAState d = createDFAState(dfa, snapshot);
					d.predicates = predPredictions;
					d.setAcceptState(acceptInfoForAlt(alts.nextSetBit(0)));
					reportAmbiguity(dfa, d, startIndex, stopIndex, snapshot.isExactConflict(), alts, snapshot);
					return alts.nextSetBit(0);
				}
			}
		}

		if (fromStep && conflictingAlts != null) {
			if (reportAmbiguities && conflictingAlts.cardinality() > 1) {
				ATNConfigSet snapshot = reached.clone(true);
				DFAState d = createDFAState(dfa, snapshot);
				d.setAcceptState(acceptInfoForAlt(conflictingAlts.nextSetBit(0)));
				reportAmbiguity(dfa, d, startIndex, stopIndex, snapshot.isExactConflict(), conflictingAlts, snapshot);
			}
			return conflictingAlts.nextSetBit(0);
		}

		return predictedAlt;
	}

	/**
	 * @return {@code true} when this EOF step repeats a state the walk has
	 * already seen with the same remaining outer context. Full-context
	 * prediction reuses one DFA state after a context pop; that pop is
	 * progress, so the context object is part of the key. SLL passes
	 * {@code useContext false} and any repeat of the state is a cycle.
	 * Identity, not {@code stateNumber}: outermost states stay at {@code -1}
	 * when the global-context DFA is disabled, and {@code addDFAState} then
	 * returns a new object on every reach. Those compare equal by
	 * configuration set.
	 */
	private static boolean repeatedEof(ArrayList<DFAState> states, ArrayList<ParserRuleContext> contexts,
			DFAState state, ParserRuleContext ctx, boolean useContext) {
		for (int i = 0; i < states.size(); i++) {
			if (useContext && contexts.get(i) != ctx) {
				continue;
			}
			DFAState seen = states.get(i);
			if (seen == state) {
				return true;
			}
			// Not interned: a fresh object with the same configs is the same step.
			if (state.stateNumber < 0 && seen.stateNumber < 0 && seen.configs.equals(state.configs)) {
				return true;
			}
		}
		states.add(state);
		if (contexts != null) {
			contexts.add(useContext ? ctx : null);
		}
		return false;
	}

	/**
	 * This method is used to improve the localization of error messages by
	 * choosing an alternative rather than throwing a
	 * {@link NoViableAltException} in particular prediction scenarios where the
	 * {@link #ERROR} state was reached during ATN simulation.
	 *
	 * <p>
	 * The default implementation of this method uses the following
	 * algorithm to identify an ATN configuration which successfully parsed the
	 * decision entry rule. Choosing such an alternative ensures that the
	 * {@link ParserRuleContext} returned by the calling rule will be complete
	 * and valid, and the syntax error will be reported later at a more
	 * localized location.</p>
	 *
	 * <ul>
	 * <li>If no configuration in {@code configs} reached the end of the
	 * decision rule, return {@link ATN#INVALID_ALT_NUMBER}.</li>
	 * <li>If all configurations in {@code configs} which reached the end of the
	 * decision rule predict the same alternative, return that alternative.</li>
	 * <li>If the configurations in {@code configs} which reached the end of the
	 * decision rule predict multiple alternatives (call this <em>S</em>),
	 * choose an alternative in the following order.
	 * <ol>
	 * <li>Filter the configurations in {@code configs} to only those
	 * configurations which remain viable after evaluating semantic predicates.
	 * If the set of these filtered configurations which also reached the end of
	 * the decision rule is not empty, return the minimum alternative
	 * represented in this set.</li>
	 * <li>Otherwise, choose the minimum alternative in <em>S</em>.</li>
	 * </ol>
	 * </li>
	 * </ul>
	 *
	 * <p>
	 * In some scenarios, the algorithm described above could predict an
	 * alternative which will result in a {@link FailedPredicateException} in
	 * parser. Specifically, this could occur if the <em>only</em> configuration
	 * capable of successfully parsing to the end of the decision rule is
	 * blocked by a semantic predicate. By choosing this alternative within
	 * {@link #adaptivePredict} instead of throwing a
	 * {@link NoViableAltException}, the resulting
	 * {@link FailedPredicateException} in the parser will identify the specific
	 * predicate which is preventing the parser from successfully parsing the
	 * decision rule, which helps developers identify and correct logic errors
	 * in semantic predicates.
	 * </p>
	 *
	 * @param input The input {@link TokenStream}
	 * @param startIndex The start index for the current prediction, which is
	 * the input index where any semantic context in {@code configs} should be
	 * evaluated
	 * @param previous The ATN simulation state immediately before the
	 * {@link #ERROR} state was reached
	 *
	 * @return The value to return from {@link #adaptivePredict}, or
	 * {@link ATN#INVALID_ALT_NUMBER} if a suitable alternative was not
	 * identified and {@link #adaptivePredict} should report an error instead.
	 */
	protected int handleNoViableAlt(@NotNull TokenStream input, int startIndex, @NotNull SimulatorState previous) {
		if (previous.s0 != null) {
			ATNConfigSet configs = previous.s0.configs;
			ATNConfig[] arr = configs.elementsArray();
			int size = configs.size();
			long altMask = 0L;
			int minAlt = Integer.MAX_VALUE;
			int maxAlt = 0;
			boolean hasHighAlt = false;
			int outerCount = 0;

			for (int i = 0; i < size; i++) {
				ATNConfig config = arr[i];
				if (config.getReachesIntoOuterContext() || config.getState() instanceof RuleStopState) {
					int alt = config.getAlt();
					outerCount++;
					if (alt < minAlt) {
						minAlt = alt;
					}
					if (alt > maxAlt) {
						maxAlt = alt;
					}
					if (alt >= 0 && alt < 64) {
						altMask |= (1L << alt);
					}
					else {
						hasHighAlt = true;
					}
				}
			}

			if (outerCount > 0) {
				if (!hasHighAlt && (altMask & (altMask - 1L)) == 0L) {
					return minAlt;
				}
				if (!configs.hasSemanticContext()) {
					// configs doesn't contain any predicates, so the predicate
					// filtering code below would be pointless
					return minAlt;
				}

				/*
				 * Try to find a configuration set that not only dipped into the outer
				 * context, but also isn't eliminated by a predicate.
				 */
				BitSet alts = new BitSet(maxAlt + 1);
				ATNConfigSet filteredConfigs = new ATNConfigSet();
				for (int i = 0; i < size; i++) {
					ATNConfig config = arr[i];
					if (config.getReachesIntoOuterContext() || config.getState() instanceof RuleStopState) {
						alts.set(config.getAlt());
						filteredConfigs.add(config);
					}
				}

				if (alts.cardinality() == 1) {
					return alts.nextSetBit(0);
				}

				/* The following code blocks are adapted from predicateDFAState with
				 * the following key changes.
				 *
				 *  1. The code operates on an ATNConfigSet rather than a DFAState.
				 *  2. Predicates are collected for all alternatives represented in
				 *     filteredConfigs, rather than restricting the evaluation to
				 *     conflicting and/or unique configurations.
				 */
				SemanticContext[] altToPred = getPredsForAmbigAlts(alts, filteredConfigs, maxAlt);
				if (altToPred != null) {
					Integer filteredAlts = findFirstValidAltUsingPredicates(input, startIndex, previous, alts, altToPred);
					if (filteredAlts != null) return filteredAlts;
				}

				return alts.nextSetBit(0);
			}
		}

		throw noViableAlt(input, previous.outerContext, previous.s0 != null ? previous.s0.configs : new ATNConfigSet(), startIndex);
	}

	private Integer findFirstValidAltUsingPredicates(TokenStream input, int startIndex, SimulatorState previous, BitSet alts, SemanticContext[] altToPred) {
		DFAState.PredPrediction[] predicates = getPredicatePredictions(alts, altToPred);
		if (predicates != null) {
			int stopIndex = input.index();
			try {
				input.seek(startIndex);
				BitSet filteredAlts = evalSemanticContext(predicates, previous.outerContext, false);
				if (!filteredAlts.isEmpty()) {
					return filteredAlts.nextSetBit(0);
				}
			} finally {
				input.seek(stopIndex);
			}
		}
		return null;
	}

	protected SimulatorState computeReachSet(DFA dfa, SimulatorState previous, int t, PredictionContextCache contextCache) {
		final boolean useContext = previous.useContext;
		ParserRuleContext remainingGlobalContext = previous.remainingOuterContext;

		DFAState s = previous.s0;
		if ( useContext ) {
			while ( s.isContextSymbol(t) ) {
				DFAState next = null;
				if (remainingGlobalContext != null) {
					remainingGlobalContext = skipTailCalls(remainingGlobalContext);
					next = s.getContextTarget(getReturnState(remainingGlobalContext));
				}

				if ( next == null ) {
					break;
				}

				assert remainingGlobalContext != null;
				remainingGlobalContext = remainingGlobalContext.getParent();
				s = next;
			}
		}

		assert !isAcceptState(s, useContext);
		if ( isAcceptState(s, useContext) ) {
			return new SimulatorState(previous.outerContext, s, useContext, remainingGlobalContext);
		}

		final DFAState s0 = s;

		DFAState target = (useContext && !enable_global_context_dfa && isBaseSimulator && s0.stateNumber < 0)
			? null
			: getExistingTargetState(s0, t);
		if (target == null) {
			Tuple2<DFAState, ParserRuleContext> result = computeTargetState(dfa, s0, remainingGlobalContext, t, useContext, contextCache);
			target = result.getItem1();
			remainingGlobalContext = result.getItem2();
		}

		if (target == ERROR) {
			return null;
		}

		assert !useContext || !target.configs.getDipsIntoOuterContext();
		return new SimulatorState(previous.outerContext, target, useContext, remainingGlobalContext);
	}

	/**
	 * Get an existing target state for an edge in the DFA. If the target state
	 * for the edge has not yet been computed or is otherwise not available,
	 * this method returns {@code null}.
	 *
	 * @param s The current DFA state
	 * @param t The next input symbol
	 * @return The existing target DFA state for the given input symbol
	 * {@code t}, or {@code null} if the target state for this edge is not
	 * already cached
	 */
	@Nullable
	protected DFAState getExistingTargetState(@NotNull DFAState s, int t) {
		return s.getTarget(t);
	}

	/**
	 * Compute a target state for an edge in the DFA, and attempt to add the
	 * computed state and corresponding edge to the DFA.
	 *
	 * <p>Delegates to package-private {@link ReachComputation}, which owns the
	 * retained reach / intermediate sets and the full-context config view.</p>
	 *
	 * @param dfa the DFA owning this decision
	 * @param s the current DFA state
	 * @param remainingGlobalContext remaining full context, or {@code null}
	 * @param t the next input symbol
	 * @param useContext whether full-context prediction is active
	 * @param contextCache prediction-context cache for this simulation
	 *
	 * @return The computed target DFA state for the given input symbol
	 * {@code t}. If {@code t} does not lead to a valid DFA state, this method
	 * returns {@link #ERROR}.
	 */
	@NotNull
	protected Tuple2<DFAState, ParserRuleContext> computeTargetState(@NotNull DFA dfa, @NotNull DFAState s, ParserRuleContext remainingGlobalContext, int t, boolean useContext, PredictionContextCache contextCache) {
		return reachComputation().computeTargetState(dfa, s, remainingGlobalContext, t, useContext, contextCache);
	}

	/**
	 * Retained {@link ReachConfigSource} after construction. Same-package tests
	 * may observe rewrite-list identity across full-context edges.
	 */
	@NotNull
	final ReachConfigSource retainedReachConfigs() {
		return reachComputation().retainedReachConfigs();
	}

	/**
	 * Return a configuration set containing only the configurations from
	 * {@code configs} which are in a {@link RuleStopState}. If all
	 * configurations in {@code configs} are already in a rule stop state, this
	 * method simply returns {@code configs}.
	 *
	 * @param configs the configuration set to update
	 * @param contextCache the {@link PredictionContext} cache
	 *
	 * @return {@code configs} if all configurations in {@code configs} are in a
	 * rule stop state, otherwise return a new configuration set containing only
	 * the configurations from {@code configs} which are in a rule stop state
	 */
	@NotNull
	protected ATNConfigSet removeAllConfigsNotInRuleStopState(@NotNull ATNConfigSet configs, PredictionContextCache contextCache) {
		if (PredictionMode.allConfigsInRuleStopStates(configs)) {
			return configs;
		}

		ATNConfigSet result = new ATNConfigSet(configs.size());
		for (int i = 0, n = configs.size(); i < n; i++) {
			ATNConfig config = configs.get(i);
			if (!(config.getState() instanceof RuleStopState)) {
				continue;
			}

			result.add(config, contextCache);
		}

		return result;
	}

	@NotNull
	protected SimulatorState computeStartState(DFA dfa,
											ParserRuleContext globalContext,
											boolean useContext)
	{
		DFAState s0 =
			dfa.isPrecedenceDfa() ? dfa.getPrecedenceStartState(parser.getPrecedence(), useContext) :
			useContext ? dfa.s0full.get() :
			dfa.s0.get();

		if (s0 != null) {
			if (!useContext) {
				return new SimulatorState(globalContext, s0, useContext, globalContext);
			}

			s0.setContextSensitive(atn);
		}

		final int decision = dfa.decision;
		@NotNull
		final ATNState p = dfa.atnStartState;

		int previousContext = 0;
		ParserRuleContext remainingGlobalContext = globalContext;
		PredictionContext initialContext = useContext ? PredictionContext.EMPTY_FULL : PredictionContext.EMPTY_LOCAL; // always at least the implicit call to start rule
		PredictionContextCache contextCache = obtainContextCache();
		if (useContext) {
			if (!enable_global_context_dfa) {
				initialContext = buildFullContextInitial(remainingGlobalContext, contextCache);
				previousContext = PredictionContext.EMPTY_FULL_STATE_KEY;
				remainingGlobalContext = null;
			}

			while (s0 != null && s0.isContextSensitive() && remainingGlobalContext != null) {
				DFAState next;
				remainingGlobalContext = skipTailCalls(remainingGlobalContext);
				if (remainingGlobalContext.isEmpty()) {
					next = s0.getContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY);
					previousContext = PredictionContext.EMPTY_FULL_STATE_KEY;
					remainingGlobalContext = null;
				}
				else {
					previousContext = getReturnState(remainingGlobalContext);
					next = s0.getContextTarget(previousContext);
					initialContext = initialContext.appendContext(previousContext, contextCache);
					remainingGlobalContext = remainingGlobalContext.getParent();
				}

				if (next == null) {
					break;
				}

				s0 = next;
			}
		}

		if (s0 != null && !s0.isContextSensitive()) {
			return new SimulatorState(globalContext, s0, useContext, remainingGlobalContext);
		}

		final int n = p.getNumberOfTransitions();
		final SimulatorScratch sc = scratch();
		final ThreadScratch pool = sc.activePool;
		final RetainedConfigSet startHolder;
		if (pool != null) {
			pool.dirtyMask |= ThreadScratch.DIRTY_START;
			if (pool.startConfigs == null) {
				pool.startConfigs = new RetainedConfigSet(false);
			}
			startHolder = pool.startConfigs;
		}
		else {
			if (sc.retainedStartConfigs == null) {
				sc.retainedStartConfigs = new RetainedConfigSet(false);
			}
			startHolder = sc.retainedStartConfigs;
		}
		final ATNConfigSet startConfigs = startHolder.obtain(n);
		ATNConfigSet reachIntermediate = null;
		if (!isBaseSimulator) {
			if (sc.retainedStartIntermediate == null) {
				sc.retainedStartIntermediate = new RetainedConfigSet(false);
			}
			reachIntermediate = sc.retainedStartIntermediate.obtain(n);
		}
		final boolean filterPrec = dfa.isPrecedenceDfa() && parser != null;
		try {
			ATNConfigSet configs = startConfigs;
			while (true) {
				boolean hasMoreContext = remainingGlobalContext != null;
				if (!hasMoreContext) {
					configs.setOutermostConfigSet(true);
				}

				if (isBaseSimulator) {
					epsilonClosure().closeStartTransitions(p, initialContext, configs, hasMoreContext, contextCache, filterPrec, globalContext);
				}
				else {
					reachIntermediate.clear();
					for (int ti = 0; ti < n; ti++) {
						// for each transition
						ATNState target = p.transition(ti).target;
						reachIntermediate.add(ATNConfig.create(target, ti + 1, initialContext));
					}
					closure(reachIntermediate, configs, true, hasMoreContext, contextCache, false);
				}
				boolean stepIntoGlobal = configs.getDipsIntoOuterContext();

				DFAState next;
				if (useContext && !enable_global_context_dfa) {
					if (filterPrec) {
						configs = filterStartPrecedence(configs, globalContext, contextCache);
					}
					s0 = addDFAState(dfa, configs, contextCache);
					break;
				}
				else if (s0 == null) {
					if (!dfa.isPrecedenceDfa()) {
						AtomicReference<DFAState> reference = useContext ? dfa.s0full : dfa.s0;
						next = addDFAState(dfa, configs, contextCache);
						if (!reference.compareAndSet(null, next)) {
							DFAState existing = reference.get();
							if (existing != null) {
								next = existing;
							}
						}
					}
					else {
						/* If this is a precedence DFA, we use applyPrecedenceFilter
						 * to convert the computed start state to a precedence start
						 * state. We then use DFA.setPrecedenceStartState to set the
						 * appropriate start state for the precedence level rather
						 * than simply setting DFA.s0.
						 */
						configs = filterStartPrecedence(configs, globalContext, contextCache);
						next = addDFAState(dfa, configs, contextCache);
						dfa.setPrecedenceStartState(parser.getPrecedence(), useContext, next);
					}
				}
				else {
					if (dfa.isPrecedenceDfa()) {
						configs = filterStartPrecedence(configs, globalContext, contextCache);
					}

					next = addDFAState(dfa, configs, contextCache);
					s0.setContextTarget(previousContext, next);
				}

				s0 = next;

				if (!useContext || !stepIntoGlobal) {
					break;
				}

				// TODO: make sure it distinguishes empty stack states
				next.setContextSensitive(atn);

				startConfigs.clear();
				configs = startConfigs;
				remainingGlobalContext = skipTailCalls(remainingGlobalContext);
				int nextContextElement = getReturnState(remainingGlobalContext);

				if (remainingGlobalContext.isEmpty()) {
					remainingGlobalContext = null;
				} else {
					remainingGlobalContext = remainingGlobalContext.getParent();
				}

				if (nextContextElement != PredictionContext.EMPTY_FULL_STATE_KEY) {
					initialContext = initialContext.appendContext(nextContextElement, contextCache);
				}

				previousContext = nextContextElement;
			}
		}
		finally {
			startHolder.release();
			if (sc.retainedStartIntermediate != null) {
				sc.retainedStartIntermediate.release();
			}
			if (pool != null && pool.precedenceConfigs != null) {
				pool.precedenceConfigs.release();
			}
			if (sc.retainedPrecedenceConfigs != null) {
				sc.retainedPrecedenceConfigs.release();
			}
		}

		return new SimulatorState(globalContext, s0, useContext, remainingGlobalContext);
	}

	/**
	 * O(D) bottom-up singleton stack construction for full-context prediction
	 * when {@code !enable_global_context_dfa}, avoiding the O(D^2) repeated
	 * {@link SingletonPredictionContext#appendContext} chain copies.
	 */
	@NotNull
	private PredictionContext buildFullContextInitial(@Nullable ParserRuleContext remainingGlobalContext,
													  @NotNull PredictionContextCache contextCache)
	{
		PredictionContext initialContext = PredictionContext.EMPTY_FULL;
		if (remainingGlobalContext == null || remainingGlobalContext.isEmpty()) {
			return initialContext;
		}
		SimulatorScratch sc = scratch();
		ThreadScratch pool = sc.activePool;
		int[] stack;
		if (pool != null) {
			pool.dirtyMask |= ThreadScratch.DIRTY_START_RET;
			stack = pool.startReturnStates;
		}
		else {
			stack = sc.startReturnStates;
		}
		if (stack == null) {
			stack = new int[32];
			if (pool != null) {
				pool.startReturnStates = stack;
			}
			else {
				sc.startReturnStates = stack;
			}
		}
		int depth = 0;
		while (remainingGlobalContext != null && !remainingGlobalContext.isEmpty()) {
			int rs = getReturnState(remainingGlobalContext);
			if (depth == stack.length) {
				stack = Arrays.copyOf(stack, stack.length << 1);
				if (pool != null) {
					pool.startReturnStates = stack;
				}
				else {
					sc.startReturnStates = stack;
				}
			}
			stack[depth++] = rs;
			remainingGlobalContext = remainingGlobalContext.getParent();
		}
		for (int i = depth - 1; i >= 0; i--) {
			initialContext = contextCache.getChild(initialContext, stack[i]);
		}
		return initialContext;
	}

	@NotNull
	private ATNConfigSet filterStartPrecedence(@NotNull ATNConfigSet configs, ParserRuleContext globalContext, PredictionContextCache contextCache) {
		if (!isBaseSimulator) {
			return applyPrecedenceFilter(configs, globalContext, contextCache);
		}
		SimulatorScratch sc = scratch();
		ThreadScratch pool = sc.activePool;
		RetainedConfigSet precHolder;
		if (pool != null) {
			pool.dirtyMask |= ThreadScratch.DIRTY_PREC;
			if (pool.precedenceConfigs == null) {
				pool.precedenceConfigs = new RetainedConfigSet(false);
			}
			precHolder = pool.precedenceConfigs;
		}
		else {
			if (sc.retainedPrecedenceConfigs == null) {
				sc.retainedPrecedenceConfigs = new RetainedConfigSet(false);
			}
			precHolder = sc.retainedPrecedenceConfigs;
		}
		ATNConfigSet filtered = precHolder.obtain(configs.size());
		applyPrecedenceFilterInto(configs, globalContext, contextCache, filtered);
		return filtered;
	}

	/**
	 * This method transforms the start state computed by
	 * {@link #computeStartState} to the special start state used by a
	 * precedence DFA for a particular precedence value. The transformation
	 * process applies the following changes to the start state's configuration
	 * set.
	 *
	 * <ol>
	 * <li>Evaluate the precedence predicates for each configuration using
	 * {@link SemanticContext#evalPrecedence}.</li>
	 * <li>When {@link ATNConfig#isPrecedenceFilterSuppressed} is {@code false},
	 * remove all configurations which predict an alternative greater than 1,
	 * for which another configuration that predicts alternative 1 is in the
	 * same ATN state with the same prediction context. This transformation is
	 * valid for the following reasons:
	 * <ul>
	 * <li>The closure block cannot contain any epsilon transitions which bypass
	 * the body of the closure, so all states reachable via alternative 1 are
	 * part of the precedence alternatives of the transformed left-recursive
	 * rule.</li>
	 * <li>The "primary" portion of a left recursive rule cannot contain an
	 * epsilon transition, so the only way an alternative other than 1 can exist
	 * in a state that is also reachable via alternative 1 is by nesting calls
	 * to the left-recursive rule, with the outer calls not being at the
	 * preferred precedence level. The
	 * {@link ATNConfig#isPrecedenceFilterSuppressed} property marks ATN
	 * configurations which do not meet this condition, and therefore are not
	 * eligible for elimination during the filtering process.</li>
	 * </ul>
	 * </li>
	 * </ol>
	 *
	 * <p>
	 * The prediction context must be considered by this filter to address
	 * situations like the following.
	 * </p>
	 * <code>
	 * <pre>
	 * grammar TA;
	 * prog: statement* EOF;
	 * statement: letterA | statement letterA 'b' ;
	 * letterA: 'a';
	 * </pre>
	 * </code>
	 * <p>
	 * If the above grammar, the ATN state immediately before the token
	 * reference {@code 'a'} in {@code letterA} is reachable from the left edge
	 * of both the primary and closure blocks of the left-recursive rule
	 * {@code statement}. The prediction context associated with each of these
	 * configurations distinguishes between them, and prevents the alternative
	 * which stepped out to {@code prog} (and then back in to {@code statement}
	 * from being eliminated by the filter.
	 * </p>
	 *
	 * <p>Alt-1 prediction contexts are indexed by ATN state number in a
	 * retained primitive {@code int}-keyed map (implementation detail of this
	 * method only) so filtering of higher alternatives avoids {@link Integer}
	 * boxing on each state-number lookup. The protected signature uses only
	 * JDK and ANTLR types.</p>
	 *
	 * @param configs The configuration set computed by
	 * {@link #computeStartState} as the start state for the DFA.
	 * @return The transformed configuration set representing the start state
	 * for a precedence DFA at a particular precedence level (determined by
	 * calling {@link Parser#getPrecedence}).
	 */
	@NotNull
	protected ATNConfigSet applyPrecedenceFilter(@NotNull ATNConfigSet configs, ParserRuleContext globalContext, PredictionContextCache contextCache) {
		ATNConfigSet configSet = new ATNConfigSet(configs.size());
		applyPrecedenceFilterInto(configs, globalContext, contextCache, configSet);
		return configSet;
	}

	private void applyPrecedenceFilterInto(@NotNull ATNConfigSet configs, ParserRuleContext globalContext, PredictionContextCache contextCache, @NotNull ATNConfigSet configSet) {
		// Retained primitive map: stateNumber -> alt-1 prediction context.
		// Empty clear is O(1); no third-party type in this method's signature.
		final int configCount = configs.size();
		SimulatorScratch sc = scratch();
		ThreadScratch pool = sc.activePool;
		ClearableIntObjectHashMap<PredictionContext> statesFromAlt1;
		if (pool != null) {
			pool.dirtyMask |= ThreadScratch.DIRTY_PREC_ALT1;
			statesFromAlt1 = pool.precedenceAlt1;
			if (statesFromAlt1 == null) {
				statesFromAlt1 = new ClearableIntObjectHashMap<>();
				pool.precedenceAlt1 = statesFromAlt1;
			}
			else {
				statesFromAlt1.clear();
			}
		}
		else {
			statesFromAlt1 = sc.retainedPrecedenceAlt1;
			if (statesFromAlt1 == null) {
				statesFromAlt1 = new ClearableIntObjectHashMap<>();
				sc.retainedPrecedenceAlt1 = statesFromAlt1;
			}
			else {
				statesFromAlt1.clear();
			}
		}
		try {
			for (int i = 0; i < configCount; i++) {
				ATNConfig config = configs.get(i);
				// handle alt 1 first
				if (config.getAlt() != 1) {
					continue;
				}

				SemanticContext updatedContext = config.getSemanticContext().evalPrecedence(parser, globalContext);
				if (updatedContext == null) {
					// the configuration was eliminated
					continue;
				}

				statesFromAlt1.put(config.getState().stateNumber, config.getContext());
				if (updatedContext != config.getSemanticContext()) {
					configSet.add(config.transform(config.getState(), updatedContext, false), contextCache);
				}
				else {
					configSet.add(config, contextCache);
				}
			}

			for (int i = 0; i < configCount; i++) {
				ATNConfig config = configs.get(i);
				if (config.getAlt() == 1) {
					// already handled
					continue;
				}

				if (!config.isPrecedenceFilterSuppressed()) {
					/* In the future, this elimination step could be updated to also
					 * filter the prediction context for alternatives predicting alt>1
					 * (basically a graph subtraction algorithm).
					 */
					PredictionContext context = statesFromAlt1.get(config.getState().stateNumber);
					if (context != null && context.equals(config.getContext())) {
						// eliminated
						continue;
					}
				}

				configSet.add(config, contextCache);
			}
		}
		finally {
			// Drop context references; keep table capacity for the next filter.
			statesFromAlt1.clear();
		}
	}

	/**
	 * Returns the pooled or retained prediction-context cache after clearing it.
	 * One simulator owns the cache for the duration of a single ATN simulation.
	 */
	@NotNull
	private PredictionContextCache obtainContextCache() {
		SimulatorScratch sc = scratch();
		ThreadScratch pool = sc.activePool;
		if (pool != null) {
			PredictionContextCache cache = pool.contextCache();
			cache.clear();
			return cache;
		}
		PredictionContextCache cache = sc.retainedContextCache;
		if (cache == null) {
			cache = new PredictionContextCache();
			sc.retainedContextCache = cache;
		}
		else {
			cache.clear();
		}
		return cache;
	}

	@Nullable
	protected ATNState getReachableTarget(@NotNull ATNConfig source, @NotNull Transition trans, int ttype) {
		if (trans.matches(ttype, 0, atn.maxTokenType)) {
			return trans.target;
		}

		return null;
	}

	/** collect and set D's semantic context */
	protected DFAState.PredPrediction[] predicateDFAState(DFAState D,
													   ATNConfigSet configs,
													   int nalts)
	{
		BitSet conflictingAlts = getConflictingAltsFromConfigSet(configs);
		/*if ( debug ) System.out.println("predicateDFAState "+D);*/
		SemanticContext[] altToPred = getPredsForAmbigAlts(conflictingAlts, configs, nalts);
		// altToPred[uniqueAlt] is now our validating predicate (if any)
		DFAState.PredPrediction[] predPredictions = null;
		if ( altToPred!=null ) {
			// we have a validating predicate; test it
			// Update DFA so reach becomes accept state with predicate
			predPredictions = getPredicatePredictions(conflictingAlts, altToPred);
			D.predicates = predPredictions;
			if (predPredictions != null) {
				D.setPredTree(PredDecisionTree.compile(predPredictions));
			}
		}
		return predPredictions;
	}

	protected SemanticContext[] getPredsForAmbigAlts(@NotNull BitSet ambigAlts,
												  @NotNull ATNConfigSet configs,
												  int nalts)
	{
		// REACH=[1|1|[]|0:0, 1|2|[]|0:1]

		/* altToPred starts as an array of all null contexts. The entry at index i
		 * corresponds to alternative i. altToPred[i] may have one of three values:
		 *   1. null: no ATNConfig c is found such that c.alt==i
		 *   2. SemanticContext.NONE: At least one ATNConfig c exists such that
		 *      c.alt==i and c.semanticContext==SemanticContext.NONE. In other words,
		 *      alt i has at least one unpredicated config.
		 *   3. Non-NONE Semantic Context: There exists at least one, and for all
		 *      ATNConfig c such that c.alt==i, c.semanticContext!=SemanticContext.NONE.
		 *
		 * From this, it is clear that NONE||anything==NONE.
		 */
		SemanticContext[] altToPred = new SemanticContext[nalts +1];
		int n = altToPred.length;
		for (ATNConfig c : configs) {
			if ( ambigAlts.get(c.getAlt()) ) {
				altToPred[c.getAlt()] = SemanticContext.or(altToPred[c.getAlt()], c.getSemanticContext());
			}
		}

		int nPredAlts = 0;
		for (int i = 0; i < n; i++) {
			if (altToPred[i] == null) {
				altToPred[i] = SemanticContext.NONE;
			}
			else if (altToPred[i] != SemanticContext.NONE) {
				nPredAlts++;
			}
		}

		// nonambig alts are null in altToPred
		if ( nPredAlts==0 ) altToPred = null;
		/*if ( debug ) System.out.println("getPredsForAmbigAlts result "+Arrays.toString(altToPred));*/
		return altToPred;
	}

	protected DFAState.PredPrediction[] getPredicatePredictions(BitSet ambigAlts, SemanticContext[] altToPred) {
		List<DFAState.PredPrediction> pairs = new ArrayList<>();
		boolean containsPredicate = false;
		for (int i = 1; i < altToPred.length; i++) {
			SemanticContext pred = altToPred[i];

			// unpredicated is indicated by SemanticContext.NONE
			assert pred != null;

			// find first unpredicated but ambig alternative, if any.
			// Only ambiguous alternatives will have SemanticContext.NONE.
			// Any unambig alts or ambig naked alts after first ambig naked are ignored
			// (null, i) means alt i is the default prediction
			// if no (null, i), then no default prediction.
			if (ambigAlts!=null && ambigAlts.get(i) && pred==SemanticContext.NONE) {
				pairs.add(new DFAState.PredPrediction(pred, i));
			}
			else if ( pred!=SemanticContext.NONE ) {
				containsPredicate = true;
				pairs.add(new DFAState.PredPrediction(pred, i));
			}
		}

		if ( !containsPredicate ) {
			return null;
		}

//		System.out.println(Arrays.toString(altToPred)+"->"+pairs);
		return pairs.toArray(new DFAState.PredPrediction[0]);
	}

	/** Look through a list of predicate/alt pairs, returning alts for the
	 *  pairs that win. A {@code null} predicate indicates an alt containing an
	 *  unpredicated config which behaves as "always true."
	 */
	protected BitSet evalSemanticContext(@NotNull DFAState.PredPrediction[] predPredictions,
										   ParserRuleContext outerContext,
										   boolean complete)
	{
		BitSet predictions = new BitSet();
		for (DFAState.PredPrediction pair : predPredictions) {
			if ( pair.pred==SemanticContext.NONE ) {
				predictions.set(pair.alt);
				if (!complete) {
					break;
				}

				continue;
			}

			boolean evaluatedResult = evalSemanticContext(pair.pred, outerContext, pair.alt);
			if ( debug || dfa_debug ) {
				System.out.println("eval pred "+pair+"="+evaluatedResult);
			}

			if ( evaluatedResult ) {
				if ( debug || dfa_debug ) System.out.println("PREDICT "+pair.alt);
				predictions.set(pair.alt);
				if (!complete) {
					break;
				}
			}
		}

		return predictions;
	}

	/**
	 * Evaluate a semantic context within a specific parser context.
	 *
	 * <p>
	 * This method might not be called for every semantic context evaluated
	 * during the prediction process. In particular, we currently do not
	 * evaluate the following but it may change in the future:</p>
	 *
	 * <ul>
	 * <li>Precedence predicates (represented by
	 * {@link SemanticContext.PrecedencePredicate}) are not currently evaluated
	 * through this method.</li>
	 * <li>Operator predicates (represented by {@link SemanticContext.AND} and
	 * {@link SemanticContext.OR}) are evaluated as a single semantic
	 * context, rather than evaluating the operands individually.
	 * Implementations which require evaluation results from individual
	 * predicates should override this method to explicitly handle evaluation of
	 * the operands within operator predicates.</li>
	 * </ul>
	 *
	 * @param pred The semantic context to evaluate
	 * @param parserCallStack The parser context in which to evaluate the
	 * semantic context
	 * @param alt The alternative which is guarded by {@code pred}
	 *
	 * @since 4.3
	 */
	protected boolean evalSemanticContext(@NotNull SemanticContext pred, ParserRuleContext parserCallStack, int alt) {
		return pred.eval(parser, parserCallStack);
	}

	/* TODO: If we are doing predicates, there is no point in pursuing
		 closure operations if we reach a DFA state that uniquely predicts
		 alternative. We will not be caching that DFA state and it is a
		 waste to pursue the closure. Might have to advance when we do
		 ambig detection thought :(
		  */

	/**
	 * Compute the epsilon closure of every configuration in
	 * {@code sourceConfigs}, adding the resulting non-epsilon (or EOF-as-epsilon)
	 * configurations to {@code configs}.
	 *
	 * <p>
	 * Delegates to {@link EpsilonClosure} for busy-set sizing, predicate vs
	 * BFS control split, and double-buffered intermediate layers. Subclasses
	 * may override this method or the recursive single-config
	 * {@code closure(ATNConfig, ...)} entry point.</p>
	 *
	 * @param sourceConfigs configurations from which to start the closure
	 * @param configs destination set that receives closed configurations
	 * @param collectPredicates whether semantic predicates should be collected
	 * into configuration semantic contexts (start-state construction) or ignored
	 * for DFA edge computation
	 * @param hasMoreContext whether outer/global context remains available when
	 * a configuration falls off the end of a rule
	 * @param contextCache prediction-context cache for the current prediction,
	 * or {@code null} to use {@link PredictionContextCache#UNCACHED}
	 * @param treatEofAsEpsilon whether EOF-matching atom/range/set transitions
	 * should be treated as epsilon edges
	 */
	protected void closure(ATNConfigSet sourceConfigs,
						   @NotNull ATNConfigSet configs,
						   boolean collectPredicates,
						   boolean hasMoreContext,
						   @Nullable PredictionContextCache contextCache,
						   boolean treatEofAsEpsilon)
	{
		if (contextCache == null) {
			contextCache = PredictionContextCache.UNCACHED;
		}
		epsilonClosure().close(sourceConfigs, configs, collectPredicates, hasMoreContext, contextCache, treatEofAsEpsilon);
	}

	/**
	 * Recursive helper for {@link #closure(ATNConfigSet, ATNConfigSet, boolean, boolean, PredictionContextCache, boolean)}.
	 * Walks epsilon edges from {@code config}, adding leaf configurations to
	 * {@code configs} and optionally deferring rule transitions to
	 * {@code intermediate} for breadth-first processing.
	 *
	 * <p>Default implementation delegates to {@link EpsilonClosure}. Subclasses
	 * may override to customize edge walking.</p>
	 *
	 * <p>PERF: Production callers pass the retained busy {@link Set} owned by
	 * {@link EpsilonClosure} (an {@link OpenAddressedHashSet} wrapping an
	 * open-addressed HPPC table) so right-recursion / EOF* guards avoid
	 * per-insert {@link java.util.HashMap.Node} allocation. The parameter is
	 * typed as {@link Set} so this protected SPI never exposes HPPC types;
	 * subclasses may supply any {@link Set} implementation. Callers outside
	 * the closure engine should not allocate a fresh set per config.</p>
	 *
	 * @param closureBusy busy set for right-recursion / EOF* cycle guards;
	 * {@link Set#add} must return {@code false} when an equal config is already
	 * present
	 */
	protected void closure(@NotNull ATNConfig config,
						   @NotNull ATNConfigSet configs,
						   @Nullable ATNConfigSet intermediate,
						   @NotNull Set<ATNConfig> closureBusy,
						   boolean collectPredicates,
						   boolean hasMoreContexts,
						   @NotNull PredictionContextCache contextCache,
						   int depth,
						   boolean treatEofAsEpsilon)
	{
		epsilonClosure().closeOne(config, configs, intermediate, closureBusy, collectPredicates, hasMoreContexts, contextCache, depth, treatEofAsEpsilon);
	}

	@NotNull
	public String getRuleName(int index) {
		if ( parser!=null && index>=0 ) return parser.getRuleNames()[index];
		return "<rule "+index+">";
	}

	/**
	 * Compute the target configuration after traversing epsilon transition
	 * {@code t} from {@code config}, or {@code null} if {@code t} is not an
	 * epsilon (or EOF-as-epsilon) edge applicable in the current mode.
	 *
	 * <p>
	 * PERF: The switch is ordered with the most common epsilon edge types
	 * ({@link Transition#EPSILON}, {@link Transition#RULE}) first so the
	 * interpreter/JIT can keep those paths monomorphic and hot.</p>
	 */
	@Nullable
	protected ATNConfig getEpsilonTarget(@NotNull ATNConfig config, @NotNull Transition t, boolean collectPredicates, boolean inContext, PredictionContextCache contextCache, boolean treatEofAsEpsilon) {
		switch (t.serializationType) {
		case Transition.EPSILON:
			return config.transform(t.target, false);

		case Transition.RULE:
			return ruleTransition(config, (RuleTransition)t, contextCache);

		case Transition.PREDICATE:
			return predTransition(config, (PredicateTransition)t, collectPredicates, inContext);

		case Transition.ACTION:
			return actionTransition(config, (ActionTransition)t);

		case Transition.PRECEDENCE:
			return precedenceTransition(config, (PrecedencePredicateTransition)t, collectPredicates, inContext);

		case Transition.ATOM:
		case Transition.RANGE:
		case Transition.SET:
			// EOF transitions act like epsilon transitions after the first EOF
			// transition is traversed
			if (treatEofAsEpsilon && t.matches(Token.EOF, 0, 1)) {
				return config.transform(t.target, false);
			}

			return null;

		default:
			return null;
		}
	}

	@NotNull
	protected ATNConfig actionTransition(@NotNull ATNConfig config, @NotNull ActionTransition t) {
		/*if ( debug ) System.out.println("ACTION edge "+t.ruleIndex+":"+t.actionIndex);*/
		return config.transform(t.target, false);
	}

	@Nullable
	protected ATNConfig precedenceTransition(@NotNull ATNConfig config,
									@NotNull PrecedencePredicateTransition pt,
									boolean collectPredicates,
									boolean inContext)
	{
		/*if ( debug ) {
			System.out.println("PRED (collectPredicates="+collectPredicates+") "+
                    pt.precedence+">=_p"+
					", ctx dependent=true");
			if ( parser != null ) {
                System.out.println("context surrounding pred is "+
                                   parser.getRuleInvocationStack());
            }
		}*/

        ATNConfig c;
        if (collectPredicates && inContext) {
            SemanticContext newSemCtx = SemanticContext.and(config.getSemanticContext(), pt.getPredicate());
            c = config.transform(pt.target, newSemCtx, false);
        }
		else {
			c = config.transform(pt.target, false);
		}

		/*if ( debug ) System.out.println("config from pred transition="+c);*/
        return c;
	}

	@Nullable
	protected ATNConfig predTransition(@NotNull ATNConfig config,
									@NotNull PredicateTransition pt,
									boolean collectPredicates,
									boolean inContext)
	{
		/*if ( debug ) {
			System.out.println("PRED (collectPredicates="+collectPredicates+") "+
                    pt.ruleIndex+":"+pt.predIndex+
					", ctx dependent="+pt.isCtxDependent);
			if ( parser != null ) {
                System.out.println("context surrounding pred is "+
                                   parser.getRuleInvocationStack());
            }
		}*/

        ATNConfig c;
        if ( collectPredicates &&
			 (!pt.isCtxDependent || (pt.isCtxDependent&&inContext)) )
		{
            SemanticContext newSemCtx = SemanticContext.and(config.getSemanticContext(), pt.getPredicate());
            c = config.transform(pt.target, newSemCtx, false);
        }
		else {
			c = config.transform(pt.target, false);
		}

		/*if ( debug ) System.out.println("config from pred transition="+c);*/
        return c;
	}

	/**
	 * Build the configuration that results from traversing rule transition
	 * {@code t} from {@code config}.
	 *
	 * <p>
	 * PERF: Tail-call elimination reuses {@code config}'s prediction context
	 * when enabled. Otherwise the child context is obtained through
	 * {@code contextCache} so repeated rule invocations share interned
	 * {@link PredictionContext} nodes.</p>
	 */
	@NotNull
	protected ATNConfig ruleTransition(@NotNull ATNConfig config, @NotNull RuleTransition t, @Nullable PredictionContextCache contextCache) {
		/*if ( debug ) {
			System.out.println("CALL rule "+getRuleName(t.target.ruleIndex)+
							   ", ctx="+config.getContext());
		}*/

		ATNState returnState = t.followState;
		PredictionContext configContext = config.getContext();
		PredictionContext newContext;

		if (optimize_tail_calls && t.optimizedTailCall && (!tail_call_preserves_sll || !PredictionContext.isEmptyLocal(configContext))) {
			newContext = configContext;
		}
		else if (contextCache != null) {
			newContext = contextCache.getChild(configContext, returnState.stateNumber);
		}
		else {
			newContext = configContext.getChild(returnState.stateNumber);
		}

		return config.transform(t.target, newContext, false);
	}

	protected BitSet getConflictingAltsFromConfigSet(ATNConfigSet configs) {
		BitSet conflictingAlts = configs.getConflictingAlts();
		if ( conflictingAlts == null && configs.getUniqueAlt()!= ATN.INVALID_ALT_NUMBER ) {
			conflictingAlts = new BitSet();
			conflictingAlts.set(configs.getUniqueAlt());
		}

		return conflictingAlts;
	}

	@NotNull
	public String getTokenName(int t) {
		if (t == Token.EOF) {
			return "EOF";
		}

		Vocabulary vocabulary = parser != null ? parser.getVocabulary() : VocabularyImpl.EMPTY_VOCABULARY;
		String displayName = vocabulary.getDisplayName(t);
		if (displayName.equals(Integer.toString(t))) {
			return displayName;
		}

		return displayName + "<" + t + ">";
	}

	public String getLookaheadName(TokenStream input) {
		return getTokenName(input.LA(1));
	}

	public void dumpDeadEndConfigs(@NotNull NoViableAltException nvae) {
		System.err.println("dead end configs: ");
		for (ATNConfig c : nvae.getDeadEndConfigs()) {
			String trans = "no edges";
			if ( c.getState().getNumberOfOptimizedTransitions()>0 ) {
				Transition t = c.getState().getOptimizedTransition(0);
				if ( t instanceof AtomTransition) {
					AtomTransition at = (AtomTransition)t;
					trans = "Atom "+getTokenName(at.label);
				}
				else if ( t instanceof SetTransition ) {
					SetTransition st = (SetTransition)t;
					boolean not = st instanceof NotSetTransition;
					trans = (not?"~":"")+"Set "+st.set.toString();
				}
			}
			System.err.println(c.toString(parser, true)+":"+trans);
		}
	}

	@NotNull
	protected NoViableAltException noViableAlt(@NotNull TokenStream input,
											@NotNull ParserRuleContext outerContext,
											@NotNull ATNConfigSet configs,
											int startIndex)
	{
		return new NoViableAltException(parser, input,
											input.get(startIndex),
											input.LT(1),
											configs, outerContext);
	}

	protected int getUniqueAlt(@NotNull Collection<ATNConfig> configs) {
		if (configs instanceof ATNConfigSet) {
			ATNConfigSet set = (ATNConfigSet) configs;
			int n = set.size();
			if (n == 0) {
				return ATN.INVALID_ALT_NUMBER;
			}
			int alt = set.get(0).getAlt();
			for (int i = 1; i < n; i++) {
				if (set.get(i).getAlt() != alt) {
					return ATN.INVALID_ALT_NUMBER;
				}
			}
			return alt;
		}
		int alt = ATN.INVALID_ALT_NUMBER;
		for (ATNConfig c : configs) {
			if ( alt == ATN.INVALID_ALT_NUMBER ) {
				alt = c.getAlt(); // found first alt
			}
			else if ( c.getAlt()!=alt ) {
				return ATN.INVALID_ALT_NUMBER;
			}
		}
		return alt;
	}

	protected boolean configWithAltAtStopState(@NotNull Collection<ATNConfig> configs, int alt) {
		for (ATNConfig c : configs) {
			if ( c.getAlt() == alt ) {
				if ( c.getState() instanceof RuleStopState ) {
					return true;
				}
			}
		}
		return false;
	}

	@NotNull
	protected DFAState addDFAEdge(@NotNull DFA dfa,
								  @NotNull DFAState fromState,
								  int t,
								  IntegerList contextTransitions,
								  @NotNull ATNConfigSet toConfigs,
								  PredictionContextCache contextCache)
	{
		assert contextTransitions == null || contextTransitions.isEmpty() || dfa.isContextSensitive();

		DFAState from = fromState;
		DFAState to = addDFAState(dfa, toConfigs, contextCache);

		if (contextTransitions != null) {
			for (int i = 0, n = contextTransitions.size(); i < n; i++) {
				int context = contextTransitions.get(i);
				if (context == PredictionContext.EMPTY_FULL_STATE_KEY) {
					if (from.configs.isOutermostConfigSet()) {
						continue;
					}
				}

				from.setContextSensitive(atn);
				from.setContextSymbol(t);
				DFAState next = from.getContextTarget(context);
				if (next != null) {
					from = next;
					continue;
				}

				next = addDFAContextState(dfa, from.configs, context, contextCache);
				assert context != PredictionContext.EMPTY_FULL_STATE_KEY || next.configs.isOutermostConfigSet();
				from.setContextTarget(context, next);
				from = next;
			}
		}

        /*if ( debug ) System.out.println("EDGE "+from+" -> "+to+" upon "+getTokenName(t));*/
		addDFAEdge(from, t, to);
		/*if ( debug ) System.out.println("DFA=\n"+dfa.toString(parser!=null?parser.getVocabulary():VocabularyImpl.EMPTY_VOCABULARY, parser!=null?parser.getRuleNames():null));*/
		return to;
	}

	protected void addDFAEdge(@Nullable DFAState p, int t, @Nullable DFAState q) {
		if ( p!=null ) {
			p.setTarget(t, q);
		}
	}

	/** See comment on LexerInterpreter.addDFAState. */
	@NotNull
	protected DFAState addDFAContextState(@NotNull DFA dfa, @NotNull ATNConfigSet configs, int returnContext, PredictionContextCache contextCache) {
		if (returnContext != PredictionContext.EMPTY_FULL_STATE_KEY) {
			final int n = configs.size();
			final boolean reuse = isBaseSimulator;
			final SimulatorScratch sc = reuse ? scratch() : null;
			final ATNConfigSet contextConfigs;
			if (reuse) {
				if (sc.retainedContextConfigs == null) {
					sc.retainedContextConfigs = new RetainedConfigSet(false);
				}
				contextConfigs = sc.retainedContextConfigs.obtain(n);
			}
			else {
				contextConfigs = new ATNConfigSet(n);
			}
			ContextIdentityMap visited = null;
			try {
				PredictionContextCache cache = contextCache != null ? contextCache : PredictionContextCache.UNCACHED;
				final PredictionContext fullSuffix = PredictionContext.EMPTY_FULL.getChild(returnContext);
				PredictionContext localSuffix = null;
				for (int i = 0; i < n; i++) {
					ATNConfig config = configs.get(i);
					PredictionContext ctx = config.getContext();
					PredictionContext appended;
					if (ctx == PredictionContext.EMPTY_FULL) {
						appended = fullSuffix;
					}
					else if (ctx == PredictionContext.EMPTY_LOCAL) {
						if (localSuffix == null) {
							localSuffix = PredictionContext.EMPTY_LOCAL.getChild(returnContext);
						}
						appended = localSuffix;
					}
					else {
						if (visited == null) {
							visited = borrowOptimizeVisited();
						}
						appended = ArrayPredictionContext.appendContext(ctx, fullSuffix, visited, cache);
					}
					contextConfigs.add(config.transform(config.getState(), appended, false));
				}
				if (visited != null) {
					returnOptimizeVisited(visited);
					visited = null;
				}
				return addDFAState(dfa, contextConfigs, contextCache);
			}
			finally {
				if (visited != null) {
					returnOptimizeVisited(visited);
				}
				if (reuse) {
					sc.retainedContextConfigs.release();
				}
			}
		}
		else {
			assert !configs.isOutermostConfigSet() : "Shouldn't be adding a duplicate edge.";
			configs = configs.clone(true);
			configs.setOutermostConfigSet(true);
			return addDFAState(dfa, configs, contextCache);
		}
	}

	private static final AcceptStateInfo[] CACHED_ALT_ACCEPT = initCachedAltAccept();

	private static AcceptStateInfo[] initCachedAltAccept() {
		AcceptStateInfo[] table = new AcceptStateInfo[64];
		for (int i = 1; i < table.length; i++) {
			table[i] = new AcceptStateInfo(i);
		}
		return table;
	}

	private static AcceptStateInfo acceptInfoForAlt(int alt) {
		return (alt > 0 && alt < CACHED_ALT_ACCEPT.length) ? CACHED_ALT_ACCEPT[alt] : new AcceptStateInfo(alt);
	}

	/** See comment on LexerInterpreter.addDFAState. */
	@NotNull
	protected DFAState addDFAState(@NotNull DFA dfa, @NotNull ATNConfigSet configs, PredictionContextCache contextCache) {
		final boolean enableDfa = enable_global_context_dfa || !configs.isOutermostConfigSet();
		DFAState proposed = null;
		if (enableDfa && !dfa.states.isEmpty()) {
			proposed = createDFAState(dfa, configs);
			DFAState existing = dfa.states.get(proposed);
			if ( existing!=null ) return existing;
		}

		if (!configs.isReadOnly()) {
			if (configs.getConflictInfo() == null
				&& configs.getUniqueAlt() == ATN.INVALID_ALT_NUMBER
				&& configs.size() > 1) {
				final boolean computeExact = enableDfa || reportAmbiguities
					|| predictionMode == PredictionMode.LL_EXACT_AMBIG_DETECTION || !isBaseSimulator;
				ConflictInfo detected = conflictDetector().detect(configs, contextCache, computeExact);
				if (detected != null) {
					configs.setConflictInfo(detected);
					if (enableDfa && !dfa.states.isEmpty()) {
						if (proposed == null) {
							proposed = createDFAState(dfa, configs);
						}
						DFAState existing = dfa.states.get(proposed);
						if (existing != null) {
							return existing;
						}
					}
				}
			}
			if (enableDfa) {
				configs.optimizeConfigs(this);
			}
		}

		DFAState newState = createDFAState(dfa, configs.clone(true));
		DecisionState decisionState = atn.getDecisionState(dfa.decision);
		int predictedAlt = isBaseSimulator && !configs.isEmpty() && configs.getUniqueAlt() != ATN.INVALID_ALT_NUMBER
			? configs.getUniqueAlt()
			: getUniqueAlt(configs);
		if ( predictedAlt!=ATN.INVALID_ALT_NUMBER ) {
			newState.setAcceptState(acceptInfoForAlt(predictedAlt));
		} else if (configs.getConflictingAlts() != null) {
			newState.setAcceptState(acceptInfoForAlt(newState.configs.getConflictingAlts().nextSetBit(0)));
		}

		if (newState.isAcceptState() && configs.hasSemanticContext()) {
			predicateDFAState(newState, configs, decisionState.getNumberOfTransitions());
		}

		if (!enableDfa) {
			return newState;
		}

		DFAState added = dfa.addState(newState);
        if ( debug && added == newState ) System.out.println("adding new DFA state: "+newState);
		return added;
	}

	@NotNull
	protected DFAState createDFAState(@NotNull DFA dfa, @NotNull ATNConfigSet configs) {
		return new DFAState(dfa, configs);
	}

	protected void reportAttemptingFullContext(@NotNull DFA dfa, @Nullable BitSet conflictingAlts, @NotNull SimulatorState conflictState, int startIndex, int stopIndex) {
        if ( debug || retry_debug ) {
			Interval interval = Interval.of(startIndex, stopIndex);
            System.out.println("reportAttemptingFullContext decision="+dfa.decision+":"+conflictState.s0.configs+
                               ", input="+parser.getInputStream().getText(interval));
        }
        if ( parser!=null ) parser.getErrorListenerDispatch().reportAttemptingFullContext(parser, dfa, startIndex, stopIndex, conflictingAlts, conflictState);
    }

	protected void reportContextSensitivity(@NotNull DFA dfa, int prediction, @NotNull SimulatorState acceptState, int startIndex, int stopIndex) {
        if ( debug || retry_debug ) {
			Interval interval = Interval.of(startIndex, stopIndex);
            System.out.println("reportContextSensitivity decision="+dfa.decision+":"+acceptState.s0.configs+
                               ", input="+parser.getInputStream().getText(interval));
        }
        if ( parser!=null ) parser.getErrorListenerDispatch().reportContextSensitivity(parser, dfa, startIndex, stopIndex, prediction, acceptState);
    }

    /** If context sensitive parsing, we know it's ambiguity not conflict */
    protected void reportAmbiguity(@NotNull DFA dfa,
								   DFAState D, // the DFA state from execATN() that had SLL conflicts
								   int startIndex, int stopIndex,
								   boolean exact,
								   @NotNull BitSet ambigAlts,
								   @NotNull ATNConfigSet configs) // configs that LL not SLL considered conflicting
	{
		if ( debug || retry_debug ) {
			Interval interval = Interval.of(startIndex, stopIndex);
			System.out.println("reportAmbiguity "+
							   ambigAlts+":"+configs+
                               ", input="+parser.getInputStream().getText(interval));
        }
        if ( parser!=null ) parser.getErrorListenerDispatch().reportAmbiguity(parser, dfa, startIndex, stopIndex,
																			  exact, ambigAlts, configs);
    }

	protected final int getReturnState(RuleContext context) {
		if (context.isEmpty()) {
			return PredictionContext.EMPTY_FULL_STATE_KEY;
		}

		ATNState state = atn.getCachedState(context.invokingState);
		RuleTransition transition = (RuleTransition)state.transition(0);
		return transition.followState.stateNumber;
	}

	protected final ParserRuleContext skipTailCalls(ParserRuleContext context) {
		if (!optimize_tail_calls) {
			return context;
		}

		while (!context.isEmpty()) {
			ATNState state = atn.getCachedState(context.invokingState);
			assert state.getNumberOfTransitions() == 1 && state.transition(0).getSerializationType() == Transition.RULE;
			RuleTransition transition = (RuleTransition)state.transition(0);
			if (!transition.tailCall) {
				break;
			}

			context = context.getParent();
		}

		return context;
	}

	/**
	 * @since 4.3
	 */
	public Parser getParser() {
		return parser;
	}
}
