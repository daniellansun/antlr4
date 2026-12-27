/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.ActionTranslator;
import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.runtime.atn.AbstractPredicateTransition;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.List;

/** Output model node representing a semantic predicate guard inside a rule or decision. */
public class SemPred extends Action {
	/**
	 * The user-specified terminal option {@code fail}, if it was used and the
	 * value is a string literal. For example:
	 *
	 * <p>
	 * {@code {pred}?<fail='message'>}</p>
	 */
	public String msg;
	/**
	 * The predicate string with <code>{</code> and <code>}?</code> stripped from the ends.
	 */
	public String predicate;

	/**
	 * The translated chunks of the user-specified terminal option {@code fail},
	 * if it was used and the value is an action. For example:
	 *
	 * <p>
	 * {@code {pred}?<fail={"Java literal"}>}</p>
	 */
	@ModelElement public List<ActionChunk> failChunks;

	/**
	 * When {@code true}, this synthetic left-recursive precedence predicate is
	 * lowered directly to an inline {@code _p > directPrecedence} check.
	 *
	 * @since 4.13.2.24
	 */
	public boolean hasDirectPrecedence;
	/**
	 * Precedence level compared directly against {@code _p} when
	 * {@link #hasDirectPrecedence} is {@code true}.
	 *
	 * @since 4.13.2.24
	 */
	public int directPrecedence;
	/**
	 * When {@code true}, {@code setState(stateNumber)} is emitted only inside
	 * the failing branch of a lowered precedence check.
	 *
	 * @since 4.13.2.24
	 */
	public boolean deferSetState;

	/**
	 * Translates the predicate action, strips the surrounding {@code \{}?} delimiters
	 * into a target string literal, and stores a {@code fail} message or
	 * translated {@code fail} action when that option is present.
	 *
	 * @param factory output-model factory building this predicate
	 * @param ast predicate action; must sit on a single predicate transition
	 */
	public SemPred(OutputModelFactory factory, @NotNull ActionAST ast) {
		super(factory,ast);

		assert ast.atnState != null
			&& ast.atnState.getNumberOfTransitions() == 1
			&& ast.atnState.transition(0) instanceof AbstractPredicateTransition;

		GrammarAST failNode = ast.getOptionAST("fail");
		predicate = ast.getText();
		if (predicate.startsWith("{") && predicate.endsWith("}?")) {
			predicate = predicate.substring(1, predicate.length() - 2);
		}
		predicate = factory.getTarget().getTargetStringLiteralFromString(predicate);

		if ( failNode==null ) return;

		if ( failNode instanceof ActionAST ) {
			ActionAST failActionNode = (ActionAST)failNode;
			RuleFunction rf = factory.getCurrentRuleFunction();
			failChunks = ActionTranslator.translateAction(factory, rf,
														  failActionNode.token,
														  failActionNode);
		}
		else {
			msg = factory.getTarget().getTargetStringLiteralFromANTLRStringLiteral(factory.getGenerator(),
																		  failNode.getText(),
																		  true);
		}
	}
}
