/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.codegen.ActionTranslator;
import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionTemplate;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.decl.StructDecl;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.ast.ActionAST;
import org.stringtemplate.v4.ST;

import java.util.ArrayList;
import java.util.List;

/** Output model node representing an embedded grammar action block. */
public class Action extends RuleElement {
	/**
	 * Translated pieces of the action. The output walker visits these chunks;
	 * this node does not write source text.
	 */
	@ModelElement public List<ActionChunk> chunks;

	/**
	 * Translates {@code ast} into {@link #chunks} for the current rule function.
	 * An empty chunk list is stored when {@code ast} is {@code null}.
	 *
	 * @param factory output-model factory building this action
	 * @param ast grammar action, or {@code null} for an empty action
	 */
	public Action(OutputModelFactory factory, ActionAST ast) {
		super(factory,ast);
		RuleFunction rf = factory.getCurrentRuleFunction();
		if (ast != null) {
			chunks = ActionTranslator.translateAction(factory, rf, ast.token, ast);
		}
		else {
			chunks = new ArrayList<ActionChunk>();
		}
		//System.out.println("actions="+chunks);
	}

	/**
	 * Translates the raw action text into {@link #chunks}. When no rule
	 * function is current, stores a single literal {@link org.antlr.v4.codegen.model.chunk.ActionText}.
	 *
	 * @param factory output-model factory building this action
	 * @param ctx context used when the text cannot be translated
	 * @param action raw action source text
	 */
	public Action(OutputModelFactory factory, StructDecl ctx, String action) {
		super(factory,null);
		ActionAST ast = new ActionAST(new CommonToken(ANTLRParser.ACTION, action));
		RuleFunction rf = factory.getCurrentRuleFunction();
		if ( rf!=null ) { // we can translate
			ast.resolver = rf.rule;
			chunks = ActionTranslator.translateActionChunk(factory, rf, action, ast);
		}
		else {
			chunks = new ArrayList<ActionChunk>();
			chunks.add(new ActionText(ctx, action));
		}
	}

	/**
	 * Stores {@code actionST} as the sole chunk. This constructor does not
	 * translate action text.
	 *
	 * @param factory output-model factory building this action
	 * @param ctx context passed to the nested template chunk
	 * @param actionST template that renders this action
	 */
	public Action(OutputModelFactory factory, StructDecl ctx, ST actionST) {
		super(factory, null);
		chunks = new ArrayList<ActionChunk>();
		chunks.add(new ActionTemplate(ctx, actionST));
	}

}
