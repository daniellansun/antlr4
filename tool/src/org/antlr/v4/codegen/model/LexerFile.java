/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;

import java.util.Map;

/**
 * Codegen AST node for a generated lexer source file. The constructor
 * copies package, export-macro, listener, and visitor settings from the tool.
 */
public class LexerFile extends OutputFile {
	/**
	 * Package name from the {@code -package} option, or {@code null}.
	 */
	public String genPackage; // from -package cmd-line
	/**
	 * Export-macro option text, or {@code null} when unset.
	 */
	public String exportMacro; // from -DexportMacro cmd-line
	/**
	 * {@code true} when listener generation is enabled.
	 */
	public boolean genListener; // from -listener cmd-line
	/**
	 * {@code true} when visitor generation is enabled.
	 */
	public boolean genVisitor; // from -visitor cmd-line
	/**
	 * Lexer recognizer model rendered in this file.
	 */
	@ModelElement public Lexer lexer;
	/**
	 * Named actions from the grammar, keyed by action name.
	 */
	@ModelElement public Map<String, Action> namedActions;

	/**
	 * Stores the file name and the tool options that affect the lexer file.
	 *
	 * @param factory output-model factory building this file
	 * @param fileName target file name
	 */
	public LexerFile(OutputModelFactory factory, String fileName) {
		super(factory, fileName);
		namedActions = buildNamedActions(factory.getGrammar());
		genPackage = factory.getGrammar().tool.genPackage;
		exportMacro = factory.getGrammar().getOptionString("exportMacro");
		genListener = factory.getGrammar().tool.gen_listener;
		genVisitor = factory.getGrammar().tool.gen_visitor;
	}
}
