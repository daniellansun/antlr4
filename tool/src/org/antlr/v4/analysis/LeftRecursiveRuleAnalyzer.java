/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.Token;
import org.antlr.runtime.TokenStream;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.runtime.tree.Tree;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.LeftRecursiveRuleWalker;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;
import org.antlr.v4.tool.ast.QuantifierAST;
import org.antlr.v4.tool.ast.RuleRefAST;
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
		this.tokenStream = ruleAST.g.tokenStream;
		if (this.tokenStream == null) {
			throw new NullPointerException("grammar must have a token stream");
		}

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
		recRuleTemplates = getCachedRecRuleTemplates();
		if ( !recRuleTemplates.isDefined("recRule") ) {
			tool.errMgr.toolError(ErrorType.MISSING_CODE_GEN_TEMPLATES, "LeftRecursiveRules");
		}

		// use codegen to get correct language templates; that's it though
		CodeGenerator gen = new CodeGenerator(tool, null, language);
		STGroup templates = gen.getTemplates();
		if (templates == null) {
			// this class will still operate using Java templates
			templates = new CodeGenerator(tool, null, "Java").getTemplates();
			assert templates != null;
		}

		codegenTemplates = templates;
	}

	/**
	 * Sets {@code retvals}.
	 *
	 * @param t grammar AST node
	 */
	@Override
	public void setReturnValues(GrammarAST t) {
		retvals = t;
	}

	/**
	 * Sets the alt assoc.
	 *
	 * @param t the {@code AltAST} value
	 * @param alt alternative being built
	 */
	@Override
	public void setAltAssoc(AltAST t, int alt) {
		ASSOC assoc = ASSOC.left;
		if ( t.getOptions()!=null ) {
			String a = t.getOptionString("assoc");
			if ( a!=null ) {
				if ( a.equals(ASSOC.right.toString()) ) {
					assoc = ASSOC.right;
				}
				else if ( a.equals(ASSOC.left.toString()) ) {
					assoc = ASSOC.left;
				}
				else {
					tool.errMgr.grammarError(ErrorType.ILLEGAL_OPTION_VALUE, t.g.fileName, t.getOptionAST("assoc").getToken(), "assoc", assoc);
				}
			}
		}

		if ( altAssociativity.get(alt)!=null && altAssociativity.get(alt)!=assoc ) {
			tool.errMgr.toolError(ErrorType.INTERNAL_ERROR, "all operators of alt " + alt + " of left-recursive rule must have same associativity");
		}
		altAssociativity.put(alt, assoc);

//		System.out.println("setAltAssoc: op " + alt + ": " + t.getText()+", assoc="+assoc);
	}

	/**
	 * Records the binary alternative alt.
	 *
	 * @param originalAltTree the original alt tree
	 * @param alt alternative being built
	 */
	@Override
	public void binaryAlt(AltAST originalAltTree, int alt) {
		AltAST altTree = (AltAST)originalAltTree.dupTree();
		String altLabel = altTree.altLabel!=null ? altTree.altLabel.getText() : null;

		String label = null;
		boolean isListLabel = false;
		GrammarAST lrlabel = stripLeftRecursion(altTree);
		if ( lrlabel!=null ) {
			label = lrlabel.getText();
			isListLabel = lrlabel.getParent().getType() == PLUS_ASSIGN;
			leftRecursiveRuleRefLabels.add(Tuple.create(lrlabel,altLabel));
		}

		stripAltLabel(altTree);

		// rewrite e to be e_[rec_arg]
		int nextPrec = nextPrecedence(alt);
		altTree = addPrecedenceArgToRules(altTree, nextPrec);

		stripAltLabel(altTree);
		String altText = text(altTree);
		altText = altText.trim();
		LeftRecursiveRuleAltInfo a =
			new LeftRecursiveRuleAltInfo(alt, altText, label, altLabel, isListLabel, originalAltTree);
		a.nextPrec = nextPrec;
		binaryAlts.put(alt, a);
		//System.out.println("binaryAlt " + alt + ": " + altText + ", rewrite=" + rewriteText);
	}

	/**
	 * Records the prefix alternative alt.
	 *
	 * @param originalAltTree the original alt tree
	 * @param alt alternative being built
	 */
	@Override
	public void prefixAlt(AltAST originalAltTree, int alt) {
		AltAST altTree = (AltAST)originalAltTree.dupTree();
		stripAltLabel(altTree);

		int nextPrec = precedence(alt);
		// rewrite e to be e_[prec]
		altTree = addPrecedenceArgToRules(altTree, nextPrec);
		String altText = text(altTree);
		altText = altText.trim();
		String altLabel = altTree.altLabel!=null ? altTree.altLabel.getText() : null;
		LeftRecursiveRuleAltInfo a =
			new LeftRecursiveRuleAltInfo(alt, altText, null, altLabel, false, originalAltTree);
		a.nextPrec = nextPrec;
		prefixAndOtherAlts.add(a);
		//System.out.println("prefixAlt " + alt + ": " + altText + ", rewrite=" + rewriteText);
	}

	/**
	 * Records the suffix alternative alt.
	 *
	 * @param originalAltTree the original alt tree
	 * @param alt alternative being built
	 */
	@Override
	public void suffixAlt(AltAST originalAltTree, int alt) {
		AltAST altTree = (AltAST)originalAltTree.dupTree();
		String altLabel = altTree.altLabel!=null ? altTree.altLabel.getText() : null;

		String label = null;
		boolean isListLabel = false;
		GrammarAST lrlabel = stripLeftRecursion(altTree);
		if ( lrlabel!=null ) {
			label = lrlabel.getText();
			isListLabel = lrlabel.getParent().getType() == PLUS_ASSIGN;
			leftRecursiveRuleRefLabels.add(Tuple.create(lrlabel,altLabel));
		}
		stripAltLabel(altTree);
		String altText = text(altTree);
		altText = altText.trim();
		LeftRecursiveRuleAltInfo a =
			new LeftRecursiveRuleAltInfo(alt, altText, label, altLabel, isListLabel, originalAltTree);
		suffixAlts.put(alt, a);
//		System.out.println("suffixAlt " + alt + ": " + altText + ", rewrite=" + rewriteText);
	}

	/**
	 * Records an alternative that is not a direct left-recursive pattern.
	 *
	 * @param originalAltTree the original alt tree
	 * @param alt alternative being built
	 */
	@Override
	public void otherAlt(AltAST originalAltTree, int alt) {
		AltAST altTree = (AltAST)originalAltTree.dupTree();
		stripAltLabel(altTree);
		String altText = text(altTree);
		String altLabel = altTree.altLabel!=null ? altTree.altLabel.getText() : null;
		LeftRecursiveRuleAltInfo a =
			new LeftRecursiveRuleAltInfo(alt, altText, null, altLabel, false, originalAltTree);
		// We keep other alts with prefix alts since they are all added to the start of the generated rule, and
		// we want to retain any prior ordering between them
		prefixAndOtherAlts.add(a);
//		System.out.println("otherAlt " + alt + ": " + altText);
	}

	// --------- get transformed rules ----------------

	/**
	 * Returns the artificial op prec rule.
	 *
	 * @return the artificial op prec rule
	 */
	public String getArtificialOpPrecRule() {
		if (recRuleTemplates == null && codegenTemplates == null) {
			String rendered = renderJavaArtificialOpPrecRule();
			if (tool.log) {
				tool.log("left-recursion", rendered);
			}
			return rendered;
		}
		ST ruleST = recRuleTemplates.getInstanceOf("recRule");
		ruleST.add("ruleName", ruleName);
		ST ruleArgST = codegenTemplates.getInstanceOf("recRuleArg");
		ruleST.add("argName", ruleArgST);
		ST setResultST = codegenTemplates.getInstanceOf("recRuleSetResultAction");
		ruleST.add("setResultAction", setResultST);
		ruleST.add("userRetvals", retvals);

		LinkedHashMap<Integer, LeftRecursiveRuleAltInfo> opPrecRuleAlts = new LinkedHashMap<Integer, LeftRecursiveRuleAltInfo>();
		opPrecRuleAlts.putAll(binaryAlts);
		opPrecRuleAlts.putAll(ternaryAlts);
		opPrecRuleAlts.putAll(suffixAlts);
		for (int alt : opPrecRuleAlts.keySet()) {
			LeftRecursiveRuleAltInfo altInfo = opPrecRuleAlts.get(alt);
			ST altST = recRuleTemplates.getInstanceOf("recRuleAlt");
			ST predST = codegenTemplates.getInstanceOf("recRuleAltPredicate");
			predST.add("opPrec", precedence(alt));
			predST.add("ruleName", ruleName);
			altST.add("pred", predST);
			altST.add("alt", altInfo);
			altST.add("precOption", LeftRecursiveRuleTransformer.PRECEDENCE_OPTION_NAME);
			altST.add("opPrec", precedence(alt));
			ruleST.add("opAlts", altST);
		}

		ruleST.add("primaryAlts", prefixAndOtherAlts);

		String rendered = ruleST.render();
		if (tool.log) {
			tool.log("left-recursion", rendered);
		}
		return rendered;
	}

	private String renderJavaArtificialOpPrecRule() {
		StringBuilder sb = new StringBuilder(256);
		sb.append(ruleName);
		if (retvals != null) {
			sb.append(" returns [").append(retvals).append(']');
		}
		sb.append("\n    :   ( {} ");
		for (int i = 0, n = prefixAndOtherAlts.size(); i < n; i++) {
			if (i > 0) {
				sb.append("\n        | ");
			}
			sb.append(prefixAndOtherAlts.get(i).altText).append(' ');
		}
		sb.append("\n        )\n        (\n          ");
		LinkedHashMap<Integer, LeftRecursiveRuleAltInfo> opPrecRuleAlts =
			new LinkedHashMap<Integer, LeftRecursiveRuleAltInfo>(
				binaryAlts.size() + ternaryAlts.size() + suffixAlts.size() + 4);
		opPrecRuleAlts.putAll(binaryAlts);
		opPrecRuleAlts.putAll(ternaryAlts);
		opPrecRuleAlts.putAll(suffixAlts);
		boolean first = true;
		for (Map.Entry<Integer, LeftRecursiveRuleAltInfo> entry : opPrecRuleAlts.entrySet()) {
			if (!first) {
				sb.append("\n        | ");
			}
			first = false;
			int opPrec = precedence(entry.getKey().intValue());
			sb.append("{_prec(").append(opPrec).append(")}?<")
				.append(LeftRecursiveRuleTransformer.PRECEDENCE_OPTION_NAME).append('=').append(opPrec)
				.append("> ").append(entry.getValue().altText);
		}
		sb.append("\n        )*\n    ;");
		return sb.toString();
	}

	/**
	 * Adds precedence arg to rules.
	 *
	 * @param t the {@code AltAST} value
	 * @param prec the prec
	 * @return the resulting {@code AltAST}
	 */
	public AltAST addPrecedenceArgToRules(AltAST t, int prec) {
		if ( t==null ) return null;
		// get all top-level rule refs from ALT
		List<GrammarAST> outerAltRuleRefs = t.getNodesWithTypePreorderDFS(IntervalSet.of(RULE_REF));
		for (GrammarAST x : outerAltRuleRefs) {
			RuleRefAST rref = (RuleRefAST)x;
			boolean recursive = rref.getText().equals(ruleName);
			boolean rightmost = rref == outerAltRuleRefs.get(outerAltRuleRefs.size()-1);
			if ( recursive && rightmost ) {
				GrammarAST dummyValueNode = new GrammarAST(new CommonToken(ANTLRParser.INT, ""+prec));
				rref.setOption(LeftRecursiveRuleTransformer.PRECEDENCE_OPTION_NAME, dummyValueNode);
			}
		}
		return t;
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
		if ( t==null ) return false;
		GrammarAST blk = (GrammarAST)t.getFirstChildWithType(BLOCK);
		if ( blk==null ) return false;
		int n = blk.getChildren().size();
		for (int i = 0; i < n; i++) {
			GrammarAST alt = (GrammarAST)blk.getChildren().get(i);
			Tree first = alt.getChild(0);
			if ( first==null ) continue;
			if (first.getType() == ELEMENT_OPTIONS) {
				first = alt.getChild(1);
				if (first == null) {
					continue;
				}
			}
			if ( first.getType()==RULE_REF && first.getText().equals(ruleName) ) return true;
			Tree rref = first.getChild(1);
			if ( rref!=null && rref.getType()==RULE_REF && rref.getText().equals(ruleName) ) return true;
		}
		return false;
	}

	// TODO: this strips the tree properly, but since text()
	// uses the start of stop token index and gets text from that
	// ineffectively ignores this routine.
	/**
	 * Strips left recursion.
	 *
	 * @param altAST alternative AST to strip or relabel
	 * @return the resulting {@code GrammarAST}
	 */
	public GrammarAST stripLeftRecursion(GrammarAST altAST) {
		GrammarAST lrlabel=null;
		GrammarAST first = (GrammarAST)altAST.getChild(0);
		int leftRecurRuleIndex = 0;
		if ( first.getType() == ELEMENT_OPTIONS ) {
			first = (GrammarAST)altAST.getChild(1);
			leftRecurRuleIndex = 1;
		}
		Tree rref = first.getChild(1); // if label=rule
		if ( (first.getType()==RULE_REF && first.getText().equals(ruleName)) ||
			 (rref!=null && rref.getType()==RULE_REF && rref.getText().equals(ruleName)) )
		{
			if ( first.getType()==ASSIGN || first.getType()==PLUS_ASSIGN ) lrlabel = (GrammarAST)first.getChild(0);
			// remove rule ref (first child unless options present)
			altAST.deleteChild(leftRecurRuleIndex);
			// reset index so it prints properly (sets token range of
			// ALT to start to right of left recur rule we deleted)
			GrammarAST newFirstChild = (GrammarAST)altAST.getChild(leftRecurRuleIndex);
			altAST.setTokenStartIndex(newFirstChild.getTokenStartIndex());
		}
		return lrlabel;
	}

	/** Strip last 2 tokens if → label; alter indexes in altAST
	 *
	 * @param altAST alternative AST to strip or relabel
	 */
	public void stripAltLabel(GrammarAST altAST) {
		int start = altAST.getTokenStartIndex();
		int stop = altAST.getTokenStopIndex();
		if (start < 0 || stop < start) {
			return;
		}
		// find =>
		for (int i=stop; i>=start; i--) {
			if ( tokenStream.get(i).getType()==POUND ) {
				altAST.setTokenStopIndex(i-1);
				return;
			}
		}
	}

	/**
	 * Draws {@code text} at the given point.
	 *
	 * @param t grammar AST node
	 * @return the resulting {@code String}
	 */
	public String text(GrammarAST t) {
		if ( t==null ) return "";

		int tokenStartIndex = t.getTokenStartIndex();
		int tokenStopIndex = t.getTokenStopIndex();
		if ( tokenStartIndex < 0 || tokenStopIndex < tokenStartIndex ) {
			StringBuilder sb = new StringBuilder(64);
			renderSynthesizedAst(t, sb);
			return sb.toString();
		}

		// Single-pass preorder DFS collecting ELEMENT_OPTIONS ignore ranges,
		// label no-option indices, and first-occurrence tokenIndex -> GrammarAST mapping.
		IntervalSet ignore = new IntervalSet();
		IntervalSet noOptions = new IntervalSet();
		int span = tokenStopIndex - tokenStartIndex + 1;
		GrammarAST[] byTokenIdx = (span > 0 && span <= 4096) ? new GrammarAST[span] : null;
		Map<Integer, GrammarAST> byTokenMap = byTokenIdx == null ? new HashMap<Integer, GrammarAST>() : null;
		indexAltSubtree(t, tokenStartIndex, span, byTokenIdx, byTokenMap, ignore, noOptions);

		StringBuilder buf = new StringBuilder();
		StringBuilder elementOptions = new StringBuilder();
		int i = tokenStartIndex;
		while ( i <= tokenStopIndex ) {
			if ( ignore.contains(i) ) {
				i++;
				continue;
			}

			Token tok = tokenStream.get(i);

			// Compute/hold any element options
			elementOptions.setLength(0);
			if (!noOptions.contains(i)) {
				int tokIdx = tok.getTokenIndex();
				GrammarAST node;
				if (byTokenIdx != null) {
					int rel = tokIdx - tokenStartIndex;
					node = (rel >= 0 && rel < span) ? byTokenIdx[rel] : t.getNodeWithTokenIndex(tokIdx);
				}
				else {
					node = byTokenMap.get(Integer.valueOf(tokIdx));
				}
				if ( node!=null &&
					 (tok.getType()==TOKEN_REF ||
					  tok.getType()==STRING_LITERAL ||
					  tok.getType()==RULE_REF) )
				{
					elementOptions.append("tokenIndex=").append(tokIdx);
				}

				if ( node instanceof GrammarASTWithOptions ) {
					GrammarASTWithOptions o = (GrammarASTWithOptions)node;
					for (Map.Entry<String, GrammarAST> entry : o.getOptions().entrySet()) {
						if (elementOptions.length() > 0) {
							elementOptions.append(',');
						}

						elementOptions.append(entry.getKey());
						elementOptions.append('=');
						elementOptions.append(entry.getValue().getText());
					}
				}
			}

			buf.append(tok.getText()); // add actual text of the current token to the rewritten alternative
			i++;                       // move to the next token

			// Are there args on a rule?
			if ( tok.getType()==RULE_REF && i<=tokenStopIndex && tokenStream.get(i).getType()==ARG_ACTION ) {
				buf.append('[').append(tokenStream.get(i).getText()).append(']');
				i++;
			}

			// now that we have the actual element, we can add the options.
			if (elementOptions.length() > 0) {
				buf.append('<').append(elementOptions).append('>');
			}
		}
		return buf.toString();
	}

	private static void indexAltSubtree(GrammarAST node,
										int baseIndex,
										int span,
										GrammarAST[] byTokenIdx,
										Map<Integer, GrammarAST> byTokenMap,
										IntervalSet ignore,
										IntervalSet noOptions)
	{
		Token tok = node.getToken();
		if (tok != null) {
			int idx = tok.getTokenIndex();
			if (byTokenIdx != null) {
				int rel = idx - baseIndex;
				if (rel >= 0 && rel < span && byTokenIdx[rel] == null) {
					byTokenIdx[rel] = node;
				}
			}
			else {
				Integer key = Integer.valueOf(idx);
				if (!byTokenMap.containsKey(key)) {
					byTokenMap.put(key, node);
				}
			}
		}
		int type = node.getType();
		if (type == ELEMENT_OPTIONS) {
			ignore.add(node.getTokenStartIndex(), node.getTokenStopIndex());
		}
		else if ((type == ASSIGN || type == PLUS_ASSIGN) && node.getChildCount() > 0) {
			noOptions.add(node.getChild(0).getTokenStartIndex());
		}
		int n = node.getChildCount();
		for (int c = 0; c < n; c++) {
			indexAltSubtree((GrammarAST) node.getChild(c), baseIndex, span, byTokenIdx, byTokenMap, ignore, noOptions);
		}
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

	private static void renderSynthesizedAst(GrammarAST node, StringBuilder sb) {
		if (node == null) {
			return;
		}
		int t = node.getType();
		switch (t) {
			case EPSILON:
				return;
			case ALT:
				renderSynthesizedAlt(node, sb);
				return;
			case BLOCK:
				renderSynthesizedBlock(node, sb);
				return;
			case OPTIONAL:
			case CLOSURE:
			case POSITIVE_CLOSURE:
				renderSynthesizedQuantifier(node, t, sb);
				return;
			case NOT:
				sb.append('~');
				if (node.getChildCount() > 0) {
					renderSynthesizedAst((GrammarAST) node.getChild(0), sb);
				}
				return;
			case ASSIGN:
			case PLUS_ASSIGN:
				if (node.getChildCount() == 2) {
					sb.append(node.getChild(0).getText()).append(t == ASSIGN ? '=' : "+=");
					renderSynthesizedAst((GrammarAST) node.getChild(1), sb);
				}
				return;
			case SET:
				renderSynthesizedSet(node, sb);
				return;
			case RULE_REF:
			case TOKEN_REF:
			case STRING_LITERAL:
			case WILDCARD:
				renderSynthesizedAtom(node, t, sb);
				return;
			case ACTION:
			case SEMPRED:
				sb.append(node.getText());
				if (t == SEMPRED) {
					sb.append('?');
				}
				return;
			default:
				if (node.getText() != null) {
					sb.append(node.getText());
				}
				return;
		}
	}

	private static void renderSynthesizedAlt(GrammarAST node, StringBuilder sb) {
		for (int i = 0, n = node.getChildCount(); i < n; i++) {
			GrammarAST c = (GrammarAST) node.getChild(i);
			if (c == null || c.getType() == ELEMENT_OPTIONS || c.getType() == EPSILON) {
				continue;
			}
			if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ' ' && sb.charAt(sb.length() - 1) != '(') {
				sb.append(' ');
			}
			renderSynthesizedAst(c, sb);
		}
	}

	private static void renderSynthesizedBlock(GrammarAST node, StringBuilder sb) {
		sb.append('(');
		boolean firstAlt = true;
		for (int i = 0, n = node.getChildCount(); i < n; i++) {
			GrammarAST c = (GrammarAST) node.getChild(i);
			if (c == null || c.getType() == OPTIONS) {
				continue;
			}
			if (!firstAlt) {
				sb.append(" | ");
			}
			firstAlt = false;
			renderSynthesizedAst(c, sb);
		}
		sb.append(')');
	}

	private static void renderSynthesizedQuantifier(GrammarAST node, int t, StringBuilder sb) {
		if (node.getChildCount() > 0) {
			renderSynthesizedAst((GrammarAST) node.getChild(0), sb);
		}
		sb.append(t == OPTIONAL ? '?' : (t == CLOSURE ? '*' : '+'));
		if (node instanceof QuantifierAST && !((QuantifierAST) node).isGreedy()) {
			sb.append('?');
		}
	}

	private static void renderSynthesizedSet(GrammarAST node, StringBuilder sb) {
		sb.append('(');
		for (int i = 0, n = node.getChildCount(); i < n; i++) {
			if (i > 0) {
				sb.append(" | ");
			}
			renderSynthesizedAst((GrammarAST) node.getChild(i), sb);
		}
		sb.append(')');
	}

	private static void renderSynthesizedAtom(GrammarAST node, int t, StringBuilder sb) {
		sb.append(node.getText());
		if (t == RULE_REF) {
			GrammarAST arg = (GrammarAST) node.getFirstChildWithType(ARG_ACTION);
			if (arg != null) {
				sb.append('[').append(arg.getText()).append(']');
			}
		}
		if (node instanceof GrammarASTWithOptions) {
			Map<String, GrammarAST> opts = ((GrammarASTWithOptions) node).getOptions();
			if (opts != null && !opts.isEmpty()) {
				sb.append('<');
				boolean first = true;
				for (Map.Entry<String, GrammarAST> e : opts.entrySet()) {
					if (!first) {
						sb.append(',');
					}
					first = false;
					sb.append(e.getKey());
					if (e.getValue() != null) {
						sb.append('=').append(e.getValue().getText());
					}
				}
				sb.append('>');
			}
		}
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
