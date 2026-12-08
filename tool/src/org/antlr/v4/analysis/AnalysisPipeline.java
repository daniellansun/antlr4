/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.v4.misc.Utils;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.ArrayList;
import java.util.Arrays;

public class AnalysisPipeline {
	public Grammar g;

	public AnalysisPipeline(Grammar g) {
		this.g = g;
	}

	public void process() {
		// LEFT-RECURSION CHECK
		LeftRecursionDetector lr = new LeftRecursionDetector(g, g.atn);
		lr.check();
		if ( !lr.listOfRecursiveCycles.isEmpty() ) return; // bail out

		if (g.isLexer()) {
			processLexer();
		}
		else {
			// BUILD DFA FOR EACH DECISION
			processParser();
		}
	}

	protected void processLexer() {
		// make sure all non-fragment lexer rules must match at least one symbol
		for (Rule rule : g.rules.values()) {
			if (rule.isFragment()) {
				continue;
			}

			LL1Analyzer analyzer = new LL1Analyzer(g.atn);
			IntervalSet look = analyzer.LOOK(g.atn.ruleToStartState[rule.index], PredictionContext.EMPTY_LOCAL);
			if (look.contains(Token.EPSILON)) {
				g.tool.errMgr.grammarError(ErrorType.EPSILON_TOKEN, g.fileName, ((GrammarAST)rule.ast.getChild(0)).getToken(), rule.name);
			}
		}
	}

	protected void processParser() {
		g.decisionLOOK = new ArrayList<IntervalSet[]>(g.atn.getNumberOfDecisions()+1);
		for (DecisionState s : g.atn.decisionToState) {
            g.tool.log("LL1", "\nDECISION "+s.decision+" in rule "+g.getRule(s.ruleIndex).name);
			IntervalSet[] look;
			if ( s.nonGreedy ) { // nongreedy decisions can't be LL(1)
				look = new IntervalSet[s.getNumberOfTransitions()+1];
			}
			else {
				LL1Analyzer anal = new LL1Analyzer(g.atn);
				look = anal.getDecisionLookahead(s);
				if (look != null) {
					recoverDroppedCalleePredLookahead(anal, s, look);
					if (look.length == 2 && look[0] != null && look[1] == null
							&& !look[0].contains(Token.EPSILON)) {
						recoverSingleAltEbnfExitLookahead(anal, s, look);
					}
					else if (s instanceof BasicBlockStartState && look.length > 2
							&& look[look.length - 1] == null
							&& s.transition(look.length - 1).target == ((BasicBlockStartState) s).endState) {
						recoverMultiAltOptionalExitLookahead(anal, (BasicBlockStartState) s, look);
					}
				}
				g.tool.log("LL1", "look=" + Arrays.toString(look));
			}

			assert s.decision + 1 >= g.decisionLOOK.size();
			Utils.setSize(g.decisionLOOK, s.decision+1);
			g.decisionLOOK.set(s.decision, look);
			g.tool.log("LL1", "LL(1)? " + disjoint(look));
		}
	}

	/**
	 * Recovers exact ALL(*) LL(1) lookahead for any non-nullable alternative
	 * whose standard {@link LL1Analyzer#getDecisionLookahead} walk returned
	 * {@code null} solely because a called sub-rule hit a predicate dropped by
	 * ALL(*) {@link org.antlr.v4.runtime.atn.EpsilonClosure} at
	 * {@code callDepth > 0} ({@link PrecedencePredicateTransition} or
	 * context-dependent {@link PredicateTransition}).
	 *
	 * <p>Because {@code stopState = ruleStop} rejects any nullable path
	 * ({@link Token#EPSILON}) and {@code SEE_THROUGH_DROPPED_CALLEE_PREDS} keeps
	 * depth-0 and context-independent predicates opaque ({@link LL1Analyzer#HIT_PRED}),
	 * the recovered set equals the exact first-token set explored by ALL(*).</p>
	 */
	private void recoverDroppedCalleePredLookahead(LL1Analyzer anal, DecisionState s, IntervalSet[] look) {
		ATNState ruleStop = g.atn.ruleToStopState[s.ruleIndex];
		int nAlts = look.length;
		// Skip the exit transition of EBNF decisions (handled by exit over-approximation).
		int limit = nAlts;
		if (s instanceof StarLoopEntryState || s instanceof PlusLoopbackState) {
			limit = nAlts - 1;
		}
		else if (s instanceof BasicBlockStartState
				&& nAlts >= 2
				&& s.transition(nAlts - 1).target == ((BasicBlockStartState) s).endState) {
			limit = nAlts - 1;
		}
		for (int alt = 0; alt < limit; alt++) {
			if (look[alt] != null) {
				continue;
			}
			IntervalSet recovered = anal.LOOK(
				s.transition(alt).target,
				ruleStop,
				PredictionContext.EMPTY_LOCAL,
				LL1Analyzer.PredicatePolicy.SEE_THROUGH_DROPPED_CALLEE_PREDS,
				false);
			if (!recovered.isNil()
					&& !recovered.contains(LL1Analyzer.HIT_PRED)
					&& !recovered.contains(Token.EPSILON)) {
				look[alt] = recovered;
			}
		}
	}

