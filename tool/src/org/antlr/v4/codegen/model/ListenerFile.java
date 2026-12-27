/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.codegen.model;

import org.antlr.runtime.RecognitionException;
import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.RuleAST;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A model object representing a parse tree listener file.
 * These are the rules specific events triggered by a parse tree visitor.
 *
 * <p>The constructor collects context names, labeled-alternative maps,
 * and the unscoped header action from the grammar.</p>
 */
public class ListenerFile extends OutputFile {
	/**
	 * Package name from the {@code -package} option, or {@code null}.
	 */
	public String genPackage; // from -package cmd-line
	/**
	 * Normalized {@code accessLevel} option for the generated type.
	 */
	public String accessLevel; // from -DaccessLevel cmd-line
	/**
	 * Export-macro option text, or {@code null} when unset.
	 */
	public String exportMacro; // from -DexportMacro cmd-line
	/**
	 * Grammar name.
	 */
	public String grammarName;
	/**
	 * Recognizer class name that owns the contexts.
	 */
	public String parserName;
	/**
	 * Enclosing class name that defines generated rule context classes
	 * ({@code <Parser>Contexts} under {@code -split-parser}, or {@link #parserName}
	 * otherwise).
	 *
	 * @since 4.13.2.25
	 */
	public String contextClassName;
	/**
	 * Whether concise listener emission is enabled via
	 * {@link org.antlr.v4.codegen.Target#supportsCompactListenerAndVisitor()}.
	 *
	 * @since 4.13.2.24
	 */
	public boolean compactListenerAndVisitor;
	/**
	 * The names of all listener contexts.
	 */
	public Set<String> listenerNames = new LinkedHashSet<String>();
	/**
	 * For listener contexts created for a labeled outer alternative, maps from
	 * a listener context name to the name of the rule which defines the
	 * context.
	 */
	public Map<String, String> listenerLabelRuleNames = new LinkedHashMap<String, String>();

	/**
	 * Unscoped {@code header} action, or {@code null} when the grammar has none.
	 */
	@ModelElement public Action header;
	/**
	 * Unscoped named actions from the grammar, keyed by action name.
	 */
	@ModelElement public Map<String, Action> namedActions;

	/**
	 * Stores the file name and the listener names, label map, and tool options.
	 *
	 * @param factory output-model factory building this file
	 * @param fileName target file name
	 */
	public ListenerFile(OutputModelFactory factory, String fileName) {
		super(factory, fileName);
		Grammar g = factory.getGrammar();
		parserName = g.getRecognizerName();
		contextClassName = org.antlr.v4.codegen.SplitParserCodeGenSupport.getContextClassName(factory.getTarget(), g);
		grammarName = g.name;

		namedActions = buildNamedActions(g, UNSCOPED_ACTION_FILTER);

		for (Map.Entry<String, List<RuleAST>> entry : g.contextASTs.entrySet()) {
			for (RuleAST ruleAST : entry.getValue()) {
				try {
					Map<String, List<Tuple2<Integer, AltAST>>> labeledAlternatives = g.getLabeledAlternatives(ruleAST);
					listenerNames.addAll(labeledAlternatives.keySet());
				} catch (RecognitionException ex) {
				}
			}
		}

		for (Rule r : g.rules.values()) {
			listenerNames.add(r.getBaseContext());
		}

		for (Rule r : g.rules.values()) {
			Map<String, List<Tuple2<Integer,AltAST>>> labels = r.getAltLabels();
			if ( labels!=null ) {
				for (Map.Entry<String, List<Tuple2<Integer, AltAST>>> pair : labels.entrySet()) {
					listenerLabelRuleNames.put(pair.getKey(), r.name);
				}
			}
		}

		ActionAST ast = g.namedActions.get("header");
		// Only an unscoped @header belongs in the listener. @parser::header
		// and @lexer::header are for the recognizer, same as VisitorFile.
		if ( ast!=null && ast.getScope()==null ) header = new Action(factory, ast);
		genPackage = g.tool.genPackage;
		accessLevel = factory.getTarget().normalizeAccessLevel(g, g.getOptionString("accessLevel"));
		exportMacro = g.getOptionString("exportMacro");
		compactListenerAndVisitor = factory.getTarget().supportsCompactListenerAndVisitor();
	}
}
