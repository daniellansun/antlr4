/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AddToLabelList;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CaptureNextToken;
import org.antlr.v4.codegen.model.CaptureNextTokenType;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt.OuterAltEntryKind;
import org.antlr.v4.codegen.model.FlatActionCase;
import org.antlr.v4.codegen.model.FlatSempredCase;
import org.antlr.v4.codegen.model.FlatSempredHelper;
import org.antlr.v4.codegen.model.InvokeRule;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.Lexer;
import org.antlr.v4.codegen.model.MatchSet;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.Recognizer;
import org.antlr.v4.codegen.model.RuleActionFunction;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.RuleSempredFunction;
import org.antlr.v4.codegen.model.SemPred;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.Sync;
import org.antlr.v4.codegen.model.ThrowNoViableAlt;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionTemplate;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.chunk.ArgRef;
import org.antlr.v4.codegen.model.chunk.LabelRef;
import org.antlr.v4.codegen.model.chunk.LocalRef;
import org.antlr.v4.codegen.model.chunk.NonLocalAttrRef;
import org.antlr.v4.codegen.model.chunk.RetValueRef;
import org.antlr.v4.codegen.model.chunk.RulePropertyRef;
import org.antlr.v4.codegen.model.chunk.RulePropertyRef_parser;
import org.antlr.v4.codegen.model.chunk.SetAttr;
import org.antlr.v4.codegen.model.chunk.SetNonLocalAttr;
import org.antlr.v4.codegen.model.chunk.ThisRulePropertyRef_parser;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef;
import org.antlr.v4.codegen.model.chunk.TokenRef;
import org.antlr.v4.codegen.model.decl.AltLabelStructDecl;
import org.antlr.v4.codegen.model.decl.StructDecl;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.PredicateAllowListMatcher;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.PredAST;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Target-gated output-model optimization policy extracted from
 * {@link OutputModelController}.
 *
 * <p>All optimizations respect {@link Target} opt-in capability gates (defaulting
 * to {@code false} for non-Java targets) and run in cohesive, single-pass walks
 * per rule: labeled-alt context deferral (Tier 2a/2b), compact rule entry,
 * verified LL(1) {@code _consumeVerified(state, ttype)} / inner-set
 * {@code _consume(state)} marking, locked deferred choice sync
 * ({@code _laAt} / {@code _syncChoiceMiss}), 2-alt {@code if / else if}
 * lowering, redundant brace elision, {@link OuterAltEntryKind} classification,
 * flat action/sempred dispatch generation, and allow-listed predicate text
 * emission.</p>
 */
final class JavaOutputModelOptimizer {
	private final OutputModelController controller;
	private Boolean grammarHasRawCtxPredicates;
	private LL1Analyzer cachedLl1Analyzer;
	private ATN cachedLl1Atn;

	JavaOutputModelOptimizer(OutputModelController controller) {
		this.controller = controller;
	}

	private LL1Analyzer getLl1Analyzer(ATN atn) {
		if (cachedLl1Analyzer == null || cachedLl1Atn != atn) {
			cachedLl1Analyzer = LL1Analyzer.createSingleThreaded(atn);
			cachedLl1Atn = atn;
		}
		return cachedLl1Analyzer;
	}

	private static IntervalSet getNextTokensCached(ATNState state, LL1Analyzer analyzer) {
		IntervalSet existing = state.nextTokenWithinRule;
		if (existing != null) {
			return existing;
		}
		IntervalSet next = analyzer.LOOK(state, PredictionContext.EMPTY_LOCAL);
		next.setReadonly(true);
		state.nextTokenWithinRule = next;
		return next;
	}

	private OutputModelFactory factory() {
		return controller.delegate;
	}

	private Grammar grammar() {
		return controller.getGrammar();
	}

	private Target target() {
		return factory().getTarget();
	}

	boolean canFuseDeferredSwap(StructDecl ruleCtx) {
		return target().supportsFusedDeferredAltEntry()
			&& grammar().getOptionString("contextSuperClass") == null
			&& (ruleCtx.attrs == null || ruleCtx.attrs.isEmpty())
			&& (ruleCtx.extensionMembers == null || ruleCtx.extensionMembers.isEmpty());
	}