	/**
	 * Recovers LL(1) lookahead for greedy single-alternative EBNF decisions
	 * ({@code X*}, {@code X+}, {@code X?}) when entry lookahead {@code look[0]}
	 * is non-nullable, does not contain {@link Token#EOF}, and exit lookahead
	 * {@code look[1]} failed solely because a callee or caller on the exit path
	 * contains a dropped predicate ({@link PrecedencePredicateTransition} or
	 * context-dependent {@link PredicateTransition}).
	 *
	 * <p>Passing {@code stopState = null} follows {@link org.antlr.v4.runtime.atn.RuleStopState}
	 * follow edges across all callers in the grammar, producing a sound
	 * over-approximation of every token that can follow the EBNF decision in any
	 * calling context. Depth-0 and context-independent predicates remain opaque.
	 * If the over-approximation has no {@link LL1Analyzer#HIT_PRED} and is
	 * disjoint from {@code look[0]}, entering on {@code LA(1) in look[0]} and
	 * exiting otherwise is provably equivalent to ALL(*).</p>
	 */
	private void recoverSingleAltEbnfExitLookahead(LL1Analyzer anal, DecisionState s, IntervalSet[] look) {
		if (look[0].contains(Token.EOF)) {
			return;
		}
		ATNState bodyStart;
		ATNState bodyEnd;
		if (s instanceof StarLoopEntryState) {
			ATNState t0 = s.transition(0).target;
			if (!(t0 instanceof StarBlockStartState) || t0.getNumberOfTransitions() != 1) {
				return;
			}
			bodyStart = t0;
			bodyEnd = ((BlockStartState) t0).endState;
		}
		else if (s instanceof PlusLoopbackState) {
			ATNState t0 = s.transition(0).target;
			if (!(t0 instanceof PlusBlockStartState) || t0.getNumberOfTransitions() != 1) {
				return;
			}
			bodyStart = t0;
			bodyEnd = ((BlockStartState) t0).endState;
		}
		else if (s instanceof BasicBlockStartState) {
			BasicBlockStartState bss = (BasicBlockStartState) s;
			if (s.transition(1).target != bss.endState) {
				return;
			}
			bodyStart = s.transition(0).target;
			bodyEnd = bss.endState;
		}
		else {
			return;
		}

		// Ensure the loop/optional body itself cannot derive epsilon.
		IntervalSet bodyLook = anal.LOOK(bodyStart, bodyEnd, PredictionContext.EMPTY_LOCAL);
		if (bodyLook.contains(Token.EPSILON)) {
			return;
		}

		IntervalSet exitLook = computeSafeExitLookahead(anal, s, s.transition(1).target);
		if (exitLook != null && look[0].and(exitLook).isNil()) {
			if (exitLook.isNil()) {
				exitLook.add(Token.EOF);
			}
			look[1] = exitLook;
		}
	}

