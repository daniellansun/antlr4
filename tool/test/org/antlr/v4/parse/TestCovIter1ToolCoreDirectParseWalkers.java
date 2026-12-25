/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.tree.Tree;
import org.antlr.v4.Tool;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Exhaustive branch and fallback-guard tests for {@link DirectGrammarAstWalker},
 * {@link DirectGrammarBodyWalker}, and {@link GrammarTreeVisitorSupport}.
 */
public class TestCovIter1ToolCoreDirectParseWalkers {

	private static final CommonTokenStream EMPTY_STREAM = new CommonTokenStream();

	private static final class RecordingHandler extends DirectGrammarAstHandler {
		final List<String> log = new ArrayList<String>();

		@Override public void discoverGrammar(GrammarRootAST root, GrammarAST ID) { log.add("grammar:" + ID.getText()); }
		@Override public void grammarOption(GrammarAST ID, GrammarAST valueAST) { log.add("gopt:" + ID.getText()); }
		@Override public void ruleOption(GrammarAST ID, GrammarAST valueAST) { log.add("ropt:" + ID.getText()); }
		@Override public void blockOption(GrammarAST ID, GrammarAST valueAST) { log.add("bopt:" + ID.getText()); }
		@Override public void importGrammar(GrammarAST label, GrammarAST ID) { log.add("imp:" + (label != null ? label.getText() + "=" : "") + ID.getText()); }
		@Override public void defineToken(GrammarAST ID) { log.add("tok:" + ID.getText()); }
		@Override public void defineChannel(GrammarAST ID) { log.add("ch:" + ID.getText()); }
		@Override public void globalNamedAction(GrammarAST scope, GrammarAST ID, ActionAST action) { log.add("gact:" + (scope != null ? scope.getText() + "::" : "") + ID.getText()); }
		@Override public void modeDef(GrammarAST m, GrammarAST ID) { log.add("mode:" + ID.getText()); }
		@Override public void ruleCatch(GrammarAST arg, ActionAST action) { log.add("catch"); }
		@Override public void finallyAction(ActionAST action) { log.add("finally"); }
		@Override public void ruleRef(GrammarAST ref, ActionAST arg) { log.add("rr:" + ref.getText()); }
		@Override public void tokenRef(TerminalAST ref) { log.add("tr:" + ref.getText()); }
		@Override public void stringRef(TerminalAST ref) { log.add("sr:" + ref.getText()); }
		@Override public void wildcardRef(GrammarAST ref) { log.add("wild"); }
		@Override public void actionInAlt(ActionAST action) { log.add("act"); }
		@Override public void sempredInAlt(PredAST pred) { log.add("pred"); }
		@Override public void label(GrammarAST op, GrammarAST ID, GrammarAST element) { log.add("lbl:" + ID.getText()); }
		@Override public void elementOption(GrammarASTWithOptions t, GrammarAST ID, GrammarAST valueAST) { log.add("eopt:" + ID.getText()); }
		@Override public void lexerCallCommand(int outerAltNumber, GrammarAST ID, GrammarAST arg) { log.add("lcall:" + ID.getText()); }
		@Override public void lexerCommand(int outerAltNumber, GrammarAST ID) { log.add("lcmd:" + ID.getText()); }
	}

	/** AST subclass whose child array may contain an explicit {@code null} entry. */
	private static final class NullableChildAST extends GrammarAST {
		private final Tree[] customChildren;

		NullableChildAST(int type, Tree... children) {
			super(new CommonToken(type, ANTLRParser.tokenNames[type]));
			this.customChildren = children;
		}

		@Override
		public int getChildCount() {
			return customChildren.length;
		}

		@Override
		public Tree getChild(int i) {
			return customChildren[i];
		}
	}

	private static final class NullableChildAltAST extends AltAST {
		private final Tree[] customChildren;

		NullableChildAltAST(int type, Tree... children) {
			super(new CommonToken(type, ANTLRParser.tokenNames[type]));
			this.customChildren = children;
		}

		@Override
		public int getChildCount() {
			return customChildren.length;
		}

		@Override
		public Tree getChild(int i) {
			return customChildren[i];
		}
	}

	private static GrammarAST node(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	private static TerminalAST term(int type, String text) {
		return new TerminalAST(new CommonToken(type, text));
	}

	private static ActionAST act(int type, String text) {
		return new ActionAST(new CommonToken(type, text));
	}

	private static PredAST pred(String text) {
		return new PredAST(new CommonToken(ANTLRParser.SEMPRED, text));
	}

	private static GrammarRootAST rootWithRules(GrammarAST... extraPrequelsAndTail) {
		GrammarRootAST root = new GrammarRootAST(new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), EMPTY_STREAM);
		root.addChild(node(ANTLRParser.ID, "G"));
		for (GrammarAST c : extraPrequelsAndTail) {
			root.addChild(c);
		}
		return root;
	}

	private static RuleAST parserRuleWithBody(GrammarAST... altChildren) {
		RuleAST r = new RuleAST(ANTLRParser.RULE);
		r.addChild(node(ANTLRParser.RULE_REF, "r"));
		BlockAST blk = new BlockAST(ANTLRParser.BLOCK);
		AltAST alt = new AltAST(ANTLRParser.ALT);
		for (GrammarAST c : altChildren) {
			alt.addChild(c);
		}
		blk.addChild(alt);
		r.addChild(blk);
		return r;
	}

	private static RuleAST lexerRuleWithAlt(GrammarAST altNode) {
		RuleAST r = new RuleAST(ANTLRParser.RULE);
		r.addChild(node(ANTLRParser.TOKEN_REF, "T"));
		BlockAST blk = new BlockAST(ANTLRParser.BLOCK);
		blk.addChild(altNode);
		r.addChild(blk);
		return r;
	}

	private static void expectUnsupportedGrammar(GrammarAST root) {
		try {
			DirectGrammarAstWalker.visitGrammar(root, new RecordingHandler());
			fail("Expected UnsupportedAstShape for " + root);
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape expected) {
			assertSame(DirectGrammarAstWalker.UnsupportedAstShape.INSTANCE, expected);
		}
	}

	private static void expectUnsupportedRule(GrammarAST rule) {
		try {
			DirectGrammarAstWalker.visitRule(rule, new RecordingHandler());
			fail("Expected UnsupportedAstShape for " + rule);
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape expected) {
			assertSame(DirectGrammarAstWalker.UnsupportedAstShape.INSTANCE, expected);
		}
	}