	/**
	 * Returns {@code true} if any semantic predicate in the grammar contains a
	 * strict lexical match for one of the raw Java parser context identifiers
	 * via {@link JavaIdentifierScanner#referencesParserContext(String)}. When
	 * present, deferred {@link AltBlock} and left-recursive prediction are
	 * disabled so {@code enterRule} installs {@code Parser._ctx} before the
	 * predicate executes. An inconclusive scan does not disable deferral for
	 * the whole grammar.
	 */
	boolean hasGrammarRawCtxPredicates() {
		if (grammarHasRawCtxPredicates != null) {
			return grammarHasRawCtxPredicates;
		}
		Grammar g = grammar();
		boolean found = false;
		if (g != null && g.sempreds != null && !g.sempreds.isEmpty()) {
			for (PredAST pred : g.sempreds.keySet()) {
				String text = pred != null ? pred.getText() : null;
				if (JavaIdentifierScanner.referencesParserContext(text)) {
					found = true;
					break;
				}
			}
		}
		grammarHasRawCtxPredicates = found;
		return found;
	}

	void optimizeNormalRuleEntry(Rule r, RuleFunction function) {
		optimizeLabeledAltRule(r, function);
		if (target().supportsCompactRuleEntry()
				&& function.getClass() == RuleFunction.class
				&& function.deferredLL1Block == null
				&& function.deferredAltBlock == null
				&& function.directAltLabel == null) {
			function.compactRuleEntry = true;
			if ((function.namedActions == null || !function.namedActions.containsKey("init"))
					&& function.code != null && function.code.size() == 1
					&& function.code.get(0) instanceof CodeBlockForOuterMostAlt) {
				CodeBlockForOuterMostAlt outer = (CodeBlockForOuterMostAlt) function.code.get(0);
				if (outer.altLabel == null
						&& outer.alt != null && outer.alt.altNum == 1
						&& outer.deferredRule == null
						&& !outer.deferredAltBlock
						&& !outer.deferredLeftRec
						&& !outer.directInit) {
					function.compactSingleAltEntry = true;
					outer.mergedOuterAlt1 = true;
				}
			}
		}
	}

	private void optimizeLabeledAltRule(Rule r, RuleFunction function) {
		Grammar g = grammar();
		if (g.tool.force_atn
				|| function.getClass() != RuleFunction.class
				|| r.args != null || r.locals != null || r.retvals != null
				|| r.namedActions.get("init") != null
				|| function.code == null || function.code.size() != 1) {
			return;
		}
		String baseName = r.getBaseContext();
		Rule baseRule = r.name.equals(baseName) ? r : g.getRule(baseName);
		if (baseRule == null
				|| !baseRule.name.equals(baseRule.getBaseContext())
				|| baseRule.args != null || baseRule.locals != null || baseRule.retvals != null) {
			return;
		}
		Map<String, AltLabelStructDecl> altLabelCtxs = function.getEffectiveAltLabelContexts(controller);
		if (altLabelCtxs == null || altLabelCtxs.isEmpty()) {
			return;
		}
		boolean hasListener = g.tool.gen_listener;
		SrcOp rootOp = function.code.get(0);
		if (rootOp instanceof CodeBlockForOuterMostAlt) {
			CodeBlockForOuterMostAlt alt = (CodeBlockForOuterMostAlt) rootOp;
			if (alt.altLabel != null && altLabelCtxs.containsKey(alt.altLabel)) {
				function.directAltLabel = alt.altLabel;
				function.directAltHasListener = hasListener;
				alt.directInit = true;
				alt.directInitHasListener = hasListener;
			}
		}
		else if (rootOp.getClass() == LL1AltBlock.class
				&& (r.exceptions == null || r.exceptions.isEmpty()) && r.finallyAction == null) {
			LL1AltBlock blk = (LL1AltBlock) rootOp;
			if (blk.label == null
					&& (blk.preamble == null || blk.preamble.isEmpty())
					&& blk.alts != null && !blk.alts.isEmpty()) {
				boolean anyLabeled = false;
				for (CodeBlockForAlt a : blk.alts) {
					if (!(a instanceof CodeBlockForOuterMostAlt)) {
						return;
					}
					String lbl = ((CodeBlockForOuterMostAlt) a).altLabel;
					if (lbl != null) {
						if (!altLabelCtxs.containsKey(lbl)) {
							return;
						}
						anyLabeled = true;
					}
				}
				if (anyLabeled) {
					boolean canFuseSwap = canFuseDeferredSwap(function.getEffectiveRuleContext(controller));
					function.deferredLL1Block = blk;
					function.directAltHasListener = hasListener;
					blk.deferredRule = function;
					for (CodeBlockForAlt a : blk.alts) {
						CodeBlockForOuterMostAlt oa = (CodeBlockForOuterMostAlt) a;
						oa.deferredRule = function;
						oa.deferredStateNumber = blk.stateNumber;
						oa.fusedDeferredSwap = canFuseSwap && oa.altLabel != null;
					}
				}
			}
		}
		else if (target().supportsDeferredAltBlockContext()
				&& !hasGrammarRawCtxPredicates()
				&& rootOp.getClass() == AltBlock.class
				&& (r.exceptions == null || r.exceptions.isEmpty()) && r.finallyAction == null) {
			AltBlock blk = (AltBlock) rootOp;
			if (blk.label == null
					&& (blk.preamble == null || blk.preamble.isEmpty())
					&& blk.alts != null && !blk.alts.isEmpty()) {
				boolean anyLabeled = false;
				for (CodeBlockForAlt a : blk.alts) {
					if (!(a instanceof CodeBlockForOuterMostAlt)) {
						return;
					}
					String lbl = ((CodeBlockForOuterMostAlt) a).altLabel;
					if (lbl != null) {
						if (!altLabelCtxs.containsKey(lbl)) {
							return;
						}
						anyLabeled = true;
					}
				}
				if (anyLabeled) {
					boolean canFuseSwap = canFuseDeferredSwap(function.getEffectiveRuleContext(controller));
					function.deferredAltBlock = blk;
					blk.deferredRule = function;
					for (CodeBlockForAlt a : blk.alts) {
						CodeBlockForOuterMostAlt oa = (CodeBlockForOuterMostAlt) a;
						oa.deferredRule = function;
						oa.deferredAltBlock = true;
						oa.deferredStateNumber = blk.stateNumber;
						oa.fusedDeferredSwap = canFuseSwap && oa.altLabel != null;
					}
				}
			}
		}
	}

