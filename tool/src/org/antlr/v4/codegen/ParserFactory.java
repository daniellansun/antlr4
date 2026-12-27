/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.analysis.AnalysisPipeline;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AddToLabelList;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.InvokeRule;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.LabeledOp;
import org.antlr.v4.codegen.model.LeftFactoredRuleFunction;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.LeftUnfactoredRuleFunction;
import org.antlr.v4.codegen.model.MatchNotSet;
import org.antlr.v4.codegen.model.MatchSet;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SemPred;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.codegen.model.Wildcard;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.model.decl.RuleContextDecl;
import org.antlr.v4.codegen.model.decl.TokenDecl;
import org.antlr.v4.codegen.model.decl.TokenListDecl;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Alternative;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.TerminalAST;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Code-generation output model factory for ANTLR 4 parser rule and block templates. */
public class ParserFactory extends DefaultOutputModelFactory {
	private final Map<Rule, RuleFunction> ruleFunctions = new HashMap<Rule, RuleFunction>();

	/**
	 * Creates a parser factory bound to {@code gen}.
	 *
	 * @param gen code generator that owns this factory
	 */
	public ParserFactory(CodeGenerator gen) { super(gen); }

	/**
	 * Returns a new parser file model named {@code fileName}.
	 *
	 * @param fileName target file name
	 * @return parser file model
	 */
	@Override
	public ParserFile parserFile(String fileName) {
		return new ParserFile(this, fileName);
	}

	/**
	 * Returns a new parser model nested in {@code file}.
	 *
	 * @param file enclosing parser file
	 * @return parser model
	 */
	@Override
	public Parser parser(ParserFile file) {
		return new Parser(this, file);
	}

	/**
	 * Returns the cached rule function for {@code r}, creating a left-recursive,
	 * left-factored, unfactored, or ordinary function on first use.
	 *
	 * @param r grammar rule
	 * @return rule-function model
	 */
	@Override
	public RuleFunction rule(Rule r) {
		RuleFunction rf = ruleFunctions.get(r);
		if (rf != null) {
			return rf;
		}

		if ( r instanceof LeftRecursiveRule ) {
			rf = new LeftRecursiveRuleFunction(this, (LeftRecursiveRule)r);
		}
		else if (r.name.contains(ATNSimulator.RULE_LF_VARIANT_MARKER)) {
			rf = new LeftFactoredRuleFunction(this, r);
		}
		else if (r.name.contains(ATNSimulator.RULE_NOLF_VARIANT_MARKER)) {
			rf = new LeftUnfactoredRuleFunction(this, r);
		}
		else {
			rf = new RuleFunction(this, r);
		}

		ruleFunctions.put(r, rf);
		return rf;
	}

	/**
	 * Builds the empty alternative through {@link #alternative}.
	 *
	 * @param alt empty alternative
	 * @param outerMost {@code true} when the alternative is outermost
	 * @return alternative block
	 */
	@Override
	public CodeBlockForAlt epsilon(Alternative alt, boolean outerMost) {
		return alternative(alt, outerMost);
	}

	/**
	 * Starts an outermost or nested alternative block.
	 *
	 * @param alt grammar alternative
	 * @param outerMost {@code true} for an outermost alternative
	 * @return new alternative block
	 */
	@Override
	public CodeBlockForAlt alternative(Alternative alt, boolean outerMost) {
		if ( outerMost ) return new CodeBlockForOuterMostAlt(this, alt);
		return new CodeBlockForAlt(this);
	}

	/**
	 * Stores {@code ops} as the body of {@code blk}.
	 *
	 * @param blk alternative block
	 * @param ops operations collected for the alternative
	 * @return {@code blk}
	 */
	@Override
	public CodeBlockForAlt finishAlternative(CodeBlockForAlt blk, List<SrcOp> ops) {
		blk.ops = ops;
		return blk;
	}

	/**
	 * Wraps {@code ast} in an action operation.
	 *
	 * @param ast embedded action
	 * @return list containing that action
	 */
	@Override
	public List<SrcOp> action(ActionAST ast) { return list(new Action(this, ast)); }

	/**
	 * Wraps {@code ast} in a semantic-predicate operation.
	 *
	 * @param ast predicate action
	 * @return list containing that predicate
	 */
	@Override
	public List<SrcOp> sempred(ActionAST ast) { return list(new SemPred(this, ast)); }

