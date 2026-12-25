/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.tree.Tree;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Exhaustive branch-condition coverage for {@link DirectGrammarAstWalker} and
 * {@link DirectGrammarBodyWalker} compound AST shape guards.
 */
public class TestCovIter2ToolCoreDirectWalkerBranches {

	private static final DirectGrammarAstHandler NOOP = new DirectGrammarAstHandler() { };

	private static GrammarAST node(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	private static TerminalAST term(int type, String text) {
		return new TerminalAST(new CommonToken(type, text));
	}

	private static final class NullableChildAST extends GrammarAST {
		private final Tree[] fixed;

		NullableChildAST(int type, Tree... children) {
			super(new CommonToken(type, "SYN"));
			this.fixed = children;
		}

		@Override public int getChildCount() { return fixed.length; }
		@Override public Tree getChild(int i) { return fixed[i]; }
	}

	private static final class NullableRuleAST extends RuleAST {
		private final Tree[] fixed;

		NullableRuleAST(Tree... children) {
			super(ANTLRParser.RULE);
			this.fixed = children;
		}

		@Override public int getChildCount() { return fixed.length; }
		@Override public Tree getChild(int i) { return fixed[i]; }
	}

	private static final class NullableRootAST extends GrammarRootAST {
		private final Tree[] fixed;

		NullableRootAST(Tree... children) {
			super(new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), new CommonTokenStream());
			this.fixed = children;
		}

		@Override public int getChildCount() { return fixed.length; }
		@Override public Tree getChild(int i) { return fixed[i]; }
	}

