/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Codegen AST node for a zero-or-more ({@code *}) subrule.
 * The constructor stores the loop label, loop-back state, decision,
 * and a compact single-token candidate when the target allows it.
 */
public class StarBlock extends Loop {
	/**
	 * Target label of this loop, from {@code Target.getLoopLabel}.
	 */
	public String loopLabel;
	private final MatchToken candidateSingleTokenMatch;

	/**
	 * Optional direct precedence-switch descriptor populated by
	 * {@code JavaPrecedenceSwitchOptimizer} for eligible left-recursive
	 * operator loops when {@link org.antlr.v4.codegen.Target#supportsDirectPrecedenceSwitch()}
	 * is enabled. When non-null, {@link #alts} directly holds the inner
	 * {@link AltBlock}'s alternatives.
	 *
	 * @since 4.13.2.24
	 */
	public DirectPrecSwitch directPrecSwitch;

	/**
	 * Non-null when every arm of {@link #directPrecSwitch} shares an identical
	 * unlabeled {@code pushNewRecursionContext} prologue hoisted strictly after
	 * {@code _syncPredict} and before {@code switch (_alt)}.
	 *
	 * @since 4.13.2.25
	 */
	public String hoistedRecRuleName;

	/**
	 * Context struct name paired with {@link #hoistedRecRuleName}.
	 *
	 * @since 4.13.2.25
	 */
	public String hoistedRecCtxType;

	/**
	 * Metadata for a single {@code switch (LA(1))} case arm inside a direct
	 * precedence switch.
	 *
	 * @since 4.13.2.24
	 */
	public static final class PrecCase {
		/**
		 * Target token labels matched by this precedence-switch case.
		 */
		public final List<String> tokenNames;
		/**
		 * Minimum operator precedence required to enter {@link #altNum}.
		 */
		public final int prec;
		/**
		 * 1-based inner alternative number selected when this case matches.
		 */
		public final int altNum;

		/**
		 * Creates a precedence-switch case arm descriptor.
		 *
		 * @param tokenNames target-formatted token labels matched by this case arm
		 * @param prec minimum operator precedence required to enter {@code altNum}
		 * @param altNum 1-based inner alternative number selected on match
		 */
		public PrecCase(List<String> tokenNames, int prec, int altNum) {
			this.tokenNames = Collections.unmodifiableList(new ArrayList<String>(tokenNames));
			this.prec = prec;
			this.altNum = altNum;
		}
	}

	/**
	 * Descriptor for a statically proven left-recursive direct precedence
	 * switch replacing paired {@code _syncPredict} calls on the hot path.
	 *
	 * @since 4.13.2.24
	 */
	public static final class DirectPrecSwitch {
		/**
		 * ATN decision index of the enclosing precedence star loop.
		 */
		public final int outerDecision;
		/**
		 * Continue alternative number of the star loop.
		 */
		public final int continueAlt;
		/**
		 * ATN state number of the inner operator alternative block.
		 */
		public final int innerStateNumber;
		/**
		 * ATN decision index of the inner operator alternative block.
		 */
		public final int innerDecision;
		/**
		 * Ordered case arms mapping disjoint operator tokens to precedence guards.
		 */
		public final List<PrecCase> cases;
		private final short[] ll1Table;
		/**
		 * Ordered colliding-operator {@code LA(2)} arms for table-backed bounded
		 * {@code LL(2)} precedence switches (empty for standard {@code LL(1)} switches).
		 *
		 * @since 4.13.2.25
		 */
		public final List<DirectLL2Switch.CollisionArm> ll2Arms;

		/**
		 * Creates a direct precedence-switch descriptor for an eligible
		 * left-recursive operator {@link StarBlock}.
		 *
		 * @param outerDecision ATN decision index of the enclosing precedence star loop
		 * @param continueAlt continue alternative number of the star loop
		 * @param innerStateNumber ATN state number of the inner operator {@link AltBlock}
		 * @param innerDecision ATN decision index of the inner operator {@link AltBlock}
		 * @param cases ordered case arms mapping disjoint operator tokens to precedence guards
		 */
		public DirectPrecSwitch(int outerDecision,
								int continueAlt,
								int innerStateNumber,
								int innerDecision,
								List<PrecCase> cases)
		{
			this(outerDecision, continueAlt, innerStateNumber, innerDecision,
				cases, null, Collections.<DirectLL2Switch.CollisionArm>emptyList());
		}

