/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.SplitParserCodeGenSupport;

import java.util.ArrayList;
import java.util.List;

/**
 * Codegen AST node for the generated parser class body.
 * Holds the rule functions and, when requested, the serialized ATN.
 */
public class Parser extends Recognizer {
	/**
	 * Parser file model that contains this recognizer.
	 */
	public ParserFile file;

	/**
	 * Whether {@code -split-parser} emission is active for this parser.
	 *
	 * @since 4.13.2.25
	 */
	public final boolean splitParser;

	/**
	 * Qualifier prefix for rule context types ({@code "<Parser>Contexts."} when
	 * split, or {@code ""} for monolithic parsers).
	 *
	 * @since 4.13.2.25
	 */
	public final String ctxPrefix;

	/**
	 * Qualifier prefix for {@code RULE_*} constants referenced from context
	 * classes ({@code "<Parser>."} when split, or {@code ""} when nested).
	 *
	 * @since 4.13.2.25
	 */
	public final String ruleIndexPrefix;

	/**
	 * {@code true} when opt-in {@code -flat-cst} entry generation is active and
	 * this grammar passed static eligibility analysis. Gates emitting the
	 * {@code FlatCst}/{@code FlatCstBuilder} imports (remains {@code false} when
	 * only {@code -green-cst} is enabled, since green methods use fully-qualified
	 * runtime types).
	 *
	 * @since 4.13.2.25
	 */
	public boolean flatCstEnabled;

	/**
	 * Pre-rendered opt-in CST entry, private recursive worker, and helper method
	 * declarations populated by {@code -flat-cst} and/or {@code -green-cst}, or
	 * {@code null} when neither pass emitted methods. When only {@code -green-cst}
	 * is enabled, this list is non-null while {@link #flatCstEnabled} stays
	 * {@code false}.
	 *
	 * @since 4.13.2.25
	 */
	public List<String> flatCstMethods;

	/**
	 * Rule functions emitted in this parser, in grammar order.
	 */
	@ModelElement public List<RuleFunction> funcs = new ArrayList<RuleFunction>();

	/**
	 * Creates a parser model that includes ATN serialization.
	 *
	 * @param factory output-model factory building this parser
	 * @param file parser file that contains this recognizer
	 */
	public Parser(OutputModelFactory factory, ParserFile file) {
		this(factory, file, true);
	}

	/**
	 * Constructs a parser output model, optionally omitting ATN serialization.
	 *
	 * @param factory output-model factory
	 * @param file enclosing parser file model
	 * @param includeATN {@code true} to serialize the ATN
	 * @since 4.13.2.25
	 */
	public Parser(OutputModelFactory factory, ParserFile file, boolean includeATN) {
		super(factory, includeATN);
		this.file = file; // who contains us?
		this.splitParser = SplitParserCodeGenSupport.isSplitParser(factory);
		this.ctxPrefix = SplitParserCodeGenSupport.getContextPrefix(factory);
		this.ruleIndexPrefix = SplitParserCodeGenSupport.getRuleIndexPrefix(factory);
	}
}