	/**
	 * Applies all rule-body target optimizations in a unified pass: verified
	 * LL(1) consumes, locked deferred choice sync, 2-alt {@code if / else if}
	 * lowering, compact brace elision, and {@link OuterAltEntryKind} tagging.
	 */
	void optimizeRuleBody(RuleFunction function) {
		if (function.code == null || function.code.isEmpty()) {
			return;
		}
		Grammar g = grammar();
		Target t = target();
		boolean allowLl1Opts = g != null && !g.tool.force_atn;
		boolean doVerifiedLl1 = allowLl1Opts && t.supportsVerifiedLL1Consume() && g.decisionLOOK != null;
		boolean doDeferredSync = allowLl1Opts && t.supportsDeferredChoiceSync() && g.decisionLOOK != null && g.atn != null;
		boolean doCompactTwoAlt = allowLl1Opts && t.supportsCompactTwoAltSwitch();
		boolean fusedDeferred = t.supportsFusedDeferredAltEntry();

		optimizeOps(function.code, function, g, doVerifiedLl1, doDeferredSync, doCompactTwoAlt, fusedDeferred);
		if (t.supportsCompactAltBlocks()) {
			markCompactAltBlocks(function);
		}
	}

	private void optimizeOps(List<SrcOp> ops,
							 RuleFunction function,
							 Grammar g,
							 boolean doVerifiedLl1,
							 boolean doDeferredSync,
							 boolean doCompactTwoAlt,
							 boolean fusedDeferred)
	{
		if (ops == null) {
			return;
		}
		for (int i = 0, n = ops.size(); i < n; i++) {
			SrcOp op = ops.get(i);
			if (op instanceof CodeBlockForAlt) {
				if (op instanceof CodeBlockForOuterMostAlt) {
					assignOuterAltEntryKind((CodeBlockForOuterMostAlt) op, fusedDeferred);
				}
				optimizeOps(((CodeBlockForAlt) op).ops, function, g,
					doVerifiedLl1, doDeferredSync, doCompactTwoAlt, fusedDeferred);
			}
			else if (op instanceof Choice) {
				Choice choice = (Choice) op;
				if (doCompactTwoAlt && choice.getClass() == AltBlock.class) {
					AltBlock ab = (AltBlock) choice;
					if (ab.alts != null && ab.alts.size() == 2
							&& ab.label == null
							&& (ab.preamble == null || ab.preamble.isEmpty())) {
						ab.compactTwoAlt = true;
						if (ab.deferredRule == null && ab.deferredLeftRecRule == null) {
							function.hasLookaheadBlock = true;
						}
					}
				}
				if ((doVerifiedLl1 || doDeferredSync)
						&& choice.decision >= 0 && choice.decision < g.decisionLOOK.size()) {
					IntervalSet[] altLookSets = g.decisionLOOK.get(choice.decision);
					if (altLookSets != null && choice.alts != null) {
						if (choice instanceof LL1AltBlock) {
							LL1AltBlock ll1 = (LL1AltBlock) choice;
							if (ll1.deferredRule == null && ll1.label == null
									&& (ll1.preamble == null || ll1.preamble.isEmpty())) {
								if (doDeferredSync && isEligibleForDeferredChoiceSync(ll1, altLookSets, g, getLl1Analyzer(g.atn))) {
									ll1.deferredSync = true;
								}
								if (doVerifiedLl1) {
									int limit = Math.min(ll1.alts.size(), altLookSets.length);
									for (int a = 0; a < limit; a++) {
										tryMarkVerifiedLL1FirstMatch(ll1.alts.get(a), altLookSets[a]);
									}
								}
							}
						}
						else if (doVerifiedLl1 && choice instanceof LL1OptionalBlockSingleAlt) {
							LL1OptionalBlockSingleAlt opt = (LL1OptionalBlockSingleAlt) choice;
							if (opt.getSingleTokenMatch() == null && opt.label == null
									&& isOnlyLookaheadCapture(opt.preamble)
									&& opt.alts.size() == 1 && altLookSets.length >= 1) {
								tryMarkVerifiedLL1FirstMatch(opt.alts.get(0), altLookSets[0]);
							}
						}
						else if (doVerifiedLl1 && choice instanceof LL1StarBlockSingleAlt) {
							LL1StarBlockSingleAlt star = (LL1StarBlockSingleAlt) choice;
							if (star.getSingleTokenMatch() == null && star.label == null
									&& isOnlyLookaheadCapture(star.preamble)
									&& isOnlyLookaheadCapture(star.iteration)
									&& star.alts.size() == 1 && altLookSets.length >= 1) {
								tryMarkVerifiedLL1FirstMatch(star.alts.get(0), altLookSets[0]);
							}
						}
					}
				}
				if (choice.alts != null) {
					for (CodeBlockForAlt alt : choice.alts) {
						if (alt != null) {
							if (alt instanceof CodeBlockForOuterMostAlt) {
								assignOuterAltEntryKind((CodeBlockForOuterMostAlt) alt, fusedDeferred);
							}
							optimizeOps(alt.ops, function, g,
								doVerifiedLl1, doDeferredSync, doCompactTwoAlt, fusedDeferred);
						}
					}
				}
			}
		}
	}

