/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.automata;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.TerminalAST;

import java.util.List;

/**
 * Builds an ATN subgraph for each grammar construct and links the fragments together.
 */
public interface ATNFactory {
	/** A pair of states pointing to the left/right (start and end) states of a
	 *  state submachine.  Used to build ATNs.
	 */
	public static class Handle {
		/**
		 * Start state of this ATN fragment.
		 */
		public ATNState left;
		/**
		 * End state of this ATN fragment.
		 */
		public ATNState right;

		/**
		 * Creates a ATN fragment from {@code left}, {@code right}.
		 *
		 * @param left start state of the fragment
		 * @param right end state of the fragment
		 */
		public Handle(ATNState left, ATNState right) {
			this.left = left;
			this.right = right;
		}

		/**
		 * Returns the debug text of this ATN fragment.
		 *
		 * @return the debug text of this ATN fragment
		 */
		@Override
		public String toString() {
			return "("+left+","+right+")";
		}
	}

	/**
	 * Builds the ATN for the grammar this factory was given.
	 *
	 * @return the resulting {@code ATN}
	 */
	@NotNull
	ATN createATN();

	/**
	 * Names the rule whose states are about to be built, so new states can be attributed to it.
	 *
	 * @param name the name
	 */
	void setCurrentRuleName(@NotNull String name);

	/**
	 * Records the 1-based outer alternative currently being built.
	 *
	 * @param alt alternative being built
	 */
	void setCurrentOuterAlt(int alt);

	/**
	 * Wraps the block fragment {@code blk} as rule {@code name} and links it from the rule start state.
	 *
	 * @param ruleAST rule AST being entered or finished
	 * @param name the name
	 * @param blk ATN fragment for the quantified element
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle rule(@NotNull GrammarAST ruleAST, @NotNull String name, @NotNull Handle blk);

	/**
	 * Allocates an ATN state with no associated grammar node.
	 *
	 * @return the resulting {@code ATNState}
	 */
	@NotNull
	ATNState newState();

