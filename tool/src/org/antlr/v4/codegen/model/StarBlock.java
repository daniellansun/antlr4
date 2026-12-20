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

public class StarBlock extends Loop {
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
	 * Metadata for a single {@code switch (LA(1))} case arm inside a direct
	 * precedence switch.
	 *
	 * @since 4.13.2.24
	 */
	public static final class PrecCase {
		public final List<String> tokenNames;
		public final int prec;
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
		public final int outerDecision;
		public final int continueAlt;
		public final int innerStateNumber;
		public final int innerDecision;
		public final List<PrecCase> cases;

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
			this.outerDecision = outerDecision;
			this.continueAlt = continueAlt;
			this.innerStateNumber = innerStateNumber;
			this.innerDecision = innerDecision;
			this.cases = Collections.unmodifiableList(new ArrayList<PrecCase>(cases));
		}
	}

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
	 */
	public MatchToken getSingleTokenMatch() {
		if (candidateSingleTokenMatch != null && (iteration == null || iteration.isEmpty())) {
			return candidateSingleTokenMatch;
		}
		return null;
	}
}