		/**
		 * Creates a closed-world table-backed direct precedence-switch descriptor
		 * with optional strictly positive {@code LA(2)} collision handlers.
		 *
		 * @param outerDecision ATN decision index of the enclosing precedence star loop
		 * @param continueAlt continue alternative number of the star loop
		 * @param innerStateNumber ATN state number of the inner operator {@link AltBlock}
		 * @param innerDecision ATN decision index of the inner operator {@link AltBlock}
		 * @param cases ordered case arms (empty when {@code ll1Table} is supplied)
		 * @param ll1Table closed-world packed table ({@code (prec << 8) | altNum},
		 *                 {@code 0} for non-operators, {@code -1} for {@code LA(2)} collisions),
		 *                 or {@code null} for switch-based emission
		 * @param ll2Arms strictly positive {@code LA(2)} handlers for {@code -1} entries
		 * @since 4.13.2.25
		 */
		public DirectPrecSwitch(int outerDecision,
								int continueAlt,
								int innerStateNumber,
								int innerDecision,
								List<PrecCase> cases,
								short[] ll1Table,
								List<DirectLL2Switch.CollisionArm> ll2Arms)
		{
			this.outerDecision = outerDecision;
			this.continueAlt = continueAlt;
			this.innerStateNumber = innerStateNumber;
			this.innerDecision = innerDecision;
			this.cases = Collections.unmodifiableList(new ArrayList<PrecCase>(cases));
			this.ll1Table = ll1Table != null ? ll1Table.clone() : null;
			this.ll2Arms = ll2Arms != null && !ll2Arms.isEmpty()
				? Collections.unmodifiableList(new ArrayList<DirectLL2Switch.CollisionArm>(ll2Arms))
				: Collections.<DirectLL2Switch.CollisionArm>emptyList();
		}

		/**
		 * Returns {@code true} when this descriptor emits a closed-world static
		 * {@code short[]} lookup table rather than an inline {@code switch}.
		 *
		 * @return {@code true} when table-backed dispatch is enabled
		 * @since 4.13.2.25
		 */
		public boolean hasLl1Table() {
			return ll1Table != null;
		}

		/**
		 * Returns the length of the closed-world {@code short[]} lookup table,
		 * or {@code 0} when switch-based emission is used.
		 *
		 * @return table length in entries
		 * @since 4.13.2.25
		 */
		public int getLl1TableLength() {
			return ll1Table != null ? ll1Table.length : 0;
		}

		/**
		 * Returns the packed table entry for token type {@code index}.
		 *
		 * @param index non-negative token type index
		 * @return packed {@code (prec << 8) | altNum}, {@code 0}, or {@code -1}
		 * @since 4.13.2.25
		 */
		public short getLl1TableEntry(int index) {
			return ll1Table[index];
		}
	}

	/**
	 * Stores the loop label, loop-back state, decision, and a single-token
	 * candidate when ATN forcing is off and the target allows a compact star.
	 *
	 * @param factory output-model factory building this loop
	 * @param blkOrEbnfRootAST {@code *} subrule root
	 * @param alts code blocks for the loop alternatives
	 */
	public StarBlock(OutputModelFactory factory,
					 GrammarAST blkOrEbnfRootAST,
					 List<CodeBlockForAlt> alts)
	{
		super(factory, blkOrEbnfRootAST, alts);
		loopLabel = factory.getTarget().getLoopLabel(blkOrEbnfRootAST);
		StarLoopEntryState star = (StarLoopEntryState)blkOrEbnfRootAST.atnState;
		loopBackStateNumber = star.loopBackState.stateNumber;
		decision = star.decision;
		// Keep raw adaptivePredict loop when force_atn is active for diagnostics/tests.
		candidateSingleTokenMatch = !factory.getGrammar().tool.force_atn
				&& factory.getGenerator().getTarget().supportsCompactSingleTokenStarLoop()
			? extractSingleTokenMatch(alts)
			: null;
	}

	/**
	 * Returns the single unlabeled non-EOF {@link MatchToken} when this star
	 * block has no extra iteration ops and can be emitted as a compact
	 * {@code _matchStarPredict(...)} call.
	 *
	 * @return the single token match, or {@code null} when the compact form does not apply
	 */
	public MatchToken getSingleTokenMatch() {
		if (candidateSingleTokenMatch != null && (iteration == null || iteration.isEmpty())) {
			return candidateSingleTokenMatch;
		}
		return null;
	}
}