	private static void expectUnsupportedAlt(AltAST alt) {
		try {
			DirectGrammarAstWalker.visitOuterAlternative(alt, new RecordingHandler());
			fail("Expected UnsupportedAstShape for " + alt);
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape expected) {
			assertSame(DirectGrammarAstWalker.UnsupportedAstShape.INSTANCE, expected);
		}
	}

	@Test
	public void testDirectWalkerValidComplexShapesAndAllModifiers() {
		Tool tool = new Tool();
		String grammarText =
			"grammar ComplexDirect;\n" +
			"options { k = 1; s = 'x'; a = {y}; n = 2; }\n" +
			"import A, lbl = B;\n" +
			"tokens { T1 }\n" +
			"@header { /* h */ }\n" +
			"@parser::members { /* m */ }\n" +
			"p[int x] returns [int y] throws E1 locals [int z]\n" +
			"options { k = 1; }\n" +
			"@init { z = x; }\n" +
			"    : a=ID b+=NUM 's'<flag, k=v, s='q', a={1}, i=2> p[1]<k=v> A.ID A.'s' A.p .\n" +
			"    | 'a'..'z' ~('a' | 'b') ~(ID | NUM)\n" +
			"    | (options { k = 1; } : ID | )? (ID)* (ID)+ (ID)\n" +
			"    | { z++; } { true }?<fail='err'>\n" +
			"    ;\n" +
			"catch [Exception e] { z = 0; }\n" +
			"finally { y = z; }\n" +
			"ID : x='a' y+=('b'|'c') (options { k = 1; } : 'd' | 'e')? ('f')* ('g')+ ('h') ~('x'|'y') . [a-z] '0'..'9' { } { true }? ;\n" +
			"NUM : '1' -> channel(2), skip ;\n";

		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		RecordingHandler h = new RecordingHandler();
		DirectGrammarAstWalker.visitGrammar(root, h);
		assertTrue(h.log.contains("grammar:ComplexDirect"));
		assertTrue(h.log.contains("imp:A"));
		assertTrue(h.log.contains("imp:lbl=B"));
		assertTrue(h.log.contains("gact:header"));
		assertTrue(h.log.contains("gact:parser::members"));
		assertTrue(h.log.contains("catch"));
		assertTrue(h.log.contains("finally"));
		assertTrue(h.log.contains("wild"));
		assertTrue(h.log.contains("lcall:channel"));
		assertTrue(h.log.contains("lcmd:skip"));

		// Also cover lexer grammar with modes, channels, lexer rule options, fragment
		String lexText =
			"lexer grammar LexDirect;\n" +
			"channels { CH1 }\n" +
			"fragment F options { caseInsensitive = true; } : 'a' | ;\n" +
			"M0 : 'b' -> mode(M1) ;\n" +
			"mode M1;\n" +
			"M1R : 'c' -> popMode ;\n";
		GrammarRootAST lexRoot = tool.parseGrammarFromString(lexText);
		RecordingHandler lh = new RecordingHandler();
		DirectGrammarAstWalker.visitGrammar(lexRoot, lh);
		assertTrue(lh.log.contains("ch:CH1"));
		assertTrue(lh.log.contains("mode:M1"));
		assertTrue(lh.log.contains("ropt:caseInsensitive"));

		// Exercise RULEMODIFIERS (PUBLIC, PRIVATE, PROTECTED, FRAGMENT) + block with AT and ACTION headers + NOT(BLOCK) + SET(4 forms)
		RuleAST customParserRule = new RuleAST(ANTLRParser.RULE);
		customParserRule.addChild(node(ANTLRParser.RULE_REF, "custom"));
		GrammarAST allMods = node(ANTLRParser.RULEMODIFIERS, "RULEMODIFIERS");
		allMods.addChild(node(ANTLRParser.PUBLIC, "public"));
		allMods.addChild(node(ANTLRParser.PRIVATE, "private"));
		allMods.addChild(node(ANTLRParser.PROTECTED, "protected"));
		allMods.addChild(node(ANTLRParser.FRAGMENT, "fragment"));
		customParserRule.addChild(allMods);
		BlockAST rBlk = new BlockAST(ANTLRParser.BLOCK);
		AltAST rAlt = new AltAST(ANTLRParser.ALT);
		// NOT(BLOCK) where BLOCK has AT + ACTION + ALT
		GrammarAST notBlk = node(ANTLRParser.NOT, "~");
		BlockAST innerBlk = new BlockAST(ANTLRParser.BLOCK);
		GrammarAST blkAt = node(ANTLRParser.AT, "@");
		blkAt.addChild(node(ANTLRParser.ID, "init"));
		blkAt.addChild(act(ANTLRParser.ACTION, "{}"));
		innerBlk.addChild(blkAt);
		innerBlk.addChild(act(ANTLRParser.ACTION, "{}"));
		AltAST innerAlt = new AltAST(ANTLRParser.ALT);
		innerAlt.addChild(term(ANTLRParser.STRING_LITERAL, "'z'"));
		innerBlk.addChild(innerAlt);
		notBlk.addChild(innerBlk);
		rAlt.addChild(notBlk);
		// SET with STRING_LITERAL, TOKEN_REF, RANGE, LEXER_CHAR_SET
		GrammarAST richSet = node(ANTLRParser.SET, "SET");
		richSet.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		richSet.addChild(term(ANTLRParser.TOKEN_REF, "ID"));
		GrammarAST rng = node(ANTLRParser.RANGE, "..");
		rng.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		rng.addChild(term(ANTLRParser.STRING_LITERAL, "'z'"));
		richSet.addChild(rng);
		richSet.addChild(node(ANTLRParser.LEXER_CHAR_SET, "[0-9]"));
		rAlt.addChild(richSet);
		// DOT with terminal and DOT with ruleref (covers DirectGrammarBodyWalker lines 334, 337)
		GrammarAST dotTok = node(ANTLRParser.DOT, ".");
		dotTok.addChild(node(ANTLRParser.ID, "Imp"));
		dotTok.addChild(term(ANTLRParser.TOKEN_REF, "ID"));
		rAlt.addChild(dotTok);
		GrammarAST dotRule = node(ANTLRParser.DOT, ".");
		dotRule.addChild(node(ANTLRParser.ID, "Imp"));
		dotRule.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "otherRule")));
		rAlt.addChild(dotRule);
		rBlk.addChild(rAlt);
		customParserRule.addChild(rBlk);
		RecordingHandler ch = new RecordingHandler();
		DirectGrammarAstWalker.visitRule(customParserRule, ch);
		assertTrue(ch.log.contains("sr:'z'"));
		assertTrue(ch.log.contains("tr:ID"));
		assertTrue(ch.log.contains("rr:otherRule"));

		// Lexer rule with SET and RULE_REF inside lexerAtom
		AltAST lexAlt = new AltAST(ANTLRParser.ALT);
		GrammarAST lexSet = node(ANTLRParser.SET, "SET");
		lexSet.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		lexAlt.addChild(lexSet);
		lexAlt.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "badParserRef")));
		GrammarRootAST lexCustomRoot = rootWithRules(node(ANTLRParser.RULES, "RULES"));
		((GrammarAST) lexCustomRoot.getChild(1)).addChild(lexerRuleWithAlt(lexAlt));
		RecordingHandler lch = new RecordingHandler();
		DirectGrammarAstWalker.visitGrammar(lexCustomRoot, lch);
		assertTrue(lch.log.contains("sr:'a'"));
		assertTrue(lch.log.contains("rr:badParserRef"));
	}

	@Test
	public void testDirectGrammarAstWalkerAllUnsupportedGuards() {
		// walkOptionsSpec wrong node type, malformed children, null child, invalid option value
		try {
			DirectGrammarAstWalker.walkOptionsSpec(new RecordingHandler(), node(ANTLRParser.ID, "x"), DirectGrammarAstWalker.SCOPE_GRAMMAR);
			fail("Expected UnsupportedAstShape");
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape expected) { }

		GrammarAST badOpt1 = new NullableChildAST(ANTLRParser.OPTIONS, (Tree) null);
		GrammarAST badOpt2 = node(ANTLRParser.OPTIONS, "OPTIONS");
		badOpt2.addChild(node(ANTLRParser.ID, "notAssign"));
		GrammarAST badOpt3 = node(ANTLRParser.OPTIONS, "OPTIONS");
		GrammarAST a1 = node(ANTLRParser.ASSIGN, "=");
		a1.addChild(node(ANTLRParser.ID, "onlyOne"));
		badOpt3.addChild(a1);
		GrammarAST badOpt4 = node(ANTLRParser.OPTIONS, "OPTIONS");
		badOpt4.addChild(new NullableChildAST(ANTLRParser.ASSIGN, null, node(ANTLRParser.ID, "v")));
		GrammarAST badOpt5 = node(ANTLRParser.OPTIONS, "OPTIONS");
		GrammarAST aBadKey = node(ANTLRParser.ASSIGN, "=");
		aBadKey.addChild(node(ANTLRParser.INT, "1"));
		aBadKey.addChild(node(ANTLRParser.ID, "v"));
		badOpt5.addChild(aBadKey);
		GrammarAST badOpt6 = node(ANTLRParser.OPTIONS, "OPTIONS");
		badOpt6.addChild(new NullableChildAST(ANTLRParser.ASSIGN, node(ANTLRParser.ID, "k"), null));
		GrammarAST badOpt7 = node(ANTLRParser.OPTIONS, "OPTIONS");
		GrammarAST aBadVal = node(ANTLRParser.ASSIGN, "=");
		aBadVal.addChild(node(ANTLRParser.ID, "k"));
		aBadVal.addChild(node(ANTLRParser.COLON, ":"));
		badOpt7.addChild(aBadVal);

		for (GrammarAST bo : new GrammarAST[] { badOpt1, badOpt2, badOpt3, badOpt4, badOpt5, badOpt6, badOpt7 }) {
			try {
				DirectGrammarAstWalker.walkOptionsSpec(new RecordingHandler(), bo, DirectGrammarAstWalker.SCOPE_GRAMMAR);
				fail("Expected UnsupportedAstShape");
			}
			catch (DirectGrammarAstWalker.UnsupportedAstShape expected) { }
		}

		// grammarSpec guards: non-GrammarRootAST, wrong type, < 2 children, bad ID, missing RULES, bad trailing mode
		expectUnsupportedGrammar(node(ANTLRParser.GRAMMAR, "GRAMMAR"));
		expectUnsupportedGrammar(new GrammarRootAST(new CommonToken(ANTLRParser.ID, "ID"), EMPTY_STREAM));
		GrammarRootAST oneChild = new GrammarRootAST(new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), EMPTY_STREAM);
		oneChild.addChild(node(ANTLRParser.ID, "G"));
		expectUnsupportedGrammar(oneChild);

		GrammarRootAST badIdRoot = new GrammarRootAST(new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), EMPTY_STREAM);
		badIdRoot.addChild(node(ANTLRParser.INT, "1"));
		badIdRoot.addChild(node(ANTLRParser.RULES, "RULES"));
		expectUnsupportedGrammar(badIdRoot);

		expectUnsupportedGrammar(rootWithRules(node(ANTLRParser.OPTIONS, "OPTIONS")));
		expectUnsupportedGrammar(rootWithRules(node(ANTLRParser.ID, "notRules")));
		expectUnsupportedGrammar(rootWithRules(node(ANTLRParser.RULES, "RULES"), node(ANTLRParser.ID, "notMode")));

		// delegateGrammars: empty, null child, bad assign kids, ID with child, non-ID
		expectUnsupportedGrammar(rootWithRules(node(ANTLRParser.IMPORT, "IMPORT"), node(ANTLRParser.RULES, "RULES")));
		expectUnsupportedGrammar(rootWithRules(new NullableChildAST(ANTLRParser.IMPORT, (Tree) null), node(ANTLRParser.RULES, "RULES")));
		GrammarAST impBadAssign = node(ANTLRParser.IMPORT, "IMPORT");
		GrammarAST impA = node(ANTLRParser.ASSIGN, "=");
		impA.addChild(node(ANTLRParser.INT, "1"));
		impA.addChild(node(ANTLRParser.ID, "B"));
		impBadAssign.addChild(impA);
		expectUnsupportedGrammar(rootWithRules(impBadAssign, node(ANTLRParser.RULES, "RULES")));

		GrammarAST impBadAssign2 = node(ANTLRParser.IMPORT, "IMPORT");
		impBadAssign2.addChild(new NullableChildAST(ANTLRParser.ASSIGN, null, node(ANTLRParser.ID, "B")));
		expectUnsupportedGrammar(rootWithRules(impBadAssign2, node(ANTLRParser.RULES, "RULES")));

		GrammarAST impBadAssign3 = node(ANTLRParser.IMPORT, "IMPORT");
		impBadAssign3.addChild(new NullableChildAST(ANTLRParser.ASSIGN, node(ANTLRParser.ID, "A"), null));
		expectUnsupportedGrammar(rootWithRules(impBadAssign3, node(ANTLRParser.RULES, "RULES")));

		GrammarAST impBadAssign4 = node(ANTLRParser.IMPORT, "IMPORT");
		GrammarAST impA4 = node(ANTLRParser.ASSIGN, "=");
		impA4.addChild(node(ANTLRParser.ID, "A"));
		impA4.addChild(node(ANTLRParser.INT, "2"));
		impBadAssign4.addChild(impA4);
		expectUnsupportedGrammar(rootWithRules(impBadAssign4, node(ANTLRParser.RULES, "RULES")));

		GrammarAST impIdWithChild = node(ANTLRParser.IMPORT, "IMPORT");
		GrammarAST idChild = node(ANTLRParser.ID, "A");
		idChild.addChild(node(ANTLRParser.ID, "extra"));
		impIdWithChild.addChild(idChild);
		expectUnsupportedGrammar(rootWithRules(impIdWithChild, node(ANTLRParser.RULES, "RULES")));

		GrammarAST impBadType = node(ANTLRParser.IMPORT, "IMPORT");
		impBadType.addChild(node(ANTLRParser.INT, "9"));
		expectUnsupportedGrammar(rootWithRules(impBadType, node(ANTLRParser.RULES, "RULES")));

		// tokensSpec: empty, null, non-ID, ID with child
		expectUnsupportedGrammar(rootWithRules(node(ANTLRParser.TOKENS_SPEC, "TOKENS_SPEC"), node(ANTLRParser.RULES, "RULES")));
		expectUnsupportedGrammar(rootWithRules(new NullableChildAST(ANTLRParser.TOKENS_SPEC, (Tree) null), node(ANTLRParser.RULES, "RULES")));
		GrammarAST tokBad = node(ANTLRParser.TOKENS_SPEC, "TOKENS_SPEC");
		tokBad.addChild(node(ANTLRParser.INT, "1"));
		expectUnsupportedGrammar(rootWithRules(tokBad, node(ANTLRParser.RULES, "RULES")));
		GrammarAST tokWithChild = node(ANTLRParser.TOKENS_SPEC, "TOKENS_SPEC");
		GrammarAST tid = node(ANTLRParser.ID, "T");
		tid.addChild(node(ANTLRParser.ID, "x"));
		tokWithChild.addChild(tid);
		expectUnsupportedGrammar(rootWithRules(tokWithChild, node(ANTLRParser.RULES, "RULES")));

		// channelsSpec: null, non-ID, ID with child
		expectUnsupportedGrammar(rootWithRules(new NullableChildAST(ANTLRParser.CHANNELS, (Tree) null), node(ANTLRParser.RULES, "RULES")));
		GrammarAST chBad = node(ANTLRParser.CHANNELS, "CHANNELS");
		chBad.addChild(node(ANTLRParser.INT, "1"));
		expectUnsupportedGrammar(rootWithRules(chBad, node(ANTLRParser.RULES, "RULES")));
		GrammarAST chWithChild = node(ANTLRParser.CHANNELS, "CHANNELS");
		GrammarAST cid = node(ANTLRParser.ID, "C");
		cid.addChild(node(ANTLRParser.ID, "x"));
		chWithChild.addChild(cid);
		expectUnsupportedGrammar(rootWithRules(chWithChild, node(ANTLRParser.RULES, "RULES")));

		// globalAction: 1 child, 2 children bad name / non-ActionAST, 3 children bad scope / name / action
		GrammarAST at1 = node(ANTLRParser.AT, "@");
		at1.addChild(node(ANTLRParser.ID, "m"));
		expectUnsupportedGrammar(rootWithRules(at1, node(ANTLRParser.RULES, "RULES")));

		GrammarAST at2BadName = node(ANTLRParser.AT, "@");
		at2BadName.addChild(node(ANTLRParser.INT, "1"));
		at2BadName.addChild(act(ANTLRParser.ACTION, "{}"));
		expectUnsupportedGrammar(rootWithRules(at2BadName, node(ANTLRParser.RULES, "RULES")));

		GrammarAST at2BadAct = node(ANTLRParser.AT, "@");
		at2BadAct.addChild(node(ANTLRParser.ID, "m"));
		at2BadAct.addChild(node(ANTLRParser.ACTION, "{}"));
		expectUnsupportedGrammar(rootWithRules(at2BadAct, node(ANTLRParser.RULES, "RULES")));

		expectUnsupportedGrammar(rootWithRules(new NullableChildAST(ANTLRParser.AT, null, act(ANTLRParser.ACTION, "{}")), node(ANTLRParser.RULES, "RULES")));
		expectUnsupportedGrammar(rootWithRules(new NullableChildAST(ANTLRParser.AT, null, node(ANTLRParser.ID, "m"), act(ANTLRParser.ACTION, "{}")), node(ANTLRParser.RULES, "RULES")));
		expectUnsupportedGrammar(rootWithRules(new NullableChildAST(ANTLRParser.AT, node(ANTLRParser.ID, "s"), null, act(ANTLRParser.ACTION, "{}")), node(ANTLRParser.RULES, "RULES")));

		GrammarAST at3BadScope = node(ANTLRParser.AT, "@");
		at3BadScope.addChild(node(ANTLRParser.INT, "1"));
		at3BadScope.addChild(node(ANTLRParser.ID, "m"));
		at3BadScope.addChild(act(ANTLRParser.ACTION, "{}"));
		expectUnsupportedGrammar(rootWithRules(at3BadScope, node(ANTLRParser.RULES, "RULES")));

		GrammarAST at3BadName = node(ANTLRParser.AT, "@");
		at3BadName.addChild(node(ANTLRParser.ID, "s"));
		at3BadName.addChild(node(ANTLRParser.INT, "1"));
		at3BadName.addChild(act(ANTLRParser.ACTION, "{}"));
		expectUnsupportedGrammar(rootWithRules(at3BadName, node(ANTLRParser.RULES, "RULES")));

		GrammarAST at3BadAct = node(ANTLRParser.AT, "@");
		at3BadAct.addChild(node(ANTLRParser.ID, "s"));
		at3BadAct.addChild(node(ANTLRParser.ID, "m"));
		at3BadAct.addChild(node(ANTLRParser.ACTION, "{}"));
		expectUnsupportedGrammar(rootWithRules(at3BadAct, node(ANTLRParser.RULES, "RULES")));

		// rules: null rule, wrong type, < 2 children, invalid idType
		expectUnsupportedGrammar(rootWithRules(new NullableChildAST(ANTLRParser.RULES, (Tree) null)));
		GrammarAST rulesBad1 = node(ANTLRParser.RULES, "RULES");
		rulesBad1.addChild(node(ANTLRParser.ID, "notRule"));
		expectUnsupportedGrammar(rootWithRules(rulesBad1));
		GrammarAST rulesBad2 = node(ANTLRParser.RULES, "RULES");
		RuleAST shortRule = new RuleAST(ANTLRParser.RULE);
		shortRule.addChild(node(ANTLRParser.RULE_REF, "r"));
		rulesBad2.addChild(shortRule);
		expectUnsupportedGrammar(rootWithRules(rulesBad2));
		GrammarAST rulesBad3 = node(ANTLRParser.RULES, "RULES");
		RuleAST badIdRule = new RuleAST(ANTLRParser.RULE);
		badIdRule.addChild(node(ANTLRParser.INT, "1"));
		badIdRule.addChild(new BlockAST(ANTLRParser.BLOCK));
		rulesBad3.addChild(badIdRule);
		expectUnsupportedGrammar(rootWithRules(rulesBad3));

		// mode: empty, non-ID name, lexerRule errors (non-RuleAST, bad id, bad modifiers, trailing extra)
		expectUnsupportedGrammar(rootWithRules(node(ANTLRParser.RULES, "RULES"), node(ANTLRParser.MODE, "MODE")));
		GrammarAST modeBadId = node(ANTLRParser.MODE, "MODE");
		modeBadId.addChild(node(ANTLRParser.INT, "1"));
		expectUnsupportedGrammar(rootWithRules(node(ANTLRParser.RULES, "RULES"), modeBadId));

		GrammarAST modeNonRuleAst = node(ANTLRParser.MODE, "MODE");
		modeNonRuleAst.addChild(node(ANTLRParser.ID, "M"));
		GrammarAST fakeLexRule = node(ANTLRParser.RULE, "RULE");
		fakeLexRule.addChild(node(ANTLRParser.TOKEN_REF, "T"));
		fakeLexRule.addChild(new BlockAST(ANTLRParser.BLOCK));
		modeNonRuleAst.addChild(fakeLexRule);
		expectUnsupportedGrammar(rootWithRules(node(ANTLRParser.RULES, "RULES"), modeNonRuleAst));

		GrammarAST modeBadLexId = node(ANTLRParser.MODE, "MODE");
		modeBadLexId.addChild(node(ANTLRParser.ID, "M"));
		RuleAST lexRuleWrongId = new RuleAST(ANTLRParser.RULE);
		lexRuleWrongId.addChild(node(ANTLRParser.RULE_REF, "notToken"));
		lexRuleWrongId.addChild(new BlockAST(ANTLRParser.BLOCK));
		modeBadLexId.addChild(lexRuleWrongId);
		expectUnsupportedGrammar(rootWithRules(node(ANTLRParser.RULES, "RULES"), modeBadLexId));

		GrammarAST modeBadMod = node(ANTLRParser.MODE, "MODE");
		modeBadMod.addChild(node(ANTLRParser.ID, "M"));
		RuleAST lexBadMod = new RuleAST(ANTLRParser.RULE);
		lexBadMod.addChild(node(ANTLRParser.TOKEN_REF, "T"));
		GrammarAST rm = node(ANTLRParser.RULEMODIFIERS, "RULEMODIFIERS");
		rm.addChild(node(ANTLRParser.PUBLIC, "public"));
		lexBadMod.addChild(rm);
		lexBadMod.addChild(new BlockAST(ANTLRParser.BLOCK));
		modeBadMod.addChild(lexBadMod);
		expectUnsupportedGrammar(rootWithRules(node(ANTLRParser.RULES, "RULES"), modeBadMod));

		GrammarAST modeNoBlk = node(ANTLRParser.MODE, "MODE");
		modeNoBlk.addChild(node(ANTLRParser.ID, "M"));
		RuleAST lexNoBlk = new RuleAST(ANTLRParser.RULE);
		lexNoBlk.addChild(node(ANTLRParser.TOKEN_REF, "T"));
		lexNoBlk.addChild(node(ANTLRParser.ID, "notBlock"));
		modeNoBlk.addChild(lexNoBlk);
		expectUnsupportedGrammar(rootWithRules(node(ANTLRParser.RULES, "RULES"), modeNoBlk));
	}

	@Test
	public void testDirectGrammarAstWalkerRuleAndBodyUnsupportedGuards() {
		// rule() guards
		expectUnsupportedRule(node(ANTLRParser.RULE, "RULE"));
		expectUnsupportedRule(new RuleAST(ANTLRParser.ID));
		RuleAST rShort = new RuleAST(ANTLRParser.RULE);
		rShort.addChild(node(ANTLRParser.RULE_REF, "r"));
		expectUnsupportedRule(rShort);

		RuleAST rBadId = new RuleAST(ANTLRParser.RULE);
		rBadId.addChild(node(ANTLRParser.TOKEN_REF, "T"));
		rBadId.addChild(new BlockAST(ANTLRParser.BLOCK));
		expectUnsupportedRule(rBadId);

		// Empty RULEMODIFIERS and invalid modifier type
		RuleAST rEmptyMod = new RuleAST(ANTLRParser.RULE);
		rEmptyMod.addChild(node(ANTLRParser.RULE_REF, "r"));
		rEmptyMod.addChild(node(ANTLRParser.RULEMODIFIERS, "RULEMODIFIERS"));
		rEmptyMod.addChild(new BlockAST(ANTLRParser.BLOCK));
		expectUnsupportedRule(rEmptyMod);

		RuleAST rBadMod = new RuleAST(ANTLRParser.RULE);
		rBadMod.addChild(node(ANTLRParser.RULE_REF, "r"));
		GrammarAST rm = node(ANTLRParser.RULEMODIFIERS, "RULEMODIFIERS");
		rm.addChild(node(ANTLRParser.INT, "1"));
		rBadMod.addChild(rm);
		rBadMod.addChild(new BlockAST(ANTLRParser.BLOCK));
		expectUnsupportedRule(rBadMod);

		// Non-ActionAST ARG_ACTION, malformed RETURNS, empty THROWS, malformed LOCALS
		RuleAST rBadArg = new RuleAST(ANTLRParser.RULE);
		rBadArg.addChild(node(ANTLRParser.RULE_REF, "r"));
		rBadArg.addChild(node(ANTLRParser.ARG_ACTION, "[x]"));
		rBadArg.addChild(new BlockAST(ANTLRParser.BLOCK));
		expectUnsupportedRule(rBadArg);

		RuleAST rBadRet1 = new RuleAST(ANTLRParser.RULE);
		rBadRet1.addChild(node(ANTLRParser.RULE_REF, "r"));
		rBadRet1.addChild(node(ANTLRParser.RETURNS, "RETURNS"));
		rBadRet1.addChild(new BlockAST(ANTLRParser.BLOCK));
		expectUnsupportedRule(rBadRet1);

		RuleAST rBadRet2 = new RuleAST(ANTLRParser.RULE);
		rBadRet2.addChild(node(ANTLRParser.RULE_REF, "r"));
		GrammarAST retNode = node(ANTLRParser.RETURNS, "RETURNS");
		retNode.addChild(node(ANTLRParser.ARG_ACTION, "[x]"));
		rBadRet2.addChild(retNode);
		rBadRet2.addChild(new BlockAST(ANTLRParser.BLOCK));
		expectUnsupportedRule(rBadRet2);

		RuleAST rBadThrows = new RuleAST(ANTLRParser.RULE);
		rBadThrows.addChild(node(ANTLRParser.RULE_REF, "r"));
		rBadThrows.addChild(node(ANTLRParser.THROWS, "THROWS"));
		rBadThrows.addChild(new BlockAST(ANTLRParser.BLOCK));
		expectUnsupportedRule(rBadThrows);

		RuleAST rBadLocals = new RuleAST(ANTLRParser.RULE);
		rBadLocals.addChild(node(ANTLRParser.RULE_REF, "r"));
		GrammarAST locNode = node(ANTLRParser.LOCALS, "LOCALS");
		locNode.addChild(node(ANTLRParser.ARG_ACTION, "[x]"));
		rBadLocals.addChild(locNode);
		rBadLocals.addChild(new BlockAST(ANTLRParser.BLOCK));
		expectUnsupportedRule(rBadLocals);

		// Malformed rule AT action, missing BLOCK, malformed CATCH, malformed FINALLY, trailing junk
		RuleAST rBadAt = new RuleAST(ANTLRParser.RULE);
		rBadAt.addChild(node(ANTLRParser.RULE_REF, "r"));
		GrammarAST atBad = node(ANTLRParser.AT, "@");
		atBad.addChild(node(ANTLRParser.ID, "init"));
		atBad.addChild(node(ANTLRParser.INT, "1"));
		rBadAt.addChild(atBad);
		rBadAt.addChild(new BlockAST(ANTLRParser.BLOCK));
		expectUnsupportedRule(rBadAt);

		RuleAST rNoBlock = new RuleAST(ANTLRParser.RULE);
		rNoBlock.addChild(node(ANTLRParser.RULE_REF, "r"));
		rNoBlock.addChild(node(ANTLRParser.OPTIONS, "OPTIONS"));
		expectUnsupportedRule(rNoBlock);

		RuleAST rBadCatch = parserRuleWithBody(term(ANTLRParser.TOKEN_REF, "ID"));
		GrammarAST cBad = node(ANTLRParser.CATCH, "CATCH");
		cBad.addChild(node(ANTLRParser.ARG_ACTION, "[e]"));
		cBad.addChild(node(ANTLRParser.ACTION, "{}"));
		rBadCatch.addChild(cBad);
		expectUnsupportedRule(rBadCatch);

		RuleAST rBadFinally = parserRuleWithBody(term(ANTLRParser.TOKEN_REF, "ID"));
		GrammarAST fBad = node(ANTLRParser.FINALLY, "FINALLY");
		fBad.addChild(node(ANTLRParser.ACTION, "{}"));
		rBadFinally.addChild(fBad);
		expectUnsupportedRule(rBadFinally);

		RuleAST rTrailing = parserRuleWithBody(term(ANTLRParser.TOKEN_REF, "ID"));
		rTrailing.addChild(node(ANTLRParser.ID, "junk"));
		expectUnsupportedRule(rTrailing);

		// Body walker parser guards
		RuleAST emptyRuleBlk = new RuleAST(ANTLRParser.RULE);
		emptyRuleBlk.addChild(node(ANTLRParser.RULE_REF, "r"));
		emptyRuleBlk.addChild(new BlockAST(ANTLRParser.BLOCK));
		expectUnsupportedRule(emptyRuleBlk);

		RuleAST nonAltInRuleBlk = new RuleAST(ANTLRParser.RULE);
		nonAltInRuleBlk.addChild(node(ANTLRParser.RULE_REF, "r"));
		BlockAST badBlk = new BlockAST(ANTLRParser.BLOCK);
		badBlk.addChild(node(ANTLRParser.ALT, "ALT"));
		nonAltInRuleBlk.addChild(badBlk);
		expectUnsupportedRule(nonAltInRuleBlk);

		// alternative guards: null, wrong type, empty alt, null element
		expectUnsupportedAlt(null);
		expectUnsupportedAlt(new AltAST(ANTLRParser.ID));
		expectUnsupportedAlt(new AltAST(ANTLRParser.ALT));
		expectUnsupportedAlt(new NullableChildAltAST(ANTLRParser.ALT, term(ANTLRParser.TOKEN_REF, "ID"), null));

		// element guards: bad ASSIGN, non-ActionAST ACTION, non-PredAST SEMPRED, bad NOT, bad OPTIONAL, bad atom, bad DOT
		expectUnsupportedRule(parserRuleWithBody(node(ANTLRParser.ASSIGN, "=")));
		expectUnsupportedRule(parserRuleWithBody(node(ANTLRParser.ACTION, "{}")));
		expectUnsupportedRule(parserRuleWithBody(node(ANTLRParser.SEMPRED, "{p}?")));
		expectUnsupportedRule(parserRuleWithBody(node(ANTLRParser.NOT, "~")));
		GrammarAST notBadTarget = node(ANTLRParser.NOT, "~");
		notBadTarget.addChild(node(ANTLRParser.ID, "x"));
		expectUnsupportedRule(parserRuleWithBody(notBadTarget));
		expectUnsupportedRule(parserRuleWithBody(node(ANTLRParser.OPTIONAL, "?")));
		expectUnsupportedRule(parserRuleWithBody(node(ANTLRParser.INT, "1")));

		GrammarAST dotBad1 = node(ANTLRParser.DOT, ".");
		dotBad1.addChild(node(ANTLRParser.ID, "A"));
		expectUnsupportedRule(parserRuleWithBody(dotBad1));
		GrammarAST dotBad2 = node(ANTLRParser.DOT, ".");
		dotBad2.addChild(node(ANTLRParser.ID, "A"));
		dotBad2.addChild(node(ANTLRParser.INT, "1"));
		expectUnsupportedRule(parserRuleWithBody(dotBad2));

		// blockSet guards: empty SET, null element, bad element type
		expectUnsupportedRule(parserRuleWithBody(node(ANTLRParser.SET, "SET")));
		expectUnsupportedRule(parserRuleWithBody(new NullableChildAST(ANTLRParser.SET, (Tree) null)));
		GrammarAST badSetEl = node(ANTLRParser.SET, "SET");
		badSetEl.addChild(node(ANTLRParser.INT, "1"));
		expectUnsupportedRule(parserRuleWithBody(badSetEl));

		// block guards: wrong child under OPTIONAL, empty block, non-AltAST child in block
		GrammarAST optNonBlk = node(ANTLRParser.OPTIONAL, "?");
		optNonBlk.addChild(node(ANTLRParser.ID, "x"));
		expectUnsupportedRule(parserRuleWithBody(optNonBlk));
		expectUnsupportedRule(parserRuleWithBody(new BlockAST(ANTLRParser.BLOCK)));
		BlockAST blkNonAlt = new BlockAST(ANTLRParser.BLOCK);
		blkNonAlt.addChild(node(ANTLRParser.ALT, "ALT"));
		expectUnsupportedRule(parserRuleWithBody(blkNonAlt));

		// ruleref guards: non-ActionAST ARG_ACTION, trailing child
		RuleRefAST rrBadArg = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r"));
		rrBadArg.addChild(node(ANTLRParser.ARG_ACTION, "[x]"));
		expectUnsupportedRule(parserRuleWithBody(rrBadArg));
		RuleRefAST rrExtra = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r"));
		rrExtra.addChild(node(ANTLRParser.INT, "1"));
		expectUnsupportedRule(parserRuleWithBody(rrExtra));

		// terminal non-TerminalAST, optionalElementOptions extra child, elementOptions non-GrammarASTWithOptions parent, bad option child, bad range
		expectUnsupportedRule(parserRuleWithBody(node(ANTLRParser.TOKEN_REF, "ID")));
		TerminalAST termBadOpt = term(ANTLRParser.TOKEN_REF, "ID");
		termBadOpt.addChild(node(ANTLRParser.INT, "1"));
		expectUnsupportedRule(parserRuleWithBody(termBadOpt));

		GrammarAST eoNoOwner = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		GrammarAST fakeParent = node(ANTLRParser.WILDCARD, ".");
		fakeParent.addChild(eoNoOwner);
		expectUnsupportedRule(parserRuleWithBody(fakeParent));

		TerminalAST termNullOpt = term(ANTLRParser.TOKEN_REF, "ID");
		termNullOpt.addChild(new NullableChildAST(ANTLRParser.ELEMENT_OPTIONS, (Tree) null));
		expectUnsupportedRule(parserRuleWithBody(termNullOpt));

		TerminalAST termBadOptVal = term(ANTLRParser.TOKEN_REF, "ID");
		GrammarAST eoBadAssign = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		GrammarAST assignBad = node(ANTLRParser.ASSIGN, "=");
		assignBad.addChild(node(ANTLRParser.ID, "k"));
		assignBad.addChild(node(ANTLRParser.COLON, ":"));
		eoBadAssign.addChild(assignBad);
		termBadOptVal.addChild(eoBadAssign);
		expectUnsupportedRule(parserRuleWithBody(termBadOptVal));

		TerminalAST termBadOptKind = term(ANTLRParser.TOKEN_REF, "ID");
		GrammarAST eoBadKind = node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		eoBadKind.addChild(node(ANTLRParser.INT, "1"));
		termBadOptKind.addChild(eoBadKind);
		expectUnsupportedRule(parserRuleWithBody(termBadOptKind));

		GrammarAST badRange = node(ANTLRParser.RANGE, "..");
		badRange.addChild(node(ANTLRParser.STRING_LITERAL, "'a'"));
		badRange.addChild(term(ANTLRParser.STRING_LITERAL, "'z'"));
		expectUnsupportedRule(parserRuleWithBody(badRange));
	}

	@Test
	public void testDirectGrammarBodyWalkerLexerGuardsAndVisitorSupport() throws Exception {
		// Lexer block guards via grammarSpec
		GrammarAST rules;

		// empty lexer rule block
		RuleAST lexEmptyBlk = new RuleAST(ANTLRParser.RULE);
		lexEmptyBlk.addChild(node(ANTLRParser.TOKEN_REF, "T"));
		lexEmptyBlk.addChild(new BlockAST(ANTLRParser.BLOCK));
		rules = node(ANTLRParser.RULES, "RULES");
		rules.addChild(lexEmptyBlk);
		expectUnsupportedGrammar(rootWithRules(rules));

		// non-AltAST in lexerRuleBlock
		RuleAST lexNonAlt = new RuleAST(ANTLRParser.RULE);
		lexNonAlt.addChild(node(ANTLRParser.TOKEN_REF, "T"));
		BlockAST lb = new BlockAST(ANTLRParser.BLOCK);
		lb.addChild(node(ANTLRParser.ALT, "ALT"));
		lexNonAlt.addChild(lb);
		rules = node(ANTLRParser.RULES, "RULES");
		rules.addChild(lexNonAlt);
		expectUnsupportedGrammar(rootWithRules(rules));

		// LEXER_ALT_ACTION with < 2 children, wrong alt type, empty lexerElements, bad lexerCommand
		AltAST laaShort = new AltAST(ANTLRParser.LEXER_ALT_ACTION);
		laaShort.addChild(new AltAST(ANTLRParser.ALT));
		rules = node(ANTLRParser.RULES, "RULES");
		rules.addChild(lexerRuleWithAlt(laaShort));
		expectUnsupportedGrammar(rootWithRules(rules));

		AltAST wrongLexAltType = new AltAST(ANTLRParser.ID);
		rules = node(ANTLRParser.RULES, "RULES");
		rules.addChild(lexerRuleWithAlt(wrongLexAltType));
		expectUnsupportedGrammar(rootWithRules(rules));

		AltAST emptyLexAlt = new AltAST(ANTLRParser.ALT);
		rules = node(ANTLRParser.RULES, "RULES");
		rules.addChild(lexerRuleWithAlt(emptyLexAlt));
		expectUnsupportedGrammar(rootWithRules(rules));

		AltAST laaNullCmd = new NullableChildAltAST(ANTLRParser.LEXER_ALT_ACTION,
			new NullableChildAltAST(ANTLRParser.ALT, term(ANTLRParser.STRING_LITERAL, "'a'")), null);
		rules = node(ANTLRParser.RULES, "RULES");
		rules.addChild(lexerRuleWithAlt(laaNullCmd));
		expectUnsupportedGrammar(rootWithRules(rules));

		AltAST laaBadCall = new AltAST(ANTLRParser.LEXER_ALT_ACTION);
		AltAST innerAlt = new AltAST(ANTLRParser.ALT);
		innerAlt.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		laaBadCall.addChild(innerAlt);
		GrammarAST badCall = node(ANTLRParser.LEXER_ACTION_CALL, "LEXER_ACTION_CALL");
		badCall.addChild(node(ANTLRParser.ID, "channel"));
		badCall.addChild(node(ANTLRParser.COLON, ":"));
		laaBadCall.addChild(badCall);
		rules = node(ANTLRParser.RULES, "RULES");
		rules.addChild(lexerRuleWithAlt(laaBadCall));
		expectUnsupportedGrammar(rootWithRules(rules));

		AltAST laaBadCmdType = new AltAST(ANTLRParser.LEXER_ALT_ACTION);
		AltAST innerAlt2 = new AltAST(ANTLRParser.ALT);
		innerAlt2.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		laaBadCmdType.addChild(innerAlt2);
		laaBadCmdType.addChild(node(ANTLRParser.INT, "9"));
		rules = node(ANTLRParser.RULES, "RULES");
		rules.addChild(lexerRuleWithAlt(laaBadCmdType));
		expectUnsupportedGrammar(rootWithRules(rules));

		// lexerElement guards: null, bad ASSIGN, non-ActionAST, non-PredAST, bad OPTIONAL, bad lexerBlock, bad NOT, bad lexerAtom
		GrammarAST[] badLexElems = new GrammarAST[] {
			node(ANTLRParser.ASSIGN, "="),
			node(ANTLRParser.ACTION, "{}"),
			node(ANTLRParser.SEMPRED, "{p}?"),
			node(ANTLRParser.OPTIONAL, "?"),
			new BlockAST(ANTLRParser.BLOCK),
			node(ANTLRParser.NOT, "~"),
			node(ANTLRParser.INT, "1")
		};
		for (GrammarAST badEl : badLexElems) {
			AltAST a = new AltAST(ANTLRParser.ALT);
			a.addChild(badEl);
			rules = node(ANTLRParser.RULES, "RULES");
			rules.addChild(lexerRuleWithAlt(a));
			expectUnsupportedGrammar(rootWithRules(rules));
		}

		// null lexerElement & non-BLOCK under lexer OPTIONAL
		rules = node(ANTLRParser.RULES, "RULES");
		rules.addChild(lexerRuleWithAlt(new NullableChildAltAST(ANTLRParser.ALT, (Tree) null)));
		expectUnsupportedGrammar(rootWithRules(rules));

		GrammarAST lexOptBad = node(ANTLRParser.OPTIONAL, "?");
		lexOptBad.addChild(node(ANTLRParser.ID, "x"));
		AltAST aOptBad = new AltAST(ANTLRParser.ALT);
		aOptBad.addChild(lexOptBad);
		rules = node(ANTLRParser.RULES, "RULES");
		rules.addChild(lexerRuleWithAlt(aOptBad));
		expectUnsupportedGrammar(rootWithRules(rules));

		// GrammarTreeVisitorSupport InvocationTargetException unwrapping (with and without ErrorManager)
		final List<ANTLRMessage> toolErrors = new ArrayList<ANTLRMessage>();
		Tool tool = new Tool();
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { toolErrors.add(msg); }
			@Override public void warning(ANTLRMessage msg) { }
		});
		final ErrorManager errMgr = tool.errMgr;
		GrammarTreeVisitor throwingVisitor = new GrammarTreeVisitor() {
			@Override
			public ErrorManager getErrorManager() {
				return errMgr;
			}

			@Override
			public void discoverGrammar(GrammarRootAST root, GrammarAST ID) {
				throw new IllegalStateException("boom");
			}
		};
		GrammarRootAST valid = tool.parseGrammarFromString("grammar T; r : 'a';");
		GrammarTreeVisitorSupport.visit(throwingVisitor, valid, "grammarSpec");
		assertEquals(1, toolErrors.size());

		// Also cover errMgr == null branch on InvocationTargetException without printing noise
		GrammarTreeVisitor throwingNoErrMgr = new GrammarTreeVisitor() {
			@Override
			public void discoverGrammar(GrammarRootAST root, GrammarAST ID) {
				throw new IllegalStateException("boom2");
			}
		};
		PrintStream origErr = System.err;
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		try {
			System.setErr(new PrintStream(errBuf, true, "UTF-8"));
			GrammarTreeVisitorSupport.visit(throwingNoErrMgr, valid, "grammarSpec");
		}
		finally {
			System.setErr(origErr);
		}
		assertTrue(errBuf.toString("UTF-8").contains("boom2"));
	}
}
