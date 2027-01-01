/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.RecognitionException;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.misc.OrderedHashMap;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.Antlr3GrammarParserFallback;
import org.antlr.v4.parse.DirectG4Parser;
import org.antlr.v4.parse.ScopeParser;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.semantics.SemanticPipeline;
import org.antlr.v4.tool.AttributeDict;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.GrammarTransformPipeline;
import org.antlr.v4.tool.LabelElementPair;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/** Remove left-recursive rule refs, add precedence args to recursive rule refs.
 *  Rewrite rule so we can create ATN.
 *
 *  MODIFIES grammar AST in place.
 */
public class LeftRecursiveRuleTransformer {
	/**
	 * Precedence option name of this left-recursive rule transformer.
	 */
	public static final String PRECEDENCE_OPTION_NAME = "p";
	/**
	 * Tokenindex option name of this left-recursive rule transformer.
	 */
	public static final String TOKENINDEX_OPTION_NAME = "tokenIndex";

	/**
	 * AST of this left-recursive rule transformer.
	 */
	public GrammarRootAST ast;
	/**
	 * Rules of this left-recursive rule transformer.
	 */
	public Collection<Rule> rules;
	/**
	 * G of this left-recursive rule transformer.
	 */
	public Grammar g;
	/**
	 * Tool of this left-recursive rule transformer.
	 */
	public Tool tool;

	/**
	 * Creates a left-recursive rule transformer from {@code ast}, {@code rules}, {@code g}.
	 *
	 * @param ast grammar AST to convert or walk
	 * @param rules the rules
	 * @param g grammar being processed
	 */
	public LeftRecursiveRuleTransformer(GrammarRootAST ast, Collection<Rule> rules, Grammar g) {
		this.ast = ast;
		this.rules = rules;
		this.g = g;
		this.tool = g.tool;
	}

	/**
	 * Rewrites left-recursive rules.
	 */
	public void translateLeftRecursiveRules() {
		String language = g.getOptionString("language");
		// translate all recursive rules
		Set<String> leftRecursiveRuleNames = null;
		for (Rule r : rules) {
			if ( !Grammar.isTokenName(r.name) ) {
				if ( DirectLeftRecursiveRuleAnalyzer.hasImmediateRecursiveRuleRefs(r.ast, r.name) ) {
					boolean fitsPattern = translateLeftRecursiveRule(ast, (LeftRecursiveRule)r, language);
					if ( fitsPattern ) {
						if ( leftRecursiveRuleNames == null ) {
							leftRecursiveRuleNames = new HashSet<String>();
						}
						leftRecursiveRuleNames.add(r.name);
					}
					else {
						// report an error when non-conforming direct left-recursion exists
						String fileName = r.ast.g != null ? r.ast.g.fileName : g.fileName;
						tool.errMgr.grammarError(ErrorType.NONCONFORMING_LR_RULE, fileName, ((GrammarAST)r.ast.getChild(0)).token, r.name);
					}
				}
			}
		}

		if ( leftRecursiveRuleNames == null ) {
			return;
		}

		// update all refs to recursive rules to have [0] argument
		for (GrammarAST r : ast.getNodesWithType(ANTLRParser.RULE_REF)) {
			if ( r.getParent().getType()==ANTLRParser.RULE ) continue; // must be rule def
			if ( ((GrammarASTWithOptions)r).getOptionString(PRECEDENCE_OPTION_NAME) != null ) continue; // already has arg; must be in rewritten rule
			if ( leftRecursiveRuleNames.contains(r.getText()) ) {
				// found ref to recursive rule not already rewritten with arg
				((GrammarASTWithOptions)r).setOption(PRECEDENCE_OPTION_NAME, new GrammarAST(new CommonToken(ANTLRParser.INT, "0")));
			}
		}
	}

	private String cachedDeferLanguage;
	private Boolean cachedDeferJavaTemplates;

	private boolean canDeferJavaTemplates(String language) {
		if (cachedDeferJavaTemplates != null
				&& (language == cachedDeferLanguage || (language != null && language.equals(cachedDeferLanguage)))) {
			return cachedDeferJavaTemplates.booleanValue();
		}
		boolean result;
		if ((language != null && !CodeGenerator.DEFAULT_LANGUAGE.equals(language))
				|| tool == null || tool.isStGroupDebugActive()) {
			result = false;
		}
		else {
			Target target = new CodeGenerator(tool, null, CodeGenerator.DEFAULT_LANGUAGE).getTarget();
			result = target != null && target.getClass() == JavaTarget.class;
		}
		cachedDeferLanguage = language;
		cachedDeferJavaTemplates = Boolean.valueOf(result);
		return result;
	}