	/**
	 * Marks {@code t} as the target of a single-element label.
	 *
	 * @param t the {@code Handle} value
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle label(@NotNull Handle t);

	/**
	 * Marks {@code t} as the target of a list label.
	 *
	 * @param t the {@code Handle} value
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle listLabel(@NotNull Handle t);

	/**
	 * Builds the ATN fragment that matches the token named by {@code node}.
	 *
	 * @param node grammar AST node for this construct
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle tokenRef(@NotNull TerminalAST node);

	/**
	 * Builds the ATN fragment for a set of {@code alts}, complemented when {@code invert} is set.
	 *
	 * @param associatedAST grammar node associated with the wildcard or set
	 * @param alts elements or alternatives to link
	 * @param invert whether the set is complemented
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle set(@NotNull GrammarAST associatedAST, @NotNull List<GrammarAST> alts, boolean invert);

	/**
	 * Builds the ATN fragment for a lexer character-set literal.
	 *
	 * @param charSetAST character-set literal to match
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle charSetLiteral(@NotNull GrammarAST charSetAST);

	/**
	 * Builds the ATN fragment for the character range from {@code a} through {@code b}.
	 *
	 * @param a first endpoint of a character range
	 * @param b second endpoint of a character range
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle range(@NotNull GrammarAST a, @NotNull GrammarAST b);

	/** For a non-lexer, just build a simple token reference atom.
	 *  For a lexer, a string is a sequence of char to match.  That is,
	 *  "fog" is treated as 'f' 'o' 'g' not as a single transition in
	 *  the DFA.  Machine== o-'f'-&gt;o-'o'-&gt;o-'g'-&gt;o and has n+1 states
	 *  for n characters.
	 *
	 * @param stringLiteralAST string-literal node to match
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle stringLiteral(@NotNull TerminalAST stringLiteralAST);

	/** For reference to rule r, build
	 *
	 *  o-e-&gt;(r)  o
	 *
	 *  where (r) is the start of rule r and the trailing o is not linked
	 *  to from rule ref state directly (it's done thru the transition(0)
	 *  RuleClosureTransition.
	 *
	 *  If the rule r is just a list of tokens, it's block will be just
	 *  a set on an edge o-&gt;o-&gt;o-set-&gt;o-&gt;o-&gt;o, could inline it rather than doing
	 *  the rule reference, but i'm not doing this yet as I'm not sure
	 *  it would help much in the ATN-&gt;DFA construction.
	 *
	 *  TODO add to codegen: collapse alt blks that are sets into single matchSet
	 * @param node rule reference AST node
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle ruleRef(@NotNull GrammarAST node);

	/** From an empty alternative build Grip o-e-&gt;o
	 *
	 * @param node grammar AST node for this construct
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle epsilon(@NotNull GrammarAST node);

	/** Build what amounts to an epsilon transition with a semantic
	 *  predicate action.  The pred is a pointer into the AST of
	 *  the SEMPRED token.
	 *
	 * @param pred semantic predicate
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle sempred(@NotNull PredAST pred);

	/** Build what amounts to an epsilon transition with an action.
	 *  The action goes into ATN though it is ignored during analysis.
	 *
	 * @param action action text or action AST
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle action(@NotNull ActionAST action);

	/**
	 * Builds an epsilon transition that carries the action text {@code action}.
	 *
	 * @param action action text or action AST
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle action(@NotNull String action);

	/**
	 * Links the element fragments of one alternative into a single fragment.
	 *
	 * @param els element fragments of one alternative
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle alt(@NotNull List<Handle> els);

	/** From A|B|..|Z alternative block build
     *
     *  o-&gt;o-A-&gt;o-&gt;o (last ATNState is blockEndATNState pointed to by all alts)
     *  |          ^
     *  o-&gt;o-B-&gt;o--|
     *  |          |
     *  ...        |
     *  |          |
     *  o-&gt;o-Z-&gt;o--|
     *
     *  So every alternative gets begin ATNState connected by epsilon
     *  and every alt right side points at a block end ATNState.  There is a
     *  new ATNState in the ATNState in the Grip for each alt plus one for the
     *  end ATNState.
     *
     *  Special case: only one alternative: don't make a block with alt
     *  begin/end.
     *
     *  Special case: if just a list of tokens/chars/sets, then collapse
     *  to a single edge'd o-set-&gt;o graph.
     *
     *  Set alt number (1..n) in the left-Transition ATNState.
	 *
	 * @param blockAST the block AST
	 * @param ebnfRoot quantifier or block node that owns the alternatives, or {@code null} for a plain block
	 * @param alternativeGrips fragments of the alternatives in the block
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle block(@NotNull BlockAST blockAST, @NotNull GrammarAST ebnfRoot, @NotNull List<Handle> alternativeGrips);

//	Handle notBlock(GrammarAST blockAST, Handle set);

	/** From (A)? build either:
	 *
	 *  o--A-&gt;o
	 *  |     ^
	 *  o----&gt;|
	 *
	 *  or, if A is a block, just add an empty alt to the end of the block
	 *
	 * @param optAST node for the optional operator
	 * @param blk ATN fragment for the quantified element
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle optional(@NotNull GrammarAST optAST, @NotNull Handle blk);

	/** From (A)+ build
	 *
	 *     |---|    (Transition 2 from A.right points at alt 1)
	 *     v   |    (follow of loop is Transition 1)
	 *  o-&gt;o-A-o-&gt;o
	 *
	 *  Meaning that the last ATNState in A points back to A's left Transition ATNState
	 *  and we add a new begin/end ATNState.  A can be single alternative or
	 *  multiple.
	 *
	 *  During analysis we'll call the follow link (transition 1) alt n+1 for
	 *  an n-alt A block.
	 *
	 * @param plusAST node for the one-or-more operator
	 * @param blk ATN fragment for the quantified element
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle plus(@NotNull GrammarAST plusAST, @NotNull Handle blk);

	/** From (A)* build
	 *
	 *     |---|
	 *     v   |
	 *  o-&gt;o-A-o--o (Transition 2 from block end points at alt 1; follow is Transition 1)
	 *  |         ^
	 *  o---------| (optional branch is 2nd alt of optional block containing A+)
	 *
	 *  Meaning that the last (end) ATNState in A points back to A's
	 *  left side ATNState and we add 3 new ATNStates (the
	 *  optional branch is built just like an optional subrule).
	 *  See the Aplus() method for more on the loop back Transition.
	 *  The new node on right edge is set to RIGHT_EDGE_OF_CLOSURE so we
	 *  can detect nested (A*)* loops and insert an extra node.  Previously,
	 *  two blocks shared same EOB node.
	 *
	 *  There are 2 or 3 decision points in a A*.  If A is not a block (i.e.,
	 *  it only has one alt), then there are two decisions: the optional bypass
	 *  and then loopback.  If A is a block of alts, then there are three
	 *  decisions: bypass, loopback, and A's decision point.
	 *
	 *  Note that the optional bypass must be outside the loop as (A|B)* is
	 *  not the same thing as (A|B|)+.
	 *
	 *  This is an accurate ATN representation of the meaning of (A)*, but
	 *  for generating code, I don't need a DFA for the optional branch by
	 *  virtue of how I generate code.  The exit-loopback-branch decision
	 *  is sufficient to let me make an appropriate enter, exit, loop
	 *  determination.  See codegen.g
	 *
	 * @param starAST node for the zero-or-more operator
	 * @param blk ATN fragment for the quantified element
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle star(@NotNull GrammarAST starAST, @NotNull Handle blk);

	/** Build an atom with all possible values in its label
	 *
	 * @param associatedAST grammar node associated with the wildcard or set
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle wildcard(@NotNull GrammarAST associatedAST);

	/**
	 * Appends the lexer-command fragment {@code cmds} to alternative {@code alt}.
	 *
	 * @param alt alternative being built
	 * @param cmds lexer-command fragment to append
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle lexerAltCommands(@NotNull Handle alt, @NotNull Handle cmds);

	/**
	 * Builds the fragment for a lexer command that takes {@code arg}.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @param arg argument of a lexer command or rule reference
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle lexerCallCommand(@NotNull GrammarAST ID, @NotNull GrammarAST arg);

	/**
	 * Builds the fragment for a lexer command that takes no argument.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @return the resulting {@code Handle}
	 */
	@NotNull
	Handle lexerCommand(@NotNull GrammarAST ID);
}