	/**
	 * Builds a rule invocation, adding an implicit label and a list-add
	 * operation when the reference needs them.
	 *
	 * @param ID rule-reference node
	 * @param label label, or {@code null}
	 * @param args unused argument node; the invocation reads arguments from {@code ID}
	 * @return invoke operation, plus a list-add operation when the label is {@code +=}
	 */
	@Override
	public List<SrcOp> ruleRef(GrammarAST ID, GrammarAST label, GrammarAST args) {
		InvokeRule invokeOp = new InvokeRule(this, ID, label);
		// If no manual label and action refs as token/rule not label, we need to define implicit label
		if ( controller.needsImplicitLabel(ID, invokeOp) ) defineImplicitLabel(ID, invokeOp);
		AddToLabelList listLabelOp = getAddToListOpIfListLabelPresent(invokeOp, label);
		return list(invokeOp, listLabelOp);
	}

	/**
	 * Builds a token match and attaches labels.
	 *
	 * @param ID token-reference node
	 * @param labelAST label, or {@code null}
	 * @param args unused
	 * @return match operation, plus a list-add operation when the label is {@code +=}
	 */
	@Override
	public List<SrcOp> tokenRef(GrammarAST ID, GrammarAST labelAST, GrammarAST args) {
		return attachTokenLabels(ID, labelAST, new MatchToken(this, (TerminalAST) ID));
	}

	/**
	 * Creates a single-token declaration named {@code label}.
	 *
	 * @param label token label
	 * @return token declaration
	 */
	public Decl getTokenLabelDecl(String label) {
		return new TokenDecl(this, label);
	}

	/**
	 * Creates a token-list declaration for {@code label}.
	 *
	 * @param label element label, before the target list-name rewrite
	 * @return token-list declaration
	 */
	public TokenListDecl getTokenListLabelDecl(String label) {
		return new TokenListDecl(this, getTarget().getListLabel(label));
	}

	/**
	 * Builds a set match or a complemented set match and attaches labels.
	 *
	 * @param setAST set element
	 * @param labelAST label, or {@code null}
	 * @param invert {@code true} for {@code ~}
	 * @return match operation and any list-add operation
	 */
	@Override
	public List<SrcOp> set(GrammarAST setAST, GrammarAST labelAST, boolean invert) {
		MatchSet matchOp = invert ? new MatchNotSet(this, setAST) : new MatchSet(this, setAST);
		return attachTokenLabels(setAST, labelAST, matchOp);
	}

	/**
	 * Builds a wildcard match and attaches labels.
	 *
	 * @param ast wildcard node
	 * @param labelAST label, or {@code null}
	 * @return match operation and any list-add operation
	 */
	@Override
	public List<SrcOp> wildcard(GrammarAST ast, GrammarAST labelAST) {
		return attachTokenLabels(ast, labelAST, new Wildcard(this, ast));
	}

	private List<SrcOp> attachTokenLabels(GrammarAST ast, GrammarAST labelAST, MatchToken matchOp) {
		if ( labelAST!=null ) {
			String label = labelAST.getText();
			RuleFunction rf = getCurrentRuleFunction();
			// += must not declare both a Token and a List<Token> under the same
			// name; Decl.equals collapses them and templates call add on Token.
			if ( labelAST.parent.getType() == ANTLRParser.PLUS_ASSIGN ) {
				defineImplicitLabel(ast, matchOp);
				rf.addContextDecl(ast.getAltLabel(), getTokenListLabelDecl(label));
			}
			else {
				Decl d = getTokenLabelDecl(label);
				matchOp.labels.add(d);
				rf.addContextDecl(ast.getAltLabel(), d);
			}
		}
		if ( controller.needsImplicitLabel(ast, matchOp) ) defineImplicitLabel(ast, matchOp);
		AddToLabelList listLabelOp = getAddToListOpIfListLabelPresent(matchOp, labelAST);
		return list(matchOp, listLabelOp);
	}

