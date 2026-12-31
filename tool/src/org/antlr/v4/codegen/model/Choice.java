/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.model.decl.TokenTypeDecl;
import org.antlr.v4.misc.Utils;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.ArrayList;
import java.util.List;

/** The class hierarchy underneath SrcOp is pretty deep but makes sense that,
 *  for example LL1StarBlock is a kind of LL1Loop which is a kind of Choice.
 *  The problem is it's impossible to figure
 *  out how to construct one of these deeply nested objects because of the
 *  long super constructor call chain. Instead, I decided to in-line all of
 *  this and then look for opportunities to re-factor code into functions.
 *  It makes sense to use a class hierarchy to share data fields, but I don't
 *  think it makes sense to factor code using super constructors because
 *  it has too much work to do.
 */
public abstract class Choice extends RuleElement {
	/**
	 * ATN decision number for this choice, or {@code -1} until a subclass sets it.
	 */
	public int decision = -1;
	/**
	 * Label declaration attached to this choice, or {@code null}.
	 */
	public Decl label;

	/**
	 * Code blocks for the alternatives of this choice.
	 */
	@ModelElement public List<CodeBlockForAlt> alts;
	/**
	 * Operations emitted before the choice, such as lookahead captures.
	 */
	@ModelElement public List<SrcOp> preamble = new ArrayList<SrcOp>();

	/**
	 * Non-null when {@code BoundedLL2Optimizer} proved this choice to be
	 * bounded strong-{@code SLL(2)} and generated a private
	 * {@code _ll2Predict_*} dispatch helper.
	 *
	 * @since 4.13.2.25
	 */
	public DirectLL2Switch directLl2;

	/**
	 * Stores the block AST and the alternative code blocks.
	 *
	 * @param factory output-model factory building this choice
	 * @param blkOrEbnfRootAST block or subrule root
	 * @param alts code blocks for the alternatives
	 */
	public Choice(OutputModelFactory factory,
				  GrammarAST blkOrEbnfRootAST,
				  List<CodeBlockForAlt> alts)
	{
		super(factory, blkOrEbnfRootAST);
		this.alts = alts;
	}

	/**
	 * Appends an operation to {@link #preamble}.
	 *
	 * @param op preamble operation
	 */
	public void addPreambleOp(SrcOp op) {
		preamble.add(op);
	}

	/**
	 * Converts each lookahead set into target token-type labels.
	 *
	 * @param altLookSets lookahead sets, one per alternative
	 * @return token-type labels for each set, in the same order
	 */
	public List<String[]> getAltLookaheadAsStringLists(IntervalSet[] altLookSets) {
		List<String[]> altLook = new ArrayList<String[]>();
		for (IntervalSet s : altLookSets) {
			altLook.add(factory.getTarget().getTokenTypesAsTargetLabels(factory.getGrammar(), s.toArray()));
		}
		return altLook;
	}

	/**
	 * When {@code true}, {@link #addCodeForLookaheadTempVar} also records a
	 * {@link CaptureNextTokenType} preamble operation. Loop lookahead clears
	 * this flag so the capture is recorded on the iteration instead.
	 */
	public static final ThreadLocal<Boolean> TO_ADD_PREAMBLEOP = new ThreadLocal<Boolean>() {
		/**
		 * Defaults the flag to {@code true} so choice lookahead captures a token type.
		 *
		 * @return {@link Boolean#TRUE}
		 */
		@Override
		protected Boolean initialValue() {
			return Boolean.TRUE;
		}
	};
	/**
	 * Builds the LL(1) test for {@code look}, declares its lookahead local, and
	 * optionally appends a token-type capture to {@link #preamble}.
	 *
	 * @param look lookahead set to test
	 * @return the inline set test, or {@code null} when the test list has none
	 */
	public TestSetInline addCodeForLookaheadTempVar(IntervalSet look) {
		List<SrcOp> testOps = factory.getLL1Test(look, ast);
		TestSetInline expr = Utils.find(testOps, TestSetInline.class);
		if (expr != null) {
			Decl d = new TokenTypeDecl(factory, expr.varName);
			factory.getCurrentRuleFunction().addLocalDecl(d);
			if (TO_ADD_PREAMBLEOP.get()) {
				CaptureNextTokenType nextType = new CaptureNextTokenType(factory,expr.varName);
				addPreambleOp(nextType);
			}
		}
		return expr;
	}

	/**
	 * Creates the no-viable-alternative operation for this decision.
	 *
	 * @param factory output-model factory
	 * @param blkAST decision block
	 * @param expecting expected token set passed through to the exception node
	 * @return the exception operation
	 */
	public ThrowNoViableAlt getThrowNoViableAlt(OutputModelFactory factory,
												GrammarAST blkAST,
												IntervalSet expecting) {
		return new ThrowNoViableAlt(factory, blkAST, expecting);
	}

	/**
	 * Extracts the sole unlabeled non-EOF {@link MatchToken} when {@code alts}
	 * contains a single alternative whose body reduces (through any empty
	 * nested {@link CodeBlockForAlt} wrappers) to that token match alone.
	 *
	 * @param alts alternative blocks to inspect
	 * @return the sole token match, or {@code null} when the shape does not match
	 */
	static MatchToken extractSingleTokenMatch(List<CodeBlockForAlt> alts) {
		if (alts == null || alts.size() != 1) {
			return null;
		}
		SrcOp cur = alts.get(0);
		while (cur != null && cur.getClass() == CodeBlockForAlt.class) {
			CodeBlockForAlt blk = (CodeBlockForAlt) cur;
			if ((blk.locals != null && !blk.locals.isEmpty())
					|| (blk.preamble != null && !blk.preamble.isEmpty())
					|| blk.ops == null || blk.ops.isEmpty()) {
				return null;
			}
			// DefaultOutputModelFactory.list(matchOp, null) places trailing nulls in ops.
			SrcOp sole = null;
			for (int i = 0, n = blk.ops.size(); i < n; i++) {
				SrcOp op = blk.ops.get(i);
				if (op == null) {
					continue;
				}
				if (sole != null) {
					return null;
				}
				sole = op;
			}
			if (sole == null) {
				return null;
			}
			cur = sole;
		}
		if (cur != null && cur.getClass() == MatchToken.class) {
			MatchToken mt = (MatchToken) cur;
			if ((mt.labels == null || mt.labels.isEmpty()) && !mt.isEOF
					&& mt.softKeywordText == null
					&& mt.name != null && mt.ttype > 0) {
				return mt;
			}
		}
		return null;
	}

	/**
	 * Returns the lookahead variable name when {@link #preamble} consists solely
	 * of a single {@link CaptureNextTokenType} operation and the target supports
	 * compact {@code _syncLa(state)} fusion.
	 *
	 * @return the lookahead variable name, or {@code null} when fusion does not apply
	 */
	public String getFusedSyncLaVar() {
		if (factory == null || !factory.getGenerator().getTarget().supportsCompactSyncLa()) {
			return null;
		}
		if (preamble != null && preamble.size() == 1
				&& preamble.get(0) instanceof CaptureNextTokenType) {
			return ((CaptureNextTokenType) preamble.get(0)).varName;
		}
		return null;
	}
}