	private static void assignOuterAltEntryKind(CodeBlockForOuterMostAlt oa, boolean fusedDeferred) {
		if (oa.mergedOuterAlt1) {
			oa.entryKind = OuterAltEntryKind.MERGED_ALT1;
		}
		else if (oa.deferredAltBlock) {
			if (oa.fusedDeferredSwap) {
				oa.entryKind = OuterAltEntryKind.DEFERRED_ALT_FUSED;
			}
			else if (oa.altLabel != null) {
				oa.entryKind = fusedDeferred
					? OuterAltEntryKind.DEFERRED_ALT_LABELED_TERNARY
					: OuterAltEntryKind.DEFERRED_ALT_LABELED;
			}
			else {
				oa.entryKind = OuterAltEntryKind.DEFERRED_ALT_BASE;
			}
		}
		else if (oa.deferredLeftRec) {
			oa.entryKind = OuterAltEntryKind.DEFERRED_LEFT_REC;
		}
		else if (oa.deferredRule != null) {
			if (oa.fusedDeferredSwap) {
				oa.entryKind = OuterAltEntryKind.DEFERRED_SYNC_FUSED;
			}
			else if (fusedDeferred) {
				oa.entryKind = oa.altLabel != null
					? OuterAltEntryKind.DEFERRED_SYNC_LABELED_FUSED
					: OuterAltEntryKind.DEFERRED_SYNC_BASE_FUSED;
			}
			else {
				oa.entryKind = OuterAltEntryKind.DEFERRED_SYNC_LEGACY;
			}
		}
		else if (oa.directInit) {
			oa.entryKind = OuterAltEntryKind.DIRECT_INIT;
		}
		else {
			oa.entryKind = OuterAltEntryKind.STANDARD;
		}
	}

	/**
	 * Verifies that a non-deferred exact {@link LL1AltBlock} is a strictly
	 * non-nullable {@link ATNState#BLOCK_START} whose case lookahead union
	 * equals {@code atn.nextTokens(state)} exactly (guaranteeing that any
	 * {@code switch}/{@code if} hit belongs to {@code nextTokens(state)} and
	 * any miss triggers {@code syncRecover}) and contains no abrupt
	 * control-flow operations that could interact with the {@code for (;;)}
	 * retry wrapper.
	 *
	 * <p>Locked in P1.5: deferred choice sync is strictly limited to exact
	 * non-nullable {@link LL1AltBlock} choices and must never be extended to
	 * star, plus, optional ({@code LL1OptionalBlock}), or epsilon blocks.</p>
	 */
	private static boolean isEligibleForDeferredChoiceSync(LL1AltBlock ll1, IntervalSet[] altLookSets, Grammar g) {
		return isEligibleForDeferredChoiceSync(ll1, altLookSets, g, LL1Analyzer.createSingleThreaded(g.atn));
	}

