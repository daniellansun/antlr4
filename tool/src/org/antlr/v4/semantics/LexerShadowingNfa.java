/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.AbstractPredicateTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.atn.WildcardTransition;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Rule;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Package-private flat per-rule NFA builder and {@code O(E log E)} Unicode
 * minterm-partitioning support for {@link LexerRuleShadowingAnalyzer}.
 *
 * <p>Inlines acyclic {@code fragment} calls into distinct local state copies
 * (capped at {@value #MAX_RULE_NFA_STATES} states per rule) so multi-call
 * fragments never over-approximate, transitively excludes EOF-anchored,
 * predicated, recursive, or oversized rules, and marks non-greedy rules so
 * callers exclude them from the shadowing union without aborting later rules.</p>
 */
final class LexerShadowingNfa {
	/**
	 * MAX rule NFA states of this lexer shadowing NFA.
	 */
	static final int MAX_RULE_NFA_STATES = 512;
	private static final int MAX_CP = Character.MAX_CODE_POINT;

	/**
	 * Rule of this lexer shadowing NFA.
	 */
	final Rule rule;
	/**
	 * N states of this lexer shadowing NFA.
	 */
	final int nStates;
	/**
	 * Exit of this lexer shadowing NFA.
	 */
	final int exit;
	/**
	 * Whether has non greedy is enabled.
	 */
	final boolean hasNonGreedy;
	/**
	 * Eps closure of this lexer shadowing NFA.
	 */
	final BitSet[] epsClosure;
	/**
	 * Start set of this lexer shadowing NFA.
	 */
	final BitSet startSet;
	/**
	 * Whether nullable is enabled.
	 */
	final boolean nullable;
	private final List<CharEdge> rawEdges;
	private int[][] moves;
	/**
	 * Active minterms of this lexer shadowing NFA.
	 */
	BitSet activeMinterms;
	/**
	 * First minterms of this lexer shadowing NFA.
	 */
	BitSet firstMinterms;

	private LexerShadowingNfa(Rule rule, int nStates, int exit, boolean hasNonGreedy,
							  BitSet[] epsClosure, BitSet startSet, List<CharEdge> rawEdges)
	{
		this.rule = rule;
		this.nStates = nStates;
		this.exit = exit;
		this.hasNonGreedy = hasNonGreedy;
		this.epsClosure = epsClosure;
		this.startSet = startSet;
		this.nullable = startSet.get(exit);
		this.rawEdges = rawEdges;
	}

	/**
	 * Builds a flat, stack-free NFA for non-fragment lexer {@code rule}, or
	 * returns {@code null} if {@code rule} transitively contains an EOF
	 * transition, semantic predicate, recursive fragment, or exceeds
	 * {@value #MAX_RULE_NFA_STATES} states.
	 *
	 * @param atn lexer ATN
	 * @param rule non-fragment lexer rule
	 * @return compiled flat NFA, or {@code null} if conservatively excluded
	 */
	static LexerShadowingNfa build(ATN atn, Rule rule) {
		if (rule.index < 0 || rule.index >= atn.ruleToStartState.length) {
			return null;
		}
		Builder b = new Builder();
		int[] endpoints = inlineRule(atn, rule.index, new BitSet(), b);
		if (endpoints == null || b.aborted || b.hasEof || b.hasPredicate) {
			return null;
		}
		return b.finish(rule, endpoints[0], endpoints[1]);
	}

	/**
	 * Partitions {@code [0, 0x10FFFF]} into exact equivalence-class minterms
	 * across {@code nfas} via an {@code O(E log E)} toggle-event sweep and
	 * populates per-rule minterm transition tables and {@code FIRST} bitsets.
	 *
	 * @param nfas eligible rules in one lexer mode
	 */
	static void buildMintermTransitions(List<LexerShadowingNfa> nfas) {
		List<GlobalEdge> allEdges = new ArrayList<GlobalEdge>();
		long[] events = new long[64];
		int eventCount = 0;
		BitSet active = new BitSet();

		for (int ri = 0, rn = nfas.size(); ri < rn; ri++) {
			LexerShadowingNfa r = nfas.get(ri);
			for (int ei = 0, en = r.rawEdges.size(); ei < en; ei++) {
				CharEdge ce = r.rawEdges.get(ei);
				int edgeIdx = allEdges.size();
				allEdges.add(new GlobalEdge(ri, ce.from, ce.to));
				Transition t = ce.transition;
				if (t instanceof WildcardTransition) {
					active.set(edgeIdx);
				}
				else if (t instanceof AtomTransition) {
					int c = ((AtomTransition) t).label;
					if (c >= 0 && c <= MAX_CP) {
						events = appendInterval(events, eventCount, c, c, edgeIdx);
						eventCount += 2;
					}
				}
				else if (t instanceof RangeTransition) {
					RangeTransition rt = (RangeTransition) t;
					int lo = Math.max(0, rt.from);
					int hi = Math.min(MAX_CP, rt.to);
					if (lo <= hi) {
						events = appendInterval(events, eventCount, lo, hi, edgeIdx);
						eventCount += 2;
					}
				}
				else if (t instanceof SetTransition) {
					if (t instanceof NotSetTransition) {
						active.set(edgeIdx);
					}
					IntervalSet set = ((SetTransition) t).set;
					if (set != null) {
						List<Interval> ivs = set.getIntervals();
						for (int k = 0, kn = ivs.size(); k < kn; k++) {
							Interval iv = ivs.get(k);
							int lo = Math.max(0, iv.a);
							int hi = Math.min(MAX_CP, iv.b);
							if (lo <= hi) {
								events = appendInterval(events, eventCount, lo, hi, edgeIdx);
								eventCount += 2;
							}
						}
					}
				}
			}
		}

		Arrays.sort(events, 0, eventCount);
		Map<BitSet, Integer> seen = new HashMap<BitSet, Integer>();
		List<BitSet> mintermEdges = new ArrayList<BitSet>();
		int pos = 0;
		int idx = 0;
		while (pos <= MAX_CP) {
			while (idx < eventCount && (int) (events[idx] >>> 32) == pos) {
				active.flip((int) events[idx]);
				idx++;
			}
			int nextPos = idx < eventCount ? Math.min(MAX_CP + 1, (int) (events[idx] >>> 32)) : MAX_CP + 1;
			if (pos < nextPos && !active.isEmpty() && !seen.containsKey(active)) {
				BitSet copy = (BitSet) active.clone();
				seen.put(copy, mintermEdges.size());
				mintermEdges.add(copy);
			}
			pos = nextPos;
		}

		int mCount = mintermEdges.size();
		for (int ri = 0, rn = nfas.size(); ri < rn; ri++) {
			LexerShadowingNfa r = nfas.get(ri);
			r.moves = new int[mCount][];
			r.activeMinterms = new BitSet(mCount);
			r.firstMinterms = new BitSet(mCount);
		}
		int[] counts = new int[nfas.size()];
		for (int m = 0; m < mCount; m++) {
			BitSet edges = mintermEdges.get(m);
			Arrays.fill(counts, 0);
			for (int e = edges.nextSetBit(0); e >= 0; e = edges.nextSetBit(e + 1)) {
				counts[allEdges.get(e).ruleIdx]++;
			}
			for (int ri = 0, rn = nfas.size(); ri < rn; ri++) {
				if (counts[ri] > 0) {
					LexerShadowingNfa r = nfas.get(ri);
					r.moves[m] = new int[counts[ri] * 2];
					r.activeMinterms.set(m);
					counts[ri] = 0;
				}
			}
			for (int e = edges.nextSetBit(0); e >= 0; e = edges.nextSetBit(e + 1)) {
				GlobalEdge ge = allEdges.get(e);
				LexerShadowingNfa r = nfas.get(ge.ruleIdx);
				int slot = counts[ge.ruleIdx]++;
				int[] arr = r.moves[m];
				arr[slot * 2] = ge.from;
				arr[slot * 2 + 1] = ge.to;
				if (r.startSet.get(ge.from)) {
					r.firstMinterms.set(m);
				}
			}
		}
	}

	/**
	 * Steps the shadowing NFA from {@code cur} on {@code minterm} into {@code dst}.
	 *
	 * @param cur the cur
	 * @param offset the offset
	 * @param minterm the minterm
	 * @param dst the dst
	 * @return {@code true} when at least one transition fires
	 */
	boolean step(BitSet cur, int offset, int minterm, BitSet dst) {
		int[] pairs = moves[minterm];
		if (pairs == null) {
			return false;
		}
		boolean moved = false;
		for (int i = 0; i < pairs.length; i += 2) {
			if (cur.get(offset + pairs[i])) {
				orShifted(dst, epsClosure[pairs[i + 1]], offset);
				moved = true;
			}
		}
		return moved;
	}

	/**
	 * Or shifted.
	 *
	 * @param dst the dst
	 * @param src the src
	 * @param offset the offset
	 */
	static void orShifted(BitSet dst, BitSet src, int offset) {
		for (int b = src.nextSetBit(0); b >= 0; b = src.nextSetBit(b + 1)) {
			dst.set(offset + b);
		}
	}

	private static int[] inlineRule(ATN atn, int ruleIndex, BitSet activeRules, Builder b) {
		if (b.aborted || b.hasEof || b.hasPredicate || activeRules.get(ruleIndex)) {
			b.aborted = true;
			return null;
		}
		ATNState start = atn.ruleToStartState[ruleIndex];
		RuleStopState stop = atn.ruleToStopState[ruleIndex];
		if (start == null || stop == null) {
			b.aborted = true;
			return null;
		}
		activeRules.set(ruleIndex);
		try {
			int startId = b.addState();
			if (startId < 0) {
				return null;
			}
			Map<ATNState, Integer> localIds = new HashMap<ATNState, Integer>();
			Deque<ATNState> work = new ArrayDeque<ATNState>();
			List<ATNState> localStates = new ArrayList<ATNState>();
			localIds.put(start, startId);
			work.add(start);
			localStates.add(start);
			while (!work.isEmpty()) {
				ATNState s = work.poll();
				if (s == stop) {
					continue;
				}
				if (s instanceof DecisionState && ((DecisionState) s).nonGreedy) {
					b.hasNonGreedy = true;
				}
				for (int i = 0, n = s.getNumberOfTransitions(); i < n; i++) {
					Transition t = s.transition(i);
					if (t instanceof AbstractPredicateTransition) {
						b.hasPredicate = true;
						return null;
					}
					ATNState nextLocal = (t instanceof RuleTransition)
						? ((RuleTransition) t).followState : t.target;
					if (nextLocal != null && !localIds.containsKey(nextLocal)) {
						int id = b.addState();
						if (id < 0) {
							return null;
						}
						localIds.put(nextLocal, id);
						work.add(nextLocal);
						localStates.add(nextLocal);
					}
				}
			}
			Integer stopId = localIds.get(stop);
			if (stopId == null) {
				b.aborted = true;
				return null;
			}
			for (int si = 0, sn = localStates.size(); si < sn; si++) {
				ATNState s = localStates.get(si);
				if (s == stop) {
					continue;
				}
				int fromId = localIds.get(s);
				for (int i = 0, n = s.getNumberOfTransitions(); i < n; i++) {
					Transition t = s.transition(i);
					if (t instanceof RuleTransition) {
						RuleTransition rt = (RuleTransition) t;
						int[] sub = inlineRule(atn, rt.ruleIndex, activeRules, b);
						if (sub == null) {
							return null;
						}
						b.addEpsilon(fromId, sub[0]);
						b.addEpsilon(sub[1], localIds.get(rt.followState));
					}
					else if (t.isEpsilon()) {
						b.addEpsilon(fromId, localIds.get(t.target));
					}
					else {
						if (matchesEof(t)) {
							b.hasEof = true;
							return null;
						}
						b.charEdges.add(new CharEdge(fromId, t, localIds.get(t.target)));
					}
				}
			}
			return new int[]{ startId, stopId };
		}
		finally {
			activeRules.clear(ruleIndex);
		}
	}

	private static boolean matchesEof(Transition t) {
		if (t instanceof AtomTransition) {
			return ((AtomTransition) t).label == Token.EOF;
		}
		if (t instanceof RangeTransition) {
			RangeTransition rt = (RangeTransition) t;
			return rt.from <= Token.EOF && Token.EOF <= rt.to;
		}
		if (t instanceof SetTransition && !(t instanceof NotSetTransition)) {
			IntervalSet set = ((SetTransition) t).set;
			return set != null && set.contains(Token.EOF);
		}
		return false;
	}

	private static long[] appendInterval(long[] buf, int count, int lo, int hi, int edgeIdx) {
		if (count + 2 > buf.length) {
			buf = Arrays.copyOf(buf, Math.max(count + 2, buf.length * 2));
		}
		buf[count] = (((long) lo) << 32) | (edgeIdx & 0xFFFFFFFFL);
		buf[count + 1] = (((long) (hi + 1)) << 32) | (edgeIdx & 0xFFFFFFFFL);
		return buf;
	}

	private static final class CharEdge {
		/**
		 * From of this char edge.
		 */
		final int from;
		/**
		 * Transition of this char edge.
		 */
		final Transition transition;
		/**
		 * To of this char edge.
		 */
		final int to;

		/**
		 * Creates a char edge from {@code from}, {@code transition}, {@code to}.
		 *
		 * @param from start of an interval, or the dependency-graph source
		 * @param transition the transition
		 * @param to the {@code int} value
		 */
		CharEdge(int from, Transition transition, int to) {
			this.from = from;
			this.transition = transition;
			this.to = to;
		}
	}

	private static final class GlobalEdge {
		/**
		 * Rule idx of this global edge.
		 */
		final int ruleIdx;
		/**
		 * From of this global edge.
		 */
		final int from;
		/**
		 * To of this global edge.
		 */
		final int to;

		/**
		 * Creates a global edge from {@code ruleIdx}, {@code from}, {@code to}.
		 *
		 * @param ruleIdx the rule idx
		 * @param from start of an interval, or the dependency-graph source
		 * @param to the {@code int} value
		 */
		GlobalEdge(int ruleIdx, int from, int to) {
			this.ruleIdx = ruleIdx;
			this.from = from;
			this.to = to;
		}
	}

	private static final class Builder {
		/**
		 * Eps edges of this builder.
		 */
		final List<List<Integer>> epsEdges = new ArrayList<List<Integer>>();
		/**
		 * Char edges of this builder.
		 */
		final List<CharEdge> charEdges = new ArrayList<CharEdge>();
		/**
		 * Whether has eof is enabled.
		 */
		boolean hasEof;
		/**
		 * Whether has predicate is enabled.
		 */
		boolean hasPredicate;
		/**
		 * Whether has non greedy is enabled.
		 */
		boolean hasNonGreedy;
		/**
		 * Whether aborted is enabled.
		 */
		boolean aborted;

		/**
		 * Adds state.
		 *
		 * @return the resulting {@code int}
		 */
		int addState() {
			if (epsEdges.size() >= MAX_RULE_NFA_STATES) {
				aborted = true;
				return -1;
			}
			int id = epsEdges.size();
			epsEdges.add(null);
			return id;
		}

		/**
		 * Adds epsilon.
		 *
		 * @param from start of an interval, or the dependency-graph source
		 * @param to the {@code int} value
		 */
		void addEpsilon(int from, int to) {
			List<Integer> list = epsEdges.get(from);
			if (list == null) {
				list = new ArrayList<Integer>(2);
				epsEdges.set(from, list);
			}
			list.add(to);
		}

		/**
		 * Finish.
		 *
		 * @param rule rule being transformed or checked
		 * @param entry the entry
		 * @param exit the exit
		 * @return the resulting {@code LexerShadowingNfa}
		 */
		LexerShadowingNfa finish(Rule rule, int entry, int exit) {
			int n = epsEdges.size();
			BitSet[] closures = new BitSet[n];
			int[] stack = new int[n];
			for (int s = 0; s < n; s++) {
				BitSet cl = new BitSet(n);
				int top = 0;
				cl.set(s);
				stack[top++] = s;
				while (top > 0) {
					int cur = stack[--top];
					List<Integer> adj = epsEdges.get(cur);
					if (adj == null) {
						continue;
					}
					for (int i = 0, an = adj.size(); i < an; i++) {
						int nxt = adj.get(i);
						if (!cl.get(nxt)) {
							cl.set(nxt);
							stack[top++] = nxt;
						}
					}
				}
				closures[s] = cl;
			}
			return new LexerShadowingNfa(rule, n, exit, hasNonGreedy, closures, closures[entry], charEdges);
		}
	}
}