	/**
	 * Builds an LL(1) choice when the decision lookaheads are disjoint and
	 * ATN forcing is off; otherwise builds a full-ATN choice. A label is
	 * declared on the choice and, for {@code +=}, as a list.
	 *
	 * @param blkAST alternative block
	 * @param alts alternative bodies
	 * @param labelAST label, or {@code null}
	 * @return choice model
	 */
	@Override
	public Choice getChoiceBlock(BlockAST blkAST, List<CodeBlockForAlt> alts, GrammarAST labelAST) {
		int decision = ((DecisionState)blkAST.atnState).decision;
		Choice c;
		if ( !g.tool.force_atn && AnalysisPipeline.disjoint(g.decisionLOOK.get(decision)) ) {
			c = getLL1ChoiceBlock(blkAST, alts);
		}
		else {
			c = getComplexChoiceBlock(blkAST, alts);
		}

		if ( labelAST!=null ) { // for x=(...), define x or x_list
			String label = labelAST.getText();
			Decl d = getTokenLabelDecl(label);
			c.label = d;
			getCurrentRuleFunction().addContextDecl(labelAST.getAltLabel(), d);
			if ( labelAST.parent.getType() == ANTLRParser.PLUS_ASSIGN  ) {
				String listLabel = getTarget().getListLabel(label);
				TokenListDecl l = new TokenListDecl(this, listLabel);
				getCurrentRuleFunction().addContextDecl(labelAST.getAltLabel(), l);
			}
		}

		return c;
	}

	/**
	 * Builds an LL(1) subrule when its lookaheads are disjoint and ATN forcing
	 * is off; otherwise builds a full-ATN subrule.
	 *
	 * @param ebnfRoot {@code ?}, {@code *}, or {@code +} root
	 * @param alts alternative bodies
	 * @return subrule choice
	 */
	@Override
	public Choice getEBNFBlock(GrammarAST ebnfRoot, List<CodeBlockForAlt> alts) {
		if (!g.tool.force_atn) {
			int decision;
			if ( ebnfRoot.getType()==ANTLRParser.POSITIVE_CLOSURE ) {
				decision = ((PlusLoopbackState)ebnfRoot.atnState).decision;
			}
			else if ( ebnfRoot.getType()==ANTLRParser.CLOSURE ) {
				decision = ((StarLoopEntryState)ebnfRoot.atnState).decision;
			}
			else {
				decision = ((DecisionState)ebnfRoot.atnState).decision;
			}

			if ( AnalysisPipeline.disjoint(g.decisionLOOK.get(decision)) ) {
				return getLL1EBNFBlock(ebnfRoot, alts);
			}
		}

		return getComplexEBNFBlock(ebnfRoot, alts);
	}

	/**
	 * Returns an LL(1) alternative block.
	 *
	 * @param blkAST block node
	 * @param alts alternative bodies
	 * @return LL(1) choice
	 */
	@Override
	public Choice getLL1ChoiceBlock(BlockAST blkAST, List<CodeBlockForAlt> alts) {
		return new LL1AltBlock(this, blkAST, alts);
	}

	/**
	 * Returns a full-ATN alternative block.
	 *
	 * @param blkAST block node
	 * @param alts alternative bodies
	 * @return complex choice
	 */
	@Override
	public Choice getComplexChoiceBlock(BlockAST blkAST, List<CodeBlockForAlt> alts) {
		return new AltBlock(this, blkAST, alts);
	}

	/**
	 * Returns an LL(1) optional, star, or plus. Multi-alternative star and
	 * plus fall back to the full-ATN form.
	 *
	 * @param ebnfRoot subrule root
	 * @param alts alternative bodies
	 * @return LL(1) subrule, or {@code null} when {@code ebnfRoot} is not a quantifier
	 */
	@Override
	public Choice getLL1EBNFBlock(GrammarAST ebnfRoot, List<CodeBlockForAlt> alts) {
		int ebnf = 0;
		if ( ebnfRoot!=null ) ebnf = ebnfRoot.getType();
		Choice c = null;
		switch ( ebnf ) {
			case ANTLRParser.OPTIONAL :
				if ( alts.size()==1 ) c = new LL1OptionalBlockSingleAlt(this, ebnfRoot, alts);
				else c = new LL1OptionalBlock(this, ebnfRoot, alts);
				break;
			case ANTLRParser.CLOSURE :
				if ( alts.size()==1 ) c = new LL1StarBlockSingleAlt(this, ebnfRoot, alts);
				else c = getComplexEBNFBlock(ebnfRoot, alts);
				break;
			case ANTLRParser.POSITIVE_CLOSURE :
				if ( alts.size()==1 ) c = new LL1PlusBlockSingleAlt(this, ebnfRoot, alts);
				else c = getComplexEBNFBlock(ebnfRoot, alts);
				break;
		}
		return c;
	}

