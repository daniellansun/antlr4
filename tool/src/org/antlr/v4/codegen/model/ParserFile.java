/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.tool.Grammar;

import java.util.Map;

/** Top-level output model representing a generated parser source file. */
public class ParserFile extends OutputFile {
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
	 * Parser recognizer model rendered in this file.
	 */
	@ModelElement public Parser parser;
	/**
	 * Named actions from the grammar, keyed by action name.
	 */
	@ModelElement public Map<String, Action> namedActions;
	/**
	 * Translated {@code contextSuperClass} option, or {@code null} when unset.
	 */
	@ModelElement public ActionChunk contextSuperClass;
	/**
	 * Grammar name copied from the grammar.
	 */
	public String grammarName;

	/**
	 * Stores the file name, tool options, and the optional context superclass.
	 *
	 * @param factory output-model factory building this file
	 * @param fileName target file name
	 */
	public ParserFile(OutputModelFactory factory, String fileName) {
		super(factory, fileName);
		Grammar g = factory.getGrammar();
		namedActions = buildNamedActions(factory.getGrammar());
		genPackage = g.tool.genPackage;
		exportMacro = factory.getGrammar().getOptionString("exportMacro");
		// need the below members in the ST for Python, C++
		genListener = g.tool.gen_listener;
		genVisitor = g.tool.gen_visitor;
		grammarName = g.name;

		if (g.getOptionString("contextSuperClass") != null) {
			contextSuperClass = new ActionText(null, g.getOptionString("contextSuperClass"));
		}
	}
}
