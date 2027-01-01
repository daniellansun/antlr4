/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.runtime.TokenStream;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.LeftRecursiveRuleWalker;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupFile;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Using a tree walker on the rules, determine if a rule is directly left-recursive and if it follows
 *  our pattern.
 */
public class LeftRecursiveRuleAnalyzer extends LeftRecursiveRuleWalker {
	/**
	 * Associativity of a left-recursive alternative.
	 */
	public static enum ASSOC {
		/**
		 * The alternative associates to the left.
		 */
		left,
		/**
		 * The alternative associates to the right.
		 */
		right }

	/**
	 * Tool of this left-recursive rule analyzer.
	 */
	public Tool tool;
	/**
	 * Rule name of this left-recursive rule analyzer.
	 */
	public String ruleName;
	/**
	 * Binary alts of this left-recursive rule analyzer.
	 */
	public LinkedHashMap<Integer, LeftRecursiveRuleAltInfo> binaryAlts = new LinkedHashMap<Integer, LeftRecursiveRuleAltInfo>();
	/**
	 * Ternary alts of this left-recursive rule analyzer.
	 */
	public LinkedHashMap<Integer, LeftRecursiveRuleAltInfo> ternaryAlts = new LinkedHashMap<Integer, LeftRecursiveRuleAltInfo>();
	/**
	 * Suffix alts of this left-recursive rule analyzer.
	 */
	public LinkedHashMap<Integer, LeftRecursiveRuleAltInfo> suffixAlts = new LinkedHashMap<Integer, LeftRecursiveRuleAltInfo>();
	/**
	 * Prefix and other alts of this left-recursive rule analyzer.
	 */
	public List<LeftRecursiveRuleAltInfo> prefixAndOtherAlts = new ArrayList<LeftRecursiveRuleAltInfo>();

	/** Pointer to ID node of ^(= ID element) */
	public List<Tuple2<GrammarAST,String>> leftRecursiveRuleRefLabels =
		new ArrayList<Tuple2<GrammarAST,String>>();

	/** Tokens from which rule AST comes from */
	public final TokenStream tokenStream;

	/**
	 * Retvals of this left-recursive rule analyzer.
	 */
	public GrammarAST retvals;

	/**
	 * Rec rule templates of this left-recursive rule analyzer.
	 */
	@NotNull
	public STGroup recRuleTemplates;
	/**
	 * Codegen templates of this left-recursive rule analyzer.
	 */
	@NotNull
	public STGroup codegenTemplates;
	/**
	 * Language of this left-recursive rule analyzer.
	 */
	public String language;

	/**
	 * Alt associativity of this left-recursive rule analyzer.
	 */
	public Map<Integer, ASSOC> altAssociativity = new HashMap<Integer, ASSOC>();

	private final DirectLeftRecursiveRuleAnalyzer core;

	/**
	 * Creates a left-recursive rule analyzer from {@code ruleAST}, {@code tool}, {@code ruleName}, {@code language}.
	 *
	 * @param ruleAST rule AST being entered or finished
	 * @param tool tool that owns this run
	 * @param ruleName name of the rule being matched or created
	 * @param language target language name used to load templates
	 */
	public LeftRecursiveRuleAnalyzer(GrammarAST ruleAST,
									 Tool tool, String ruleName, String language)
	{
		this(ruleAST, tool, ruleName, language, false);
	}

	/**
	 * Creates a left-recursive rule analyzer from {@code ruleAST}, {@code tool}, {@code ruleName}, {@code language}, {@code deferTemplates}.
	 *
	 * @param ruleAST rule AST being entered or finished
	 * @param tool tool that owns this run
	 * @param ruleName name of the rule being matched or created
	 * @param language target language name used to load templates
	 * @param deferTemplates the defer templates
	 */
	LeftRecursiveRuleAnalyzer(GrammarAST ruleAST,
							  Tool tool, String ruleName, String language,
							  boolean deferTemplates)
	{
		super(new CommonTreeNodeStream(new GrammarASTAdaptor(ruleAST.token.getInputStream()), ruleAST));
		this.tool = tool;
		this.ruleName = ruleName;
		this.language = language;
		this.core = new DirectLeftRecursiveRuleAnalyzer(
			ruleAST, tool, ruleName,
			binaryAlts, suffixAlts, prefixAndOtherAlts, leftRecursiveRuleRefLabels);
		this.tokenStream = this.core.tokenStream;

		if (!deferTemplates) {
			loadPrecRuleTemplates();
		}
	}

	private static final String LEFT_RECURSIVE_RULES_STG = "org/antlr/v4/tool/templates/LeftRecursiveRules.stg";
	private static final String LEFT_RECURSIVE_RULES_BIN = LEFT_RECURSIVE_RULES_STG + ".bin";
	private static final ThreadLocal<java.lang.ref.SoftReference<STGroup>> CACHED_REC_RULE_TEMPLATES =
		new ThreadLocal<java.lang.ref.SoftReference<STGroup>>();