	private static GrammarRootAST rootWithRules(GrammarAST rules) {
		GrammarRootAST root = new GrammarRootAST(
			new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), new CommonTokenStream());
		root.addChild(node(ANTLRParser.ID, "G"));
		root.addChild(rules);
		return root;
	}

	private static void expectUnsupportedGrammar(GrammarAST root) {
		try {
			DirectGrammarAstWalker.visitGrammar(root, NOOP);
			fail("Expected UnsupportedAstShape for grammar AST: " + root.toStringTree());
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape expected) {
			assertNotNull(expected);
		}
	}

	private static void expectUnsupportedRule(RuleAST rule) {
		try {
			DirectGrammarAstWalker.visitRule(rule, NOOP);
			fail("Expected UnsupportedAstShape for rule AST: " + rule.toStringTree());
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape expected) {
			assertNotNull(expected);
		}
	}

	@Test
	public void testDirectGrammarAstWalkerCompoundGuardBranches() {
		// L132: null id child in GRAMMAR root
		expectUnsupportedGrammar(new NullableRootAST((Tree) null, node(ANTLRParser.RULES, "RULES")));

		// L157: null child after RULES (mode slot)
		expectUnsupportedGrammar(new NullableRootAST(node(ANTLRParser.ID, "G"), node(ANTLRParser.RULES, "RULES"), null));

		// L205: IMPORT with ASSIGN child having != 2 children
		GrammarRootAST badImp = new GrammarRootAST(
			new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), new CommonTokenStream());
		badImp.addChild(node(ANTLRParser.ID, "G"));
		GrammarAST imp = node(ANTLRParser.IMPORT, "import");
		GrammarAST shortAssign = node(ANTLRParser.ASSIGN, "=");
		shortAssign.addChild(node(ANTLRParser.ID, "a"));
		imp.addChild(shortAssign);
		badImp.addChild(imp);
		badImp.addChild(node(ANTLRParser.RULES, "RULES"));
		expectUnsupportedGrammar(badImp);

		// L312/316: lexerRule with non-RuleAST node, <2 children, null id
		GrammarAST rulesNonRule = node(ANTLRParser.RULES, "RULES");
		GrammarAST fakeRule = node(ANTLRParser.RULE, "RULE");
		fakeRule.addChild(node(ANTLRParser.TOKEN_REF, "A"));
		fakeRule.addChild(new BlockAST(ANTLRParser.BLOCK));
		rulesNonRule.addChild(fakeRule);
		expectUnsupportedGrammar(rootWithRules(rulesNonRule));

		GrammarAST rulesShortLex = node(ANTLRParser.RULES, "RULES");
		RuleAST shortLex = new RuleAST(ANTLRParser.RULE);
		shortLex.addChild(node(ANTLRParser.TOKEN_REF, "A"));
		rulesShortLex.addChild(shortLex);
		expectUnsupportedGrammar(rootWithRules(rulesShortLex));

		// L326/328/334/338: lexerRule ending right after RULEMODIFIERS (idx == n), wrong modifier count,
		// OPTIONS at end (idx == n), and extra child after BLOCK (idx != n - 1)
		RuleAST lexModEnd = new RuleAST(ANTLRParser.RULE);
		lexModEnd.addChild(node(ANTLRParser.TOKEN_REF, "A"));
		GrammarAST rmFrag = node(ANTLRParser.RULEMODIFIERS, "RM");
		rmFrag.addChild(node(ANTLRParser.FRAGMENT, "fragment"));
		lexModEnd.addChild(rmFrag);
		expectUnsupportedRule(lexModEnd);

		RuleAST lexModTwo = new RuleAST(ANTLRParser.RULE);
		lexModTwo.addChild(node(ANTLRParser.TOKEN_REF, "A"));
		GrammarAST rm2 = node(ANTLRParser.RULEMODIFIERS, "RM");
		rm2.addChild(node(ANTLRParser.FRAGMENT, "fragment"));
		rm2.addChild(node(ANTLRParser.FRAGMENT, "fragment"));
		lexModTwo.addChild(rm2);
		lexModTwo.addChild(new BlockAST(ANTLRParser.BLOCK));
		expectUnsupportedRule(lexModTwo);

		RuleAST lexOptEnd = new RuleAST(ANTLRParser.RULE);
		lexOptEnd.addChild(node(ANTLRParser.TOKEN_REF, "A"));
		lexOptEnd.addChild(node(ANTLRParser.OPTIONS, "OPTIONS"));
		expectUnsupportedRule(lexOptEnd);

		RuleAST lexTrailing = new RuleAST(ANTLRParser.RULE);
		lexTrailing.addChild(node(ANTLRParser.TOKEN_REF, "A"));
		lexTrailing.addChild(new BlockAST(ANTLRParser.BLOCK));
		lexTrailing.addChild(node(ANTLRParser.ID, "extra"));
		expectUnsupportedRule(lexTrailing);

		// L355/372/388/395/402/408/410/423/433/442/450: parser rule edge terminations & malformed prequels/clauses
		GrammarAST validRm = node(ANTLRParser.RULEMODIFIERS, "RM");
		validRm.addChild(node(ANTLRParser.PUBLIC, "public"));
		GrammarAST validRet = node(ANTLRParser.RETURNS, "returns");
		validRet.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "int x")));
		GrammarAST validThrows = node(ANTLRParser.THROWS, "throws");
		validThrows.addChild(node(ANTLRParser.ID, "Ex"));
		GrammarAST validLocals = node(ANTLRParser.LOCALS, "locals");
		validLocals.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "int y")));

		for (GrammarAST trunc : new GrammarAST[] { validRm, new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "int a")), validRet, validThrows, validLocals }) {
			RuleAST r = new RuleAST(ANTLRParser.RULE);
			r.addChild(node(ANTLRParser.RULE_REF, "r"));
			r.addChild(trunc.dupTree());
			expectUnsupportedRule(r);
		}

		BlockAST validBlk = new BlockAST(ANTLRParser.BLOCK);
		AltAST validAlt = new AltAST(ANTLRParser.ALT);
		validAlt.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		validBlk.addChild(validAlt);

		GrammarAST badLoc2 = node(ANTLRParser.LOCALS, "locals");
		badLoc2.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "a")));
		badLoc2.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "b")));
		RuleAST rBadLoc = new RuleAST(ANTLRParser.RULE);
		rBadLoc.addChild(node(ANTLRParser.RULE_REF, "r"));
		rBadLoc.addChild(badLoc2);
		rBadLoc.addChild(validBlk.dupTree());
		expectUnsupportedRule(rBadLoc);

		GrammarAST badAt1 = node(ANTLRParser.AT, "@");
		badAt1.addChild(node(ANTLRParser.ID, "init"));
		GrammarAST badAtNonId = node(ANTLRParser.AT, "@");
		badAtNonId.addChild(node(ANTLRParser.INT, "1"));
		badAtNonId.addChild(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}")));
		for (GrammarAST ba : new GrammarAST[] { badAt1, badAtNonId }) {
			RuleAST r = new RuleAST(ANTLRParser.RULE);
			r.addChild(node(ANTLRParser.RULE_REF, "r"));
			r.addChild(ba);
			r.addChild(validBlk.dupTree());
			expectUnsupportedRule(r);
		}

		GrammarAST badCatch1 = node(ANTLRParser.CATCH, "catch");
		badCatch1.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "e")));
		GrammarAST badCatchArg = node(ANTLRParser.CATCH, "catch");
		badCatchArg.addChild(node(ANTLRParser.ID, "notArg"));
		badCatchArg.addChild(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}")));
		for (GrammarAST bc : new GrammarAST[] { badCatch1, badCatchArg }) {
			RuleAST r = new RuleAST(ANTLRParser.RULE);
			r.addChild(node(ANTLRParser.RULE_REF, "r"));
			r.addChild(validBlk.dupTree());
			r.addChild(bc);
			expectUnsupportedRule(r);
		}

		GrammarAST badFin2 = node(ANTLRParser.FINALLY, "finally");
		badFin2.addChild(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}")));
		badFin2.addChild(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}")));
		RuleAST rBadFin = new RuleAST(ANTLRParser.RULE);
		rBadFin.addChild(node(ANTLRParser.RULE_REF, "r"));
		rBadFin.addChild(validBlk.dupTree());
		rBadFin.addChild(badFin2);
		expectUnsupportedRule(rBadFin);
	}

	@Test
	public void testDirectGrammarBodyWalkerCompoundGuardBranches() {
		// 1. L92: LEXER_ALT_ACTION with null alt child & empty ALT child
		RuleAST rNullAlt = new RuleAST(ANTLRParser.RULE);
		rNullAlt.addChild(node(ANTLRParser.TOKEN_REF, "L"));
		BlockAST bNullAlt = new BlockAST(ANTLRParser.BLOCK);
		bNullAlt.addChild(new NullableChildAST(ANTLRParser.LEXER_ALT_ACTION, (Tree) null, node(ANTLRParser.ID, "skip")));
		rNullAlt.addChild(bNullAlt);
		expectUnsupportedRule(rNullAlt);

		RuleAST rEmptyAlt = new RuleAST(ANTLRParser.RULE);
		rEmptyAlt.addChild(node(ANTLRParser.TOKEN_REF, "L"));
		BlockAST bEmptyAlt = new BlockAST(ANTLRParser.BLOCK);
		GrammarAST laaEmpty = node(ANTLRParser.LEXER_ALT_ACTION, "LAA");
		laaEmpty.addChild(new AltAST(ANTLRParser.ALT));
		laaEmpty.addChild(node(ANTLRParser.ID, "skip"));
		bEmptyAlt.addChild(laaEmpty);
		rEmptyAlt.addChild(bEmptyAlt);
		expectUnsupportedRule(rEmptyAlt);

		// 2. L107/110/116: lexerCommand with 1-child LEXER_ACTION_CALL, null id, null expr, non-ID id, ID with children
		GrammarAST call1 = node(ANTLRParser.LEXER_ACTION_CALL, "call");
		call1.addChild(node(ANTLRParser.ID, "mode"));
		GrammarAST callNullId = new NullableChildAST(ANTLRParser.LEXER_ACTION_CALL, null, node(ANTLRParser.ID, "M"));
		GrammarAST callNullExpr = new NullableChildAST(ANTLRParser.LEXER_ACTION_CALL, node(ANTLRParser.ID, "mode"), null);
		GrammarAST callBadId = node(ANTLRParser.LEXER_ACTION_CALL, "call");
		callBadId.addChild(node(ANTLRParser.INT, "1"));
		callBadId.addChild(node(ANTLRParser.ID, "M"));
		GrammarAST idWithChild = node(ANTLRParser.ID, "skip");
		idWithChild.addChild(node(ANTLRParser.ID, "extra"));

		for (GrammarAST badCmd : new GrammarAST[] { call1, callNullId, callNullExpr, callBadId, idWithChild }) {
			RuleAST rl = new RuleAST(ANTLRParser.RULE);
			rl.addChild(node(ANTLRParser.TOKEN_REF, "L"));
			BlockAST bl = new BlockAST(ANTLRParser.BLOCK);
			GrammarAST laa = node(ANTLRParser.LEXER_ALT_ACTION, "LAA");
			AltAST a = new AltAST(ANTLRParser.ALT);
			a.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
			laa.addChild(a);
			laa.addChild(badCmd);
			bl.addChild(laa);
			rl.addChild(bl);
			expectUnsupportedRule(rl);
		}

		// 3. L132/182: lexer ASSIGN with non-ID lhs, lexer OPTIONAL with null child
		GrammarAST badLexAssign = node(ANTLRParser.ASSIGN, "=");
		badLexAssign.addChild(node(ANTLRParser.INT, "1"));
		badLexAssign.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		GrammarAST nullLexOpt = new NullableChildAST(ANTLRParser.OPTIONAL, (Tree) null);
		for (GrammarAST el : new GrammarAST[] { badLexAssign, nullLexOpt }) {
			RuleAST rl = new RuleAST(ANTLRParser.RULE);
			rl.addChild(node(ANTLRParser.TOKEN_REF, "L"));
			BlockAST bl = new BlockAST(ANTLRParser.BLOCK);
			AltAST a = new AltAST(ANTLRParser.ALT);
			a.addChild(el);
			bl.addChild(a);
			rl.addChild(bl);
			expectUnsupportedRule(rl);
		}

		// 4. Parser body walker guards
		GrammarAST badParAssign = node(ANTLRParser.ASSIGN, "=");
		badParAssign.addChild(node(ANTLRParser.INT, "1"));
		badParAssign.addChild(term(ANTLRParser.TOKEN_REF, "ID"));

		GrammarAST badDotLhs = node(ANTLRParser.DOT, ".");
		badDotLhs.addChild(node(ANTLRParser.INT, "1"));
		badDotLhs.addChild(term(ANTLRParser.TOKEN_REF, "ID"));

		GrammarAST notEmptySet = node(ANTLRParser.NOT, "~");
		notEmptySet.addChild(node(ANTLRParser.SET, "SET"));
		GrammarAST setNonTermStr = node(ANTLRParser.SET, "SET");
		setNonTermStr.addChild(node(ANTLRParser.STRING_LITERAL, "'a'"));
		GrammarAST setNonTermTok = node(ANTLRParser.SET, "SET");
		setNonTermTok.addChild(node(ANTLRParser.TOKEN_REF, "ID"));

		GrammarAST nullParOpt = new NullableChildAST(ANTLRParser.OPTIONAL, (Tree) null);

		TerminalAST tokBadChild = term(ANTLRParser.TOKEN_REF, "ID");
		tokBadChild.addChild(node(ANTLRParser.ID, "notElemOpts"));

		TerminalAST tokBadEoId = term(ANTLRParser.TOKEN_REF, "ID");
		GrammarAST eoIdChild = node(ANTLRParser.ELEMENT_OPTIONS, "EO");
		GrammarAST idKid = node(ANTLRParser.ID, "flag");
		idKid.addChild(node(ANTLRParser.ID, "x"));
		eoIdChild.addChild(idKid);
		tokBadEoId.addChild(eoIdChild);

		TerminalAST tokBadEoAssign1 = term(ANTLRParser.TOKEN_REF, "ID");
		GrammarAST eoA1 = node(ANTLRParser.ELEMENT_OPTIONS, "EO");
		GrammarAST a1 = node(ANTLRParser.ASSIGN, "=");
		a1.addChild(node(ANTLRParser.ID, "k"));
		eoA1.addChild(a1);
		tokBadEoAssign1.addChild(eoA1);

		TerminalAST tokBadEoNullId = term(ANTLRParser.TOKEN_REF, "ID");
		GrammarAST eoNullId = node(ANTLRParser.ELEMENT_OPTIONS, "EO");
		eoNullId.addChild(new NullableChildAST(ANTLRParser.ASSIGN, null, node(ANTLRParser.ID, "v")));
		tokBadEoNullId.addChild(eoNullId);

		TerminalAST tokBadEoNullVal = term(ANTLRParser.TOKEN_REF, "ID");
		GrammarAST eoNullVal = node(ANTLRParser.ELEMENT_OPTIONS, "EO");
		eoNullVal.addChild(new NullableChildAST(ANTLRParser.ASSIGN, node(ANTLRParser.ID, "k"), null));
		tokBadEoNullVal.addChild(eoNullVal);

		TerminalAST tokBadEoNonId = term(ANTLRParser.TOKEN_REF, "ID");
		GrammarAST eoNonId = node(ANTLRParser.ELEMENT_OPTIONS, "EO");
		GrammarAST aNonId = node(ANTLRParser.ASSIGN, "=");
		aNonId.addChild(node(ANTLRParser.INT, "1"));
		aNonId.addChild(node(ANTLRParser.ID, "v"));
		eoNonId.addChild(aNonId);
		tokBadEoNonId.addChild(eoNonId);

		GrammarAST rng1 = node(ANTLRParser.RANGE, "..");
		rng1.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		GrammarAST rngNonTerm1 = node(ANTLRParser.RANGE, "..");
		rngNonTerm1.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		rngNonTerm1.addChild(node(ANTLRParser.STRING_LITERAL, "'z'"));
		GrammarAST rngBadType0 = node(ANTLRParser.RANGE, "..");
		rngBadType0.addChild(term(ANTLRParser.TOKEN_REF, "A"));
		rngBadType0.addChild(term(ANTLRParser.STRING_LITERAL, "'z'"));
		GrammarAST rngBadType1 = node(ANTLRParser.RANGE, "..");
		rngBadType1.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		rngBadType1.addChild(term(ANTLRParser.TOKEN_REF, "Z"));

		GrammarAST[] badParserElems = new GrammarAST[] {
			badParAssign, badDotLhs, notEmptySet, setNonTermStr, setNonTermTok,
			nullParOpt, tokBadChild, tokBadEoId, tokBadEoAssign1, tokBadEoNullId, tokBadEoNullVal,
			tokBadEoNonId, rng1, rngNonTerm1, rngBadType0, rngBadType1
		};
		for (GrammarAST el : badParserElems) {
			RuleAST rp = new RuleAST(ANTLRParser.RULE);
			rp.addChild(node(ANTLRParser.RULE_REF, "r"));
			BlockAST bp = new BlockAST(ANTLRParser.BLOCK);
			AltAST ap = new AltAST(ANTLRParser.ALT);
			ap.addChild(el);
			bp.addChild(ap);
			rp.addChild(bp);
			expectUnsupportedRule(rp);
		}

		// Valid DOT with STRING_LITERAL rhs (L333 true branch!)
		RuleAST rpDotStr = new RuleAST(ANTLRParser.RULE);
		rpDotStr.addChild(node(ANTLRParser.RULE_REF, "r"));
		BlockAST bpDotStr = new BlockAST(ANTLRParser.BLOCK);
		AltAST apDotStr = new AltAST(ANTLRParser.ALT);
		GrammarAST dotStr = node(ANTLRParser.DOT, ".");
		dotStr.addChild(node(ANTLRParser.ID, "Imp"));
		dotStr.addChild(term(ANTLRParser.STRING_LITERAL, "'lit'"));
		apDotStr.addChild(dotStr);
		bpDotStr.addChild(apDotStr);
		rpDotStr.addChild(bpDotStr);
		DirectGrammarAstWalker.visitRule(rpDotStr, NOOP);
		assertEquals(ANTLRParser.DOT, apDotStr.getChild(0).getType());
	}
}