	/** Return true if successful
	 *
	 * @param ast grammar AST to convert or walk
	 * @param r the {@code LeftRecursiveRule} value
	 * @param language target language name used to load templates
	 * @return true if successful
	 */
	public boolean translateLeftRecursiveRule(GrammarRootAST ast,
											  LeftRecursiveRule r,
											  String language)
	{
		//tool.log("grammar", ruleAST.toStringTree());
		GrammarAST prevRuleAST = r.ast;
		String ruleName = prevRuleAST.getChild(0).getText();
		boolean deferJava = canDeferJavaTemplates(language);
		final String newRuleText;
		final List<LeftRecursiveRuleAltInfo> primaryAlts;
		final LinkedHashMap<Integer, LeftRecursiveRuleAltInfo> binAlts;
		final LinkedHashMap<Integer, LeftRecursiveRuleAltInfo> ternAlts;
		final LinkedHashMap<Integer, LeftRecursiveRuleAltInfo> sufAlts;
		final List<Tuple2<GrammarAST, String>> lrLabels;
		if (deferJava) {
			DirectLeftRecursiveRuleAnalyzer direct =
				new DirectLeftRecursiveRuleAnalyzer(prevRuleAST, tool, ruleName);
			if (!direct.analyzeRule(prevRuleAST)) {
				return false;
			}
			newRuleText = direct.renderJavaArtificialOpPrecRule();
			primaryAlts = direct.prefixAndOtherAlts;
			binAlts = direct.binaryAlts;
			ternAlts = direct.ternaryAlts;
			sufAlts = direct.suffixAlts;
			lrLabels = direct.leftRecursiveRuleRefLabels;
		}
		else {
			LeftRecursiveRuleAnalyzer leftRecursiveRuleWalker =
				new LeftRecursiveRuleAnalyzer(prevRuleAST, tool, ruleName, language, false);
			boolean isLeftRec;
			try {
				isLeftRec = leftRecursiveRuleWalker.rec_rule();
			}
			catch (RecognitionException re) {
				isLeftRec = false; // didn't match; oh well
			}
			if ( !isLeftRec ) return false;
			newRuleText = leftRecursiveRuleWalker.getArtificialOpPrecRule();
			primaryAlts = leftRecursiveRuleWalker.prefixAndOtherAlts;
			binAlts = leftRecursiveRuleWalker.binaryAlts;
			ternAlts = leftRecursiveRuleWalker.ternaryAlts;
			sufAlts = leftRecursiveRuleWalker.suffixAlts;
			lrLabels = leftRecursiveRuleWalker.leftRecursiveRuleRefLabels;
		}

		// Before replacing the AST, make sure to preserve the baseContext option
		r.setBaseContext(r.getBaseContext());

		// replace old rule's AST; first create text of altered rule
		GrammarAST RULES = (GrammarAST)ast.getFirstChildWithType(ANTLRParser.RULES);
//		System.out.println("created: "+newRuleText);
		// now parse within the context of the grammar that originally created
		// the AST we are transforming. This could be an imported grammar so
		// we cannot just reference this.g because the role might come from
		// the imported grammar and not the root grammar (this.g)
		RuleAST t = parseArtificialRule(prevRuleAST.g, newRuleText);

		// reuse the name token from the original AST since it refers to the proper source location in the original grammar
		((GrammarAST)t.getChild(0)).token = ((GrammarAST)prevRuleAST.getChild(0)).getToken();

		// preserve rule-level catch/finally clauses stripped by the artificial rule template
		copyExceptionGroup(prevRuleAST, t);

		// update grammar AST and set rule's AST.
		RULES.setChild(prevRuleAST.getChildIndex(), t);
		r.ast = t;

		// Reduce sets in newly created rule tree
		GrammarTransformPipeline transform = new GrammarTransformPipeline(g, g.tool);
		transform.reduceBlocksToSets(r.ast);
		transform.expandParameterizedLoops(r.ast);

		// Rerun semantic checks on the new rule
		org.antlr.v4.semantics.SemanticPipeline.checkTransformedRule(g, t);

		// track recursive alt info for codegen
		r.recPrimaryAlts = new ArrayList<LeftRecursiveRuleAltInfo>();
		r.recPrimaryAlts.addAll(primaryAlts);
		if (r.recPrimaryAlts.isEmpty()) {
			tool.errMgr.grammarError(ErrorType.NO_NON_LR_ALTS, g.fileName, ((GrammarAST)r.ast.getChild(0)).getToken(), r.name);
		}

		r.recOpAlts = new OrderedHashMap<Integer, LeftRecursiveRuleAltInfo>();
		r.recOpAlts.putAll(binAlts);
		r.recOpAlts.putAll(ternAlts);
		r.recOpAlts.putAll(sufAlts);

		// walk alt info records and set their altAST to point to appropriate ALT subtree
		// from freshly created AST
		setAltASTPointers(r, t);

		// update Rule to just one alt and add prec alt
		ActionAST arg = (ActionAST)r.ast.getFirstChildWithType(ANTLRParser.ARG_ACTION);
		if ( arg!=null ) {
			r.args = ScopeParser.parseTypedArgList(arg, arg.getText(), g);
			r.args.type = AttributeDict.DictType.ARG;
			r.args.ast = arg;
			arg.resolver = r.alt[1]; // todo: isn't this Rule or something?
		}

		// define labels on recursive rule refs we delete; they don't point to nodes of course
		// these are so $label in action translation works
		for (Tuple2<GrammarAST,String> pair : lrLabels) {
			GrammarAST labelNode = pair.getItem1();
			GrammarAST labelOpNode = (GrammarAST)labelNode.getParent();
			GrammarAST elementNode = (GrammarAST)labelOpNode.getChild(1);
			LabelElementPair lp = new LabelElementPair(g, labelNode, elementNode, labelOpNode.getType());
			r.alt[1].labelDefs.map(labelNode.getText(), lp);
		}
		// copy to rule from walker
		r.leftRecursiveRuleRefLabels = lrLabels;

		if (tool.log) {
			tool.log("grammar", "added: "+t.toStringTree());
		}
		return true;
	}

