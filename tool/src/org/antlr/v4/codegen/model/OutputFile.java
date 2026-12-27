/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.ActionAST;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Codegen AST node for one generated source file. The constructor stores
 * the file name, normalized grammar file name, ANTLR version, and token label type.
 */
public abstract class OutputFile extends OutputModelObject {
	/**
	 * Target file name supplied by the caller.
	 */
	public final String fileName;
	/**
	 * Grammar file name with backslashes normalized to slashes.
	 */
	public final String grammarFileName;
	/**
	 * ANTLR version string copied from {@link org.antlr.v4.Tool#VERSION}.
	 */
	public final String ANTLRVersion;
    /**
     * Grammar {@code TokenLabelType} option, or {@code null} when unset.
     */
    public final String TokenLabelType;
    /**
     * Input symbol type. Stored as the same value as {@link #TokenLabelType}.
     */
    public final String InputSymbolType;

	/**
	 * Keeps named actions that have no scope.
	 */
	static final Predicate<ActionAST> UNSCOPED_ACTION_FILTER = new Predicate<ActionAST>() {
		/**
		 * Returns whether {@code ast} is a non-null action with no scope.
		 *
		 * @param ast named-action node to test
		 * @return {@code true} when {@code ast} is non-null and unscoped
		 */
		@Override
		public boolean test(ActionAST ast) {
			return ast != null && ast.getScope() == null;
		}
	};

	/**
	 * Replaces backslashes in {@code fileName} with slashes.
	 *
	 * @param fileName grammar file name, or {@code null}
	 * @return the normalized name, or {@code null} when {@code fileName} is {@code null}
	 */
	static String normalizeGrammarFileName(String fileName) {
		return fileName != null ? fileName.replace('\\', '/') : null;
	}

    /**
     * Stores the file name and the grammar identity fields used by every output file.
     *
     * @param factory output-model factory building this file
     * @param fileName target file name
     */
    public OutputFile(OutputModelFactory factory, String fileName) {
        super(factory);
        this.fileName = fileName;
        Grammar g = factory.getGrammar();
		grammarFileName = normalizeGrammarFileName(g.fileName);
		ANTLRVersion = Tool.VERSION;
        TokenLabelType = g.getOptionString("TokenLabelType");
        InputSymbolType = TokenLabelType;
    }

	/**
	 * Builds a model action for every named action in {@code g}.
	 *
	 * @param g grammar that owns the named actions
	 * @return named actions keyed by name
	 */
	public Map<String, Action> buildNamedActions(Grammar g) {
		return buildNamedActions(g, null);
	}

	/**
	 * Builds a model action for each named action in {@code g} accepted by {@code filter}.
	 * A {@code null} filter accepts every action.
	 *
	 * @param g grammar that owns the named actions
	 * @param filter predicate applied to each action, or {@code null}
	 * @return named actions keyed by name
	 */
	public Map<String, Action> buildNamedActions(Grammar g, Predicate<ActionAST> filter) {
		Map<String, Action> namedActions = new HashMap<String, Action>();
		for (String name : g.namedActions.keySet()) {
			ActionAST ast = g.namedActions.get(name);
			if(filter==null || filter.test(ast))
				namedActions.put(name, new Action(factory, ast));
		}
		return namedActions;
	}
}