	/**
	 * Returns a full-ATN optional, star, or plus.
	 *
	 * @param ebnfRoot subrule root
	 * @param alts alternative bodies
	 * @return complex subrule, or {@code null} when {@code ebnfRoot} is not a quantifier
	 */
	@Override
	public Choice getComplexEBNFBlock(GrammarAST ebnfRoot, List<CodeBlockForAlt> alts) {
		int ebnf = 0;
		if ( ebnfRoot!=null ) ebnf = ebnfRoot.getType();
		Choice c = null;
		switch ( ebnf ) {
			case ANTLRParser.OPTIONAL :
				c = new OptionalBlock(this, ebnfRoot, alts);
				break;
			case ANTLRParser.CLOSURE :
				c = new StarBlock(this, ebnfRoot, alts);
				break;
			case ANTLRParser.POSITIVE_CLOSURE :
				c = new PlusBlock(this, ebnfRoot, alts);
				break;
		}
		return c;
	}

	/**
	 * Returns an inline lookahead test for {@code look}.
	 *
	 * @param look lookahead set
	 * @param blkAST block the test guards
	 * @return list containing the test
	 */
	@Override
	public List<SrcOp> getLL1Test(IntervalSet look, GrammarAST blkAST) {
		return list(new TestSetInline(this, blkAST, look, gen.getTarget().getInlineTestSetWordSize()));
	}

	/**
	 * Returns whether the current alternative's actions mention {@code ID}
	 * and {@code op} has no explicit label.
	 *
	 * @param ID referenced element
	 * @param op element operation
	 * @return {@code true} when an implicit label is required
	 */
	@Override
	public boolean needsImplicitLabel(GrammarAST ID, LabeledOp op) {
		Alternative currentOuterMostAlt = getCurrentOuterMostAlt();
		boolean actionRefsAsToken = currentOuterMostAlt.tokenRefsInActions.containsKey(ID.getText());
		boolean actionRefsAsRule = currentOuterMostAlt.ruleRefsInActions.containsKey(ID.getText());
		return	op.getLabels().isEmpty() &&	(actionRefsAsToken || actionRefsAsRule);
	}

	// support

	/**
	 * Adds an implicit token, set, wildcard, or rule-context label to {@code op}
	 * and to the current rule context.
	 *
	 * @param ast element that needs a label
	 * @param op operation that receives the label
	 */
	public void defineImplicitLabel(GrammarAST ast, LabeledOp op) {
		Decl d;
		if ( ast.getType()==ANTLRParser.SET || ast.getType()==ANTLRParser.WILDCARD ) {
			String implLabel =
				getTarget().getImplicitSetLabel(String.valueOf(ast.token.getTokenIndex()));
			d = getTokenLabelDecl(implLabel);
			((TokenDecl)d).isImplicit = true;
		}
		else if ( ast.getType()==ANTLRParser.RULE_REF ) { // a rule reference?
			Rule r = g.getRule(ast.getText());
			String implLabel = getTarget().getImplicitRuleLabel(ast.getText());
			String ctxName =
				getTarget().getRuleFunctionContextStructName(r);
			d = new RuleContextDecl(this, implLabel, ctxName);
			((RuleContextDecl)d).isImplicit = true;
		}
		else {
			String implLabel = getTarget().getImplicitTokenLabel(ast.getText());
			d = getTokenLabelDecl(implLabel);
			((TokenDecl)d).isImplicit = true;
		}
		op.getLabels().add(d);
		// all labels must be in scope struct in case we exec action out of context
		getCurrentRuleFunction().addContextDecl(ast.getAltLabel(), d);
	}

	/**
	 * Returns a list-add operation when {@code label} is a {@code +=} label.
	 *
	 * @param op labeled element
	 * @param label label node, or {@code null}
	 * @return list-add operation, or {@code null}
	 */
	public AddToLabelList getAddToListOpIfListLabelPresent(LabeledOp op, GrammarAST label) {
		AddToLabelList labelOp = null;
		if ( label!=null && label.parent.getType()==ANTLRParser.PLUS_ASSIGN ) {
			String listLabel = getTarget().getListLabel(label.getText());
			labelOp = new AddToLabelList(this, listLabel, op.getLabels().get(0));
		}
		return labelOp;
	}

}