	private static void copyExceptionGroup(GrammarAST sourceRuleAST, RuleAST targetRuleAST) {
		boolean copied = false;
		for (int i = 0; i < sourceRuleAST.getChildCount(); i++) {
			GrammarAST child = (GrammarAST)sourceRuleAST.getChild(i);
			int childType = child.getType();
			if (childType == ANTLRParser.CATCH || childType == ANTLRParser.FINALLY) {
				targetRuleAST.addChild(child.dupTree());
				copied = true;
			}
		}
		if (copied) {
			targetRuleAST.freshenParentAndChildIndexesDeeply();
		}
	}

	/**
	 * Parses artificial rule.
	 *
	 * @param g grammar being processed
	 * @param ruleText the rule text
	 * @return the resulting {@code RuleAST}
	 */
	public RuleAST parseArtificialRule(final Grammar g, String ruleText) {
		RuleAST fast = DirectG4Parser.tryParseRule(ruleText);
		if (fast != null) {
			GrammarTransformPipeline.setGrammarPtr(g, fast);
			GrammarTransformPipeline.augmentTokensWithOriginalPosition(g, fast);
			return fast;
		}
		return Antlr3GrammarParserFallback.parseArtificialRule(tool, g, ruleText);
	}

	/**
	 * <pre>
	 * (RULE e int _p (returns int v)
	 * 	(BLOCK
	 * 	  (ALT
	 * 		(BLOCK
	 * 			(ALT INT {$v = $INT.int;})
	 * 			(ALT '(' (= x e) ')' {$v = $x.v;})
	 * 			(ALT ID))
	 * 		(* (BLOCK
	 *			(OPTIONS ...)
	 * 			(ALT {7 &gt;= $_p}? '*' (= b e) {$v = $a.v * $b.v;})
	 * 			(ALT {6 &gt;= $_p}? '+' (= b e) {$v = $a.v + $b.v;})
	 * 			(ALT {3 &gt;= $_p}? '++') (ALT {2 &gt;= $_p}? '--'))))))
	 * </pre>
	 *
	 * @param r the {@code LeftRecursiveRule} value
	 * @param t the {@code RuleAST} value
	 */
	public void setAltASTPointers(LeftRecursiveRule r, RuleAST t) {
//		System.out.println("RULE: "+t.toStringTree());
		BlockAST ruleBlk = (BlockAST)t.getFirstChildWithType(ANTLRParser.BLOCK);
		AltAST mainAlt = (AltAST)ruleBlk.getChild(0);
		BlockAST primaryBlk = (BlockAST)mainAlt.getChild(0);
		BlockAST opsBlk = (BlockAST)mainAlt.getChild(1).getChild(0); // (* BLOCK ...)
		for (int i = 0; i < r.recPrimaryAlts.size(); i++) {
			LeftRecursiveRuleAltInfo altInfo = r.recPrimaryAlts.get(i);
			altInfo.altAST = (AltAST)primaryBlk.getChild(i);
			altInfo.altAST.leftRecursiveAltInfo = altInfo;
			altInfo.originalAltAST.leftRecursiveAltInfo = altInfo;
//			altInfo.originalAltAST.parent = altInfo.altAST.parent;
//			System.out.println(altInfo.altAST.toStringTree());
		}
		for (int i = 0; i < r.recOpAlts.size(); i++) {
			LeftRecursiveRuleAltInfo altInfo = r.recOpAlts.getElement(i);
			altInfo.altAST = (AltAST)opsBlk.getChild(i);
			altInfo.altAST.leftRecursiveAltInfo = altInfo;
			altInfo.originalAltAST.leftRecursiveAltInfo = altInfo;
//			altInfo.originalAltAST.parent = altInfo.altAST.parent;
//			System.out.println(altInfo.altAST.toStringTree());
		}
	}

}