	/**
	 * Recovers LL(1) exit lookahead for greedy multi-alternative optional blocks
	 * {@code (A | B | ...)?} when every body alternative is non-nullable and
	 * {@link Token#EOF}-free and the grammar-wide exit over-approximation is
	 * disjoint from every body alternative.
	 */
	private void recoverMultiAltOptionalExitLookahead(LL1Analyzer anal, BasicBlockStartState bss, IntervalSet[] look) {
		int exitAlt = look.length - 1;
		for (int i = 0; i < exitAlt; i++) {
			if (look[i] == null || look[i].contains(Token.EPSILON) || look[i].contains(Token.EOF)) {
				return;
			}
			IntervalSet bodyLook = anal.LOOK(bss.transition(i).target, bss.endState, PredictionContext.EMPTY_LOCAL);
			if (bodyLook.contains(Token.EPSILON)) {
				return;
			}
		}
		IntervalSet exitLook = computeSafeExitLookahead(anal, bss, bss.transition(exitAlt).target);
		if (exitLook == null) {
			return;
		}
		for (int i = 0; i < exitAlt; i++) {
			if (!look[i].and(exitLook).isNil()) {
				return;
			}
		}
		if (exitLook.isNil()) {
			exitLook.add(Token.EOF);
		}
		look[exitAlt] = exitLook;
	}

	/**
	 * Computes an ALL(*)-sound exit lookahead over-approximation for an EBNF
	 * decision's exit target, or {@code null} if an unshadowed predicate or
	 * epsilon path prevents static LL(1) lowering.
	 *
	 * <p>First computes lookahead under
	 * {@link LL1Analyzer.PredicatePolicy#SEE_THROUGH_DROPPED_CALLEE_PREDS}. If
	 * a non-dropped callee predicate records {@link LL1Analyzer#HIT_PRED}, checks
	 * whether the exit path stays strictly inside the enclosing rule (no caller
	 * context dependence), has no depth-0 predicates under
	 * {@link LL1Analyzer.PredicatePolicy#SEE_THROUGH_NONZERO_DEPTH_PREDS}, and
	 * every reachable exit token already has a parallel unpredicated path on the
	 * same exit alternative (so {@code NONE || pred == NONE} yields
	 * {@code D.predicates == null} for every token in both SLL and full LL).</p>
	 */
	private IntervalSet computeSafeExitLookahead(LL1Analyzer anal, DecisionState s, ATNState exitTarget) {
		IntervalSet exitDrop = anal.LOOK(
			exitTarget,
			null,
			PredictionContext.EMPTY_LOCAL,
			LL1Analyzer.PredicatePolicy.SEE_THROUGH_DROPPED_CALLEE_PREDS,
			false);
		if (exitDrop.contains(Token.EPSILON)) {
			return null;
		}
		if (!exitDrop.contains(LL1Analyzer.HIT_PRED)) {
			return exitDrop;
		}

		ATNState ruleStop = g.atn.ruleToStopState[s.ruleIndex];
		IntervalSet localExitAll = anal.LOOK(
			exitTarget,
			ruleStop,
			PredictionContext.EMPTY_LOCAL,
			LL1Analyzer.PredicatePolicy.SEE_THROUGH_NONZERO_DEPTH_PREDS,
			false);
		if (localExitAll.contains(LL1Analyzer.HIT_PRED) || localExitAll.contains(Token.EPSILON)) {
			return null;
		}

		// Local exit never crosses ruleStop, so every token in localExitAll is
		// context-independent. Verify every token has a parallel unpredicated path.
		IntervalSet exitUnpred = new IntervalSet(exitDrop);
		exitUnpred.remove(LL1Analyzer.HIT_PRED);
		if (!localExitAll.subtract(exitUnpred).isNil()) {
			return null;
		}
		return localExitAll;
	}

	/** Return whether lookahead sets are disjoint; no lookahead ⇒ not disjoint */
	public static boolean disjoint(IntervalSet[] altLook) {
		boolean collision = false;
		IntervalSet combined = new IntervalSet();
		if ( altLook==null ) return false;
		for (IntervalSet look : altLook) {
			if ( look==null ) return false; // lookahead must've computation failed
			if ( !look.and(combined).isNil() ) {
				collision = true;
				break;
			}
			combined.addAll(look);
		}
		return !collision;
	}
}