	private static STGroup getCachedRecRuleTemplates() {
		if (STGroup.trackCreationEvents || STGroup.verbose) {
			return new STGroupFile(LEFT_RECURSIVE_RULES_STG);
		}
		java.lang.ref.SoftReference<STGroup> ref = CACHED_REC_RULE_TEMPLATES.get();
		STGroup group = ref != null ? ref.get() : null;
		if (group == null) {
			group = org.antlr.v4.codegen.PrecompiledSTGroup.loadResource(LEFT_RECURSIVE_RULES_BIN);
			if (group == null) {
				group = new STGroupFile(LEFT_RECURSIVE_RULES_STG);
				org.antlr.v4.codegen.PrecompiledSTGroup.registerFastAdaptor(group);
			}
			CACHED_REC_RULE_TEMPLATES.set(new java.lang.ref.SoftReference<STGroup>(group));
		}
		return group;
	}

	/**
	 * Loads prec rule templates.
	 */
	public void loadPrecRuleTemplates() {
		recRuleTemplates = loadRecRuleTemplates(tool);
		codegenTemplates = loadCodegenTemplates(tool, language);
	}

	private static STGroup loadRecRuleTemplates(Tool tool) {
		STGroup group = getCachedRecRuleTemplates();
		if ( !group.isDefined("recRule") && tool != null ) {
			tool.errMgr.toolError(ErrorType.MISSING_CODE_GEN_TEMPLATES, "LeftRecursiveRules");
		}
		return group;
	}

	private static STGroup loadCodegenTemplates(Tool tool, String language) {
		// use codegen to get correct language templates; that's it though
		CodeGenerator gen = new CodeGenerator(tool, null, language);
		STGroup templates = gen.getTemplates();
		if (templates == null) {
			// this class will still operate using Java templates
			templates = new CodeGenerator(tool, null, "Java").getTemplates();
			assert templates != null;
		}
		return templates;
	}

	/**
	 * Sets {@code retvals}.
	 *
	 * @param t grammar AST node
	 */
	@Override
	public void setReturnValues(GrammarAST t) {
		retvals = t;
		core.retvals = t;
	}

	/**
	 * Sets the alt assoc.
	 *
	 * @param t the {@code AltAST} value
	 * @param alt alternative being built
	 */
	@Override
	public void setAltAssoc(AltAST t, int alt) {
		boolean right = core.setAltAssoc(t, alt);
		altAssociativity.put(Integer.valueOf(alt), right ? ASSOC.right : ASSOC.left);
	}

	/**
	 * Records the binary alternative alt.
	 *
	 * @param originalAltTree the original alt tree
	 * @param alt alternative being built
	 */
	@Override
	public void binaryAlt(AltAST originalAltTree, int alt) {
		core.numAlts = this.numAlts;
		core.binaryAlt(originalAltTree, alt);
	}

	/**
	 * Records the prefix alternative alt.
	 *
	 * @param originalAltTree the original alt tree
	 * @param alt alternative being built
	 */
	@Override
	public void prefixAlt(AltAST originalAltTree, int alt) {
		core.numAlts = this.numAlts;
		core.prefixAlt(originalAltTree, alt);
	}

	/**
	 * Records the suffix alternative alt.
	 *
	 * @param originalAltTree the original alt tree
	 * @param alt alternative being built
	 */
	@Override
	public void suffixAlt(AltAST originalAltTree, int alt) {
		core.numAlts = this.numAlts;
		core.suffixAlt(originalAltTree, alt);
	}

	/**
	 * Records an alternative that is not a direct left-recursive pattern.
	 *
	 * @param originalAltTree the original alt tree
	 * @param alt alternative being built
	 */
	@Override
	public void otherAlt(AltAST originalAltTree, int alt) {
		core.numAlts = this.numAlts;
		core.otherAlt(originalAltTree, alt);
	}

	// --------- get transformed rules ----------------

	/**
	 * Returns the artificial op prec rule.
	 *
	 * @return the artificial op prec rule
	 */
	public String getArtificialOpPrecRule() {
		core.numAlts = this.numAlts;
		core.retvals = this.retvals;
		if (recRuleTemplates == null && codegenTemplates == null) {
			return core.renderJavaArtificialOpPrecRule();
		}
		return renderArtificialOpPrecRule(recRuleTemplates, codegenTemplates, core, ternaryAlts);
	}

	static String renderArtificialOpPrecRule(DirectLeftRecursiveRuleAnalyzer core, String language) {
		STGroup recTemplates = loadRecRuleTemplates(core.tool);
		STGroup targetTemplates = loadCodegenTemplates(core.tool, language);
		return renderArtificialOpPrecRule(recTemplates, targetTemplates, core, null);
	}