	private static boolean isEligibleForDeferredChoiceSync(LL1AltBlock ll1,
														   IntervalSet[] altLookSets,
														   Grammar g,
														   LL1Analyzer analyzer) {
		if (ll1.getClass() != LL1AltBlock.class
				|| ll1.stateNumber < 0 || ll1.stateNumber >= g.atn.states.size()) {
			return false;
		}
		int numAlts = ll1.alts.size();
		if (numAlts == 0 || altLookSets.length < numAlts) {
			return false;
		}
		ATNState state = g.atn.states.get(ll1.stateNumber);
		if (!(state instanceof BlockStartState) || state.getStateType() != ATNState.BLOCK_START) {
			return false;
		}
		// Validate lookahead sets and control-flow actions before any ATN traversal.
		IntervalSet unionLook = new IntervalSet();
		for (int i = 0; i < numAlts; i++) {
			IntervalSet look = altLookSets[i];
			if (look == null || look.isNil() || look.contains(Token.EPSILON)
					|| containsControlFlowAction(ll1.alts.get(i))) {
				return false;
			}
			unionLook.addAll(look);
		}
		BlockStartState bss = (BlockStartState) state;
		if (!allAltsImmediatelyConsumeTerminal(bss)
				&& analyzer.LOOK(bss, bss.endState, PredictionContext.EMPTY_LOCAL).contains(Token.EPSILON)) {
			return false;
		}
		IntervalSet nextTokens = getNextTokensCached(state, analyzer);
		if (nextTokens.isNil() || nextTokens.contains(Token.EPSILON)) {
			return false;
		}
		return unionLook.equals(nextTokens);
	}

	/**
	 * Returns {@code true} only when every alternative edge out of {@code bss}
	 * immediately consumes a non-epsilon terminal transition (proving the block
	 * cannot derive {@link Token#EPSILON} without walking {@code LOOK(bss, bss.endState)}).
	 */
	private static boolean allAltsImmediatelyConsumeTerminal(BlockStartState bss) {
		int n = bss.getNumberOfTransitions();
		if (n == 0) {
			return false;
		}
		ATNState endState = bss.endState;
		for (int i = 0; i < n; i++) {
			Transition edge = bss.transition(i);
			if (!edge.isEpsilon()) {
				continue;
			}
			if (edge.getClass() != EpsilonTransition.class
					|| !isImmediateTerminalStart(edge.target, endState)) {
				return false;
			}
		}
		return true;
	}

	private static boolean isImmediateTerminalStart(ATNState altStart, ATNState endState) {
		if (altStart == null || altStart == endState || altStart instanceof RuleStopState) {
			return false;
		}
		int altEdges = altStart.getNumberOfTransitions();
		if (altEdges == 0) {
			return false;
		}
		for (int j = 0; j < altEdges; j++) {
			if (altStart.transition(j).isEpsilon()) {
				return false;
			}
		}
		return true;
	}

