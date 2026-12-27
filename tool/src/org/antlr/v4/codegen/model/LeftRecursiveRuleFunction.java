/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.model.decl.RuleContextDecl;
import org.antlr.v4.codegen.model.decl.RuleContextListDecl;
import org.antlr.v4.codegen.model.decl.StructDecl;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarAST;

/**
 * Codegen AST node for a directly left-recursive rule method.
 * The constructor stores {@code r} and redeclares labels on the
 * left-recursive rule references that the transform removed.
 */
public class LeftRecursiveRuleFunction extends RuleFunction {
	/**
	 * Set by {@link org.antlr.v4.codegen.OutputModelController} when
	 * {@link org.antlr.v4.codegen.Target#supportsFastLeftRecursiveRule()}
	 * proves the local {@code _prevctx} variable is never read by any
	 * left-recursive label, labeled primary alternative, or user action.
	 *
	 * @since 4.13.2.24
	 */
	public boolean omitPrevCtx;

	/**
	 * Optional direct precedence-switch helper descriptor attached by
	 * {@code JavaPrecedenceSwitchOptimizer} so {@code LeftRecursiveRuleFunction}
	 * emits a compact private {@code _precSwitch<decision>(int, int)} helper
	 * without bloating the rule method body.
	 *
	 * @since 4.13.2.24
	 */
	public StarBlock.DirectPrecSwitch directPrecSwitch;

	/**
	 * Stores the left-recursive rule and adds context declarations for
	 * labels on its recursive rule references.
	 *
	 * @param factory output-model factory building this function
	 * @param r left-recursive rule being generated
	 */
	public LeftRecursiveRuleFunction(OutputModelFactory factory, LeftRecursiveRule r) {
		super(factory, r);

		// Since we delete x=lr, we have to manually add decls for all labels
		// on left-recur refs to proper structs
		for (Tuple2<GrammarAST,String> pair : r.leftRecursiveRuleRefLabels) {
			GrammarAST idAST = pair.getItem1();
			String altLabel = pair.getItem2();
			String label = idAST.getText();
			GrammarAST rrefAST = (GrammarAST)idAST.getParent().getChild(1);
			if ( rrefAST.getType() == ANTLRParser.RULE_REF ) {
				Rule targetRule = factory.getGrammar().getRule(rrefAST.getText());
				String ctxName = factory.getTarget().getRuleFunctionContextStructName(targetRule);
				RuleContextDecl d;
				if (idAST.getParent().getType() == ANTLRParser.ASSIGN) {
					d = new RuleContextDecl(factory, label, ctxName);
				}
				else {
					d = new RuleContextListDecl(factory, label, ctxName);
				}

				StructDecl struct = getEffectiveRuleContext(factory.getController());
				StructDecl s = getEffectiveAltLabelContexts(factory.getController()).get(altLabel);
				if ( s!=null ) struct = s; // if alt label, use subctx
				struct.addDecl(d); // stick in overall rule's ctx
			}
		}
	}
}
