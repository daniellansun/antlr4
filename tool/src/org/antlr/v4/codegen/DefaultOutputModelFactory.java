/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.decl.CodeBlock;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.tool.Alternative;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

/** Create output objects for elements *within* rule functions except
 *  buildOutputModel() which builds outer/root model object and any
 *  objects such as RuleFunction that surround elements in rule
 *  functions.
 */
public abstract class DefaultOutputModelFactory extends BlankOutputModelFactory {
	// Interface to outside world
	/**
	 * Grammar being generated.
	 */
	@NotNull
	public final Grammar g;
	/**
	 * Code generator that owns this factory.
	 */
	@NotNull
	public final CodeGenerator gen;

	/**
	 * Controller driving this factory, set by {@link #setController}.
	 */
	public OutputModelController controller;

	/**
	 * Stores {@code gen} and its grammar.
	 *
	 * @param gen code generator that owns this factory
	 * @throws UnsupportedOperationException when {@code gen} has no target
	 */
	protected DefaultOutputModelFactory(@NotNull CodeGenerator gen) {
		this.gen = gen;
		this.g = gen.g;

		if (gen.getTarget() == null) {
			throw new UnsupportedOperationException("Cannot build an output model without a target.");
		}
	}

	/**
	 * Stores the controller that drives this factory.
	 *
	 * @param controller active output-model controller
	 */
	@Override
	public void setController(OutputModelController controller) {
		this.controller = controller;
	}

	/**
	 * Returns the controller bound to this factory.
	 *
	 * @return active controller
	 */
	@Override
	public OutputModelController getController() {
		return controller;
	}

	/**
	 * When {@code r} has an {@code after} or {@code finally} action, returns
	 * an operation that sets the rule stop token. Otherwise returns the
	 * superclass result.
	 *
	 * @param function rule function being finished
	 * @param r grammar rule
	 * @return stop-token action, or the superclass postamble
	 */
	@Override
	public List<SrcOp> rulePostamble(RuleFunction function, Rule r) {
		if ( r.namedActions.containsKey("after") || r.namedActions.containsKey("finally") ) {
			// See OutputModelController.buildLeftRecursiveRuleFunction
			// and Parser.exitRule for other places which set stop.
			Action setStopTokenAction;
			if (controller != null && controller.directJavaMode) {
				setStopTokenAction = DirectJavaActionEmitter.buildRecRuleSetStopToken(
					this, function.getEffectiveRuleContext(controller), false);
			}
			else {
				CodeGenerator gen = getGenerator();
				STGroup codegenTemplates = gen.getTemplates();
				ST setStopTokenAST = codegenTemplates.getInstanceOf("recRuleSetStopToken");
				setStopTokenAction = new Action(this, function.getEffectiveRuleContext(controller), setStopTokenAST);
			}
			List<SrcOp> ops = new ArrayList<SrcOp>(1);
			ops.add(setStopTokenAction);
			return ops;
		}
		return super.rulePostamble(function, r);
	}

	// Convenience methods

	/**
	 * Returns the grammar bound to this factory.
	 *
	 * @return {@link #g}
	 */
	@NotNull
	@Override
	public Grammar getGrammar() { return g; }

	/**
	 * Returns the code generator that owns this factory.
	 *
	 * @return {@link #gen}
	 */
	@Override
	public CodeGenerator getGenerator() { return gen; }

	/**
	 * Returns the target of the owning generator.
	 *
	 * @return code-generation target
	 */
	@Override
	public Target getTarget() {
		Target target = getGenerator().getTarget();
		assert target != null;
		return target;
	}

	/**
	 * Returns the root model from the controller.
	 *
	 * @return root output model
	 */
	@Override
	public OutputModelObject getRoot() { return controller.getRoot(); }

	/**
	 * Returns the rule function the controller is building.
	 *
	 * @return current rule function
	 */
	@Override
	public RuleFunction getCurrentRuleFunction() { return controller.getCurrentRuleFunction(); }

	/**
	 * Returns the outermost alternative the controller is building.
	 *
	 * @return current outermost alternative
	 */
	@Override
	public Alternative getCurrentOuterMostAlt() { return controller.getCurrentOuterMostAlt(); }

	/**
	 * Returns the code block the controller is filling.
	 *
	 * @return current code block
	 */
	@Override
	public CodeBlock getCurrentBlock() { return controller.getCurrentBlock(); }

	/**
	 * Returns the outermost alternative block the controller is filling.
	 *
	 * @return current outermost alternative block
	 */
	@Override
	public CodeBlockForOuterMostAlt getCurrentOuterMostAlternativeBlock() { return controller.getCurrentOuterMostAlternativeBlock(); }

	/**
	 * Returns the controller's code-block nesting level.
	 *
	 * @return code-block nesting level
	 */
	@Override
	public int getCodeBlockLevel() { return controller.codeBlockLevel; }

	/**
	 * Returns the controller's grammar-tree depth.
	 *
	 * @return grammar-tree depth
	 */
	@Override
	public int getTreeLevel() { return controller.treeLevel; }

	// MISC

	/**
	 * Copies {@code values} into a new operation list. A trailing {@code null} is kept.
	 *
	 * @param values operations to copy
	 * @return mutable list of those operations
	 */
	@NotNull
	public static List<SrcOp> list(SrcOp... values) {
		return new ArrayList<SrcOp>(Arrays.asList(values));
	}

	/**
	 * Copies {@code values} into a new operation list.
	 *
	 * @param values operations to copy
	 * @return mutable list of those operations
	 */
	@NotNull
	public static List<SrcOp> list(Collection<? extends SrcOp> values) {
		return new ArrayList<SrcOp>(values);
	}

	/**
	 * Looks up a local declaration named {@code name} in the current block.
	 *
	 * @param name local name
	 * @return matching declaration, or {@code null} when the block has no such local
	 */
	@Nullable
	public Decl getCurrentDeclForName(String name) {
		if ( getCurrentBlock().locals==null ) return null;
		for (Decl d : getCurrentBlock().locals.elements()) {
			if ( d.name.equals(name) ) return d;
		}
		return null;
	}

}