	private static String renderArtificialOpPrecRule(STGroup recRuleTemplates,
													 STGroup codegenTemplates,
													 DirectLeftRecursiveRuleAnalyzer core,
													 LinkedHashMap<Integer, LeftRecursiveRuleAltInfo> extraTernaryAlts)
	{
		ST ruleST = recRuleTemplates.getInstanceOf("recRule");
		ruleST.add("ruleName", core.ruleName);
		ST ruleArgST = codegenTemplates.getInstanceOf("recRuleArg");
		ruleST.add("argName", ruleArgST);
		ST setResultST = codegenTemplates.getInstanceOf("recRuleSetResultAction");
		ruleST.add("setResultAction", setResultST);
		ruleST.add("userRetvals", core.retvals);

		LinkedHashMap<Integer, LeftRecursiveRuleAltInfo> opPrecRuleAlts =
			new LinkedHashMap<Integer, LeftRecursiveRuleAltInfo>();
		opPrecRuleAlts.putAll(core.binaryAlts);
		if (extraTernaryAlts != null && !extraTernaryAlts.isEmpty()) {
			opPrecRuleAlts.putAll(extraTernaryAlts);
		}
		opPrecRuleAlts.putAll(core.suffixAlts);
		for (Map.Entry<Integer, LeftRecursiveRuleAltInfo> entry : opPrecRuleAlts.entrySet()) {
			int alt = entry.getKey().intValue();
			LeftRecursiveRuleAltInfo altInfo = entry.getValue();
			int opPrec = core.precedence(alt);
			ST altST = recRuleTemplates.getInstanceOf("recRuleAlt");
			ST predST = codegenTemplates.getInstanceOf("recRuleAltPredicate");
			predST.add("opPrec", opPrec);
			predST.add("ruleName", core.ruleName);
			altST.add("pred", predST);
			altST.add("alt", altInfo);
			altST.add("precOption", LeftRecursiveRuleTransformer.PRECEDENCE_OPTION_NAME);
			altST.add("opPrec", opPrec);
			ruleST.add("opAlts", altST);
		}

		ruleST.add("primaryAlts", core.prefixAndOtherAlts);

		String rendered = ruleST.render();
		if (core.tool != null && core.tool.log) {
			core.tool.log("left-recursion", rendered);
		}
		return rendered;
	}

	/**
	 * Adds precedence arg to rules.
	 *
	 * @param t the {@code AltAST} value
	 * @param prec the prec
	 * @return the resulting {@code AltAST}
	 */
	public AltAST addPrecedenceArgToRules(AltAST t, int prec) {
		return core.addPrecedenceArgToRules(t, prec);
	}

	/**
	 * Match (RULE RULE_REF (BLOCK (ALT .*) (ALT RULE_REF[self] .*) (ALT .*)))
	 * Match (RULE RULE_REF (BLOCK (ALT .*) (ALT (ASSIGN ID RULE_REF[self]) .*) (ALT .*)))
	 *
	 * @param t grammar AST node
	 * @param ruleName name of the rule being matched or created
	 * @return {@code true} when immediate recursive rule refs is present
	 */
	public static boolean hasImmediateRecursiveRuleRefs(GrammarAST t, String ruleName) {
		return DirectLeftRecursiveRuleAnalyzer.hasImmediateRecursiveRuleRefs(t, ruleName);
	}

	/**
	 * Strips left recursion.
	 *
	 * @param altAST alternative AST to strip or relabel
	 * @return the resulting {@code GrammarAST}
	 */
	public GrammarAST stripLeftRecursion(GrammarAST altAST) {
		return core.stripLeftRecursion(altAST);
	}

	/** Strip last 2 tokens if → label; alter indexes in altAST
	 *
	 * @param altAST alternative AST to strip or relabel
	 */
	public void stripAltLabel(GrammarAST altAST) {
		core.stripAltLabel(altAST);
	}

	/**
	 * Draws {@code text} at the given point.
	 *
	 * @param t grammar AST node
	 * @return the resulting {@code String}
	 */
	public String text(GrammarAST t) {
		return core.text(t);
	}

	/**
	 * Returns the precedence of alternative {@code alt}.
	 *
	 * @param alt alternative being built
	 * @return the precedence of alternative {@code alt}
	 */
	public int precedence(int alt) {
		return numAlts-alt+1;
	}

	// Assumes left assoc
	/**
	 * Returns the precedence passed to the next recursive call of alternative {@code alt}.
	 *
	 * @param alt alternative being built
	 * @return the precedence passed to the next recursive call of alternative {@code alt}
	 */
	public int nextPrecedence(int alt) {
		int p = precedence(alt);
		if ( altAssociativity.get(alt)==ASSOC.right ) return p;
		return p+1;
	}

	/**
	 * Returns the debug text of this left-recursive rule analyzer.
	 *
	 * @return the debug text of this left-recursive rule analyzer
	 */
	@Override
	public String toString() {
		return "PrecRuleOperatorCollector{" +
			   "binaryAlts=" + binaryAlts +
			   ", ternaryAlts=" + ternaryAlts +
			   ", suffixAlts=" + suffixAlts +
			   ", prefixAndOtherAlts=" +prefixAndOtherAlts+
			   '}';
	}
}