	private static boolean containsControlFlowAction(SrcOp op) {
		if (op == null) {
			return false;
		}
		if (op instanceof ThrowNoViableAlt) {
			return true;
		}
		if (op instanceof Action) {
			Action act = (Action) op;
			if (act.chunks != null) {
				for (ActionChunk chunk : act.chunks) {
					if (chunk instanceof ActionText) {
						String txt = ((ActionText) chunk).text;
						if (txt != null && (JavaIdentifierScanner.containsIdentifier(txt, "throw")
								|| JavaIdentifierScanner.containsIdentifier(txt, "return")
								|| JavaIdentifierScanner.containsIdentifier(txt, "break")
								|| JavaIdentifierScanner.containsIdentifier(txt, "continue"))) {
							return true;
						}
					}
					else if (chunk instanceof ActionTemplate) {
						return true;
					}
				}
			}
			return false;
		}
		if (op instanceof CodeBlockForAlt) {
			CodeBlockForAlt blk = (CodeBlockForAlt) op;
			if (blk.preamble != null) {
				for (SrcOp p : blk.preamble) {
					if (containsControlFlowAction(p)) {
						return true;
					}
				}
			}
			if (blk.ops != null) {
				for (SrcOp child : blk.ops) {
					if (containsControlFlowAction(child)) {
						return true;
					}
				}
			}
			return false;
		}
		if (op instanceof Choice) {
			Choice c = (Choice) op;
			if (c.alts != null) {
				for (CodeBlockForAlt alt : c.alts) {
					if (containsControlFlowAction(alt)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private static boolean isOnlyLookaheadCapture(List<SrcOp> ops) {
		return ops != null && ops.size() == 1 && ops.get(0) instanceof CaptureNextTokenType;
	}

	private static void tryMarkVerifiedLL1FirstMatch(CodeBlockForAlt alt, IntervalSet verifiedLook) {
		if (alt == null || verifiedLook == null || verifiedLook.isNil() || verifiedLook.getMinElement() <= 0) {
			return;
		}
		boolean crossedOuterAlt = false;
		SrcOp cur = alt;
		while (cur instanceof CodeBlockForAlt) {
			if (cur instanceof CodeBlockForOuterMostAlt) {
				CodeBlockForOuterMostAlt oa = (CodeBlockForOuterMostAlt) cur;
				if (oa.deferredRule != null || oa.deferredAltBlock || oa.deferredLeftRec) {
					return;
				}
				crossedOuterAlt = true;
			}
			CodeBlockForAlt blk = (CodeBlockForAlt) cur;
			if ((blk.preamble != null && !blk.preamble.isEmpty()) || blk.ops == null) {
				return;
			}
			SrcOp first = null;
			for (int i = 0, n = blk.ops.size(); i < n; i++) {
				SrcOp op = blk.ops.get(i);
				if (op != null) {
					first = op;
					break;
				}
			}
			if (first == null) {
				return;
			}
			cur = first;
		}
		if (cur.getClass() == MatchToken.class) {
			MatchToken mt = (MatchToken) cur;
			if (!mt.isEOF && mt.ttype > 0
					&& verifiedLook.size() == 1
					&& verifiedLook.getMinElement() == mt.ttype) {
				mt.verifiedLL1 = true;
			}
		}
		else if (!crossedOuterAlt && cur.getClass() == MatchSet.class) {
			// MatchSet emits unchecked _consume(state); only allow when no
			// enterOuterAlt() call intervened between LL(1) dispatch and match.
			MatchSet ms = (MatchSet) cur;
			if (!ms.setContainsEOF
					&& ms.ast != null && ms.ast.atnState != null
					&& ms.ast.atnState.getNumberOfTransitions() > 0
					&& ms.ast.atnState.transition(0) instanceof SetTransition) {
				IntervalSet matchSet = ((SetTransition) ms.ast.atnState.transition(0)).set;
				if (verifiedLook.subtract(matchSet).isNil()) {
					ms.verifiedLL1 = true;
				}
			}
		}
	}

	private void markCompactAltBlocks(RuleFunction function) {
		boolean hasAfter = function.namedActions != null && function.namedActions.containsKey("after");
		boolean hasPostamble = function.postamble != null && !function.postamble.isEmpty();
		if (function.code.size() == 1) {
			SrcOp root = function.code.get(0);
			if (root instanceof CodeBlockForAlt) {
				markCompactCodeBlock((CodeBlockForAlt) root, !hasAfter && !hasPostamble);
			}
			else if (root instanceof Choice) {
				markCompactChoice((Choice) root);
			}
			return;
		}
		for (SrcOp op : function.code) {
			if (op instanceof Choice) {
				markCompactChoice((Choice) op);
			}
			else if (op instanceof CodeBlockForAlt) {
				markCompactCodeBlock((CodeBlockForAlt) op, false);
			}
		}
	}

	private void markCompactChoice(Choice choice) {
		if (choice.alts == null || choice.alts.isEmpty()) {
			return;
		}
		boolean altsBraced;
		if (choice instanceof LL1OptionalBlockSingleAlt
				|| choice instanceof LL1StarBlockSingleAlt
				|| choice instanceof LL1PlusBlockSingleAlt
				|| choice instanceof StarBlock) {
			altsBraced = true;
		}
		else if (choice instanceof OptionalBlock || choice instanceof PlusBlock) {
			altsBraced = choice.alts.size() == 1;
		}
		else if (choice instanceof LL1AltBlock) {
			LL1AltBlock ll1 = (LL1AltBlock) choice;
			altsBraced = ll1.altTests != null && !ll1.altTests.isEmpty();
		}
		else if (choice.getClass() == AltBlock.class) {
			altsBraced = ((AltBlock) choice).compactTwoAlt;
		}
		else {
			altsBraced = false;
		}
		for (CodeBlockForAlt alt : choice.alts) {
			if (alt != null) {
				markCompactCodeBlock(alt, altsBraced);
			}
		}
	}

	private void markCompactCodeBlock(CodeBlockForAlt blk, boolean alreadyBraced) {
		boolean noLocals = blk.locals == null || blk.locals.isEmpty();
		boolean noPreamble = blk.preamble == null || blk.preamble.isEmpty();
		if (noLocals && (alreadyBraced || (noPreamble && isLocalDeclFree(blk)))) {
			blk.omitBraces = true;
		}
		if (blk.ops == null || blk.ops.isEmpty()) {
			return;
		}
		if (noLocals && noPreamble) {
			SrcOp sole = null;
			int nonNullCount = 0;
			for (int i = 0, n = blk.ops.size(); i < n; i++) {
				SrcOp op = blk.ops.get(i);
				if (op != null) {
					sole = op;
					nonNullCount++;
					if (nonNullCount > 1) {
						break;
					}
				}
			}
			if (nonNullCount == 1 && sole instanceof CodeBlockForAlt) {
				markCompactCodeBlock((CodeBlockForAlt) sole, alreadyBraced || !blk.omitBraces);
				return;
			}
		}
		for (int i = 0, n = blk.ops.size(); i < n; i++) {
			SrcOp op = blk.ops.get(i);
			if (op instanceof Choice) {
				markCompactChoice((Choice) op);
			}
			else if (op instanceof CodeBlockForAlt) {
				markCompactCodeBlock((CodeBlockForAlt) op, false);
			}
		}
	}

	private static boolean isLocalDeclFree(CodeBlockForAlt blk) {
		if (blk.ops == null || blk.ops.isEmpty()) {
			return true;
		}
		for (int i = 0, n = blk.ops.size(); i < n; i++) {
			SrcOp op = blk.ops.get(i);
			if (op == null) {
				continue;
			}
			if (op instanceof CodeBlockForAlt) {
				CodeBlockForAlt nested = (CodeBlockForAlt) op;
				if ((nested.locals != null && !nested.locals.isEmpty())
						|| (nested.preamble != null && !nested.preamble.isEmpty())
						|| !isLocalDeclFree(nested)) {
					return false;
				}
			}
			else if (op instanceof AltBlock) {
				AltBlock ab = (AltBlock) op;
				if (ab.deferredRule != null || ab.deferredLeftRecRule != null) {
					return false;
				}
			}
			else if (!(op instanceof Choice
					|| op instanceof InvokeRule
					|| op instanceof MatchToken // includes MatchSet and Wildcard
					|| op instanceof SemPred
					|| op instanceof AddToLabelList
					|| op instanceof CaptureNextToken
					|| op instanceof CaptureNextTokenType
					|| op instanceof Sync
					|| op instanceof ThrowNoViableAlt)) {
				return false;
			}
		}
		return true;
	}

	void populateFlatActions(Lexer lexer) {
		if (!target().supportsFlatActionAndSempredDispatch()
				|| lexer.actionFuncs == null || lexer.actionFuncs.isEmpty()) {
			return;
		}
		TreeMap<Integer, FlatActionCase> byIndex = new TreeMap<Integer, FlatActionCase>();
		for (RuleActionFunction raf : lexer.actionFuncs.values()) {
			for (Map.Entry<Integer, Action> entry : raf.actions.entrySet()) {
				Integer idx = entry.getKey();
				if (idx == null || byIndex.containsKey(idx)) {
					return;
				}
				byIndex.put(idx, new FlatActionCase(factory(), idx, entry.getValue()));
			}
		}
		if (!byIndex.isEmpty()) {
			lexer.flatActions = new ArrayList<FlatActionCase>(byIndex.values());
		}
	}

	void populateFlatSempreds(Recognizer recog, boolean isLexer) {
		if (!isLexer) {
			populateAllowListedSempredTexts(recog);
		}
		if (!target().supportsFlatActionAndSempredDispatch()
				|| recog.sempredFuncs == null || recog.sempredFuncs.isEmpty()) {
			return;
		}
		TreeMap<Integer, FlatSempredCase> byIndex = new TreeMap<Integer, FlatSempredCase>();
		TreeMap<Integer, FlatSempredHelper> helpersByIndex = new TreeMap<Integer, FlatSempredHelper>();
		OutputModelController.ActionRefs refs = new OutputModelController.ActionRefs();
		for (RuleSempredFunction rsf : recog.sempredFuncs.values()) {
			for (Map.Entry<Integer, Action> entry : rsf.actions.entrySet()) {
				Integer idx = entry.getKey();
				if (idx == null || byIndex.containsKey(idx)) {
					return;
				}
				Action act = entry.getValue();
				refs.reset();
				if (!isLexer && act != null) {
					analyzeActionChunks(act.chunks, refs);
				}
				boolean needsTypedCtx = refs.referencesLocalCtx;
				if (needsTypedCtx && refs.referencesPredIndex) {
					return;
				}
				String helperCtxType = needsTypedCtx ? rsf.ctxType : "RuleContext";
				byIndex.put(idx, new FlatSempredCase(factory(), idx, helperCtxType, needsTypedCtx, needsTypedCtx, needsTypedCtx ? null : act));
				if (needsTypedCtx) {
					helpersByIndex.put(idx, new FlatSempredHelper(factory(), idx, helperCtxType, act));
				}
			}
		}
		if (!byIndex.isEmpty()) {
			recog.flatSempreds = new ArrayList<FlatSempredCase>(byIndex.values());
			if (!helpersByIndex.isEmpty()) {
				recog.flatSempredHelpers = new ArrayList<FlatSempredHelper>(helpersByIndex.values());
			}
		}
	}

	/**
	 * Populates {@link Recognizer#allowListedSempredTexts} strictly for Java
	 * parser grammars containing at least one semantic predicate matching the
	 * runtime's closed P0.5 allow-list, avoiding any generated code overhead
	 * for grammars without allow-listed predicates.
	 */
	private void populateAllowListedSempredTexts(Recognizer recog) {
		// C3 target isolation: non-Java targets never emit getSempredText and
		// inherit Recognizer.getSempredText(...) == null, keeping cross-stage
		// predicate deduplication disabled for non-Java recognizers.
		if (!(target() instanceof JavaTarget)) {
			return;
		}
		Grammar g = grammar();
		if (g == null || g.sempreds == null || g.sempreds.isEmpty()) {
			return;
		}
		TreeMap<Integer, Recognizer.SempredTextEntry> entries = new TreeMap<Integer, Recognizer.SempredTextEntry>();
		for (Rule r : g.rules.values()) {
			if (r == null || r.actions == null) {
				continue;
			}
			for (ActionAST a : r.actions) {
				if (a instanceof PredAST) {
					PredAST p = (PredAST) a;
					Integer predIndex = g.sempreds.get(p);
					String text = p.getText();
					if (predIndex != null && text != null
							&& PredicateAllowListMatcher.isAllowListed(text)) {
						String lit = target().getTargetStringLiteralFromString(text, true);
						entries.put(predIndex, new Recognizer.SempredTextEntry(r.index, predIndex, lit));
					}
				}
			}
		}
		if (!entries.isEmpty()) {
			recog.allowListedSempredTexts = new ArrayList<Recognizer.SempredTextEntry>(entries.values());
		}
	}

	/**
	 * Exhaustively classifies all 31 {@link ActionChunk} subclasses to
	 * determine whether a semantic predicate references raw parser context
	 * identifiers (requiring a typed context helper) or {@code predIndex}
	 * (prohibiting outlining without a {@code predIndex} parameter).
	 */
	static void analyzeActionChunks(List<ActionChunk> chunks, OutputModelController.ActionRefs refs) {
		if (chunks == null) {
			return;
		}
		for (ActionChunk chunk : chunks) {
			if (chunk == null) {
				continue;
			}
			if (chunk instanceof ActionText) {
				String text = ((ActionText) chunk).text;
				if (!refs.referencesLocalCtx && JavaIdentifierScanner.referencesParserContext(text, true)) {
					refs.referencesLocalCtx = true;
				}
				if (!refs.referencesPredIndex && JavaIdentifierScanner.containsIdentifier(text, "predIndex")) {
					refs.referencesPredIndex = true;
				}
			}
			else if (chunk instanceof ThisRulePropertyRef_parser
					|| chunk instanceof RulePropertyRef_parser
					|| chunk instanceof NonLocalAttrRef) {
				// Generates `this` or `getInvokingContext(...)`: never touches _localctx or predIndex.
			}
			else if (chunk instanceof SetNonLocalAttr) {
				// Must be checked BEFORE SetAttr (SetNonLocalAttr extends SetAttr).
				analyzeActionChunks(((SetNonLocalAttr) chunk).rhsChunks, refs);
			}
			else if (chunk instanceof SetAttr) {
				refs.referencesLocalCtx = true;
				analyzeActionChunks(((SetAttr) chunk).rhsChunks, refs);
			}
			else if (chunk instanceof ArgRef
					|| chunk instanceof LocalRef
					|| chunk instanceof RetValueRef
					|| chunk instanceof TokenRef
					|| chunk instanceof LabelRef
					|| chunk instanceof TokenPropertyRef
					|| chunk instanceof RulePropertyRef) {
				refs.referencesLocalCtx = true;
			}
			else if (chunk instanceof ActionTemplate) {
				refs.referencesLocalCtx = true;
				refs.referencesPredIndex = true;
			}
			else {
				refs.referencesLocalCtx = true;
				refs.referencesPredIndex = true;
			}
		}
	}
}
