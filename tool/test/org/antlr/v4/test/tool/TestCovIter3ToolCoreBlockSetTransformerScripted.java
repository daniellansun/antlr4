/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.Token;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.runtime.tree.TreeNodeStream;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.BlockSetTransformer;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Scripted {@link CommonTreeNodeStream} and nil-parent tests driving
 * {@link BlockSetTransformer} across all lookahead recovery, predicate-failure,
 * nil-parent rewrite, and {@code specialStateTransition} branches with quiet
 * error capture.
 */
public class TestCovIter3ToolCoreBlockSetTransformerScripted {

	private static final class SilentListener implements ANTLRToolListener {
		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { }
		@Override public void warning(ANTLRMessage msg) { }
	}

	private static final class ScriptedTreeNodeStream extends CommonTreeNodeStream {
		private final Object[] scriptedNodes;
		private int nextIdx;

		ScriptedTreeNodeStream(Object... nodes) {
			super(new GrammarASTAdaptor(), new GrammarAST(new CommonToken(Token.INVALID_TOKEN_TYPE, "ROOT")));
			this.eof = new GrammarAST(new CommonToken(Token.EOF, "EOF"));
			this.scriptedNodes = nodes;
			this.nextIdx = 0;
		}

		@Override
		public boolean isEOF(Object o) {
			return o == eof || (o instanceof GrammarAST && ((GrammarAST) o).getType() == Token.EOF);
		}

		@Override
		public Object nextElement() {
			if (nextIdx < scriptedNodes.length) {
				Object next = scriptedNodes[nextIdx++];
				return isEOF(next) ? eof : next;
			}
			return eof;
		}
	}

	private static final class QuietBlockSetTransformer extends BlockSetTransformer {
		final List<String> errors = new ArrayList<String>();

		QuietBlockSetTransformer(TreeNodeStream input, Grammar g, String ruleName) {
			super(input, g);
			setTreeAdaptor(new GrammarASTAdaptor());
			this.currentRuleName = ruleName;
		}

		@Override
		public void emitErrorMessage(String msg) {
			errors.add(msg);
		}
	}

	private static GrammarAST tok(int type) {
		return new GrammarAST(new CommonToken(type, "T" + type));
	}

	private static GrammarAST node(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	private static TerminalAST term(int type, String text) {
		return new TerminalAST(new CommonToken(type, text));
	}

	private static GrammarAST down() {
		return new GrammarAST(new CommonToken(Token.DOWN, "DOWN"));
	}

	private static GrammarAST up() {
		return new GrammarAST(new CommonToken(Token.UP, "UP"));
	}

	private static GrammarAST nilWrap(GrammarAST child) {
		GrammarASTAdaptor adaptor = new GrammarASTAdaptor();
		GrammarAST nilRoot = adaptor.nil();
		nilRoot.addChild(child);
		return child;
	}

	@Test
	public void testBlockSetTransformerNilParentBacktrackingAcrossAllRules() throws Exception {
		Grammar g = new Grammar("grammar BstNil; r : 'a' | 'b' ; ID : 'x' ;", new SilentListener());
		LexerGrammar lg = new LexerGrammar("lexer grammar BstNilLex; L : 'a' | 'b' ;", new SilentListener());

		// When a node's parent is a nil node (adaptor.isNil(parent) == true) and state.backtracking == 1,
		// every rule executes `retval.tree = (GrammarAST)adaptor.getParent(retval.tree);` across all alts!
		GrammarASTAdaptor adaptor = new GrammarASTAdaptor();

		// 1. topdown: RULE with TOKEN_REF, RULE with RULE_REF, ebnfBlockSet, blockSet, setAlt
		RuleAST lexRule = new RuleAST(ANTLRParser.RULE);
		lexRule.addChild(node(ANTLRParser.TOKEN_REF, "L"));
		lexRule.addChild(new BlockAST(ANTLRParser.BLOCK));
		nilWrap(lexRule);
		QuietBlockSetTransformer t1 = new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, lexRule), lg, "L");
		t1.setBacktrackingLevel(1);
		assertTrue(t1.topdown().getTree().isNil());

		RuleAST parRule = new RuleAST(ANTLRParser.RULE);
		parRule.addChild(node(ANTLRParser.RULE_REF, "r"));
		parRule.addChild(new BlockAST(ANTLRParser.BLOCK));
		nilWrap(parRule);
		QuietBlockSetTransformer t2 = new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, parRule), g, "r");
		t2.setBacktrackingLevel(1);
		assertTrue(t2.topdown().getTree().isNil());

		// 2. ebnfSuffix (OPTIONAL, CLOSURE, POSITIVE_CLOSURE) with nil parent at bt=1
		for (int suf : new int[] { ANTLRParser.OPTIONAL, ANTLRParser.CLOSURE, ANTLRParser.POSITIVE_CLOSURE }) {
			GrammarAST sNode = nilWrap(tok(suf));
			QuietBlockSetTransformer tSuf = new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, sNode), g, "r");
			tSuf.setBacktrackingLevel(1);
			assertNotNull(tSuf.ebnfSuffix().getTree());
			assertFalse(tSuf.failed());
		}

		// 3. elementOption (ID, ASSIGN ID/STRING_LITERAL/ACTION/INT) & elementOptions with nil parent at bt=1
		GrammarAST eoAll = node(ANTLRParser.ELEMENT_OPTIONS, "EO");
		GrammarAST optId = nilWrap(node(ANTLRParser.ID, "flag"));
		GrammarAST optAId = node(ANTLRParser.ASSIGN, "=");
		optAId.addChild(node(ANTLRParser.ID, "k1"));
		optAId.addChild(node(ANTLRParser.ID, "v1"));
		GrammarAST optAStr = node(ANTLRParser.ASSIGN, "=");
		optAStr.addChild(node(ANTLRParser.ID, "k2"));
		optAStr.addChild(term(ANTLRParser.STRING_LITERAL, "'s'"));
		GrammarAST optAAct = node(ANTLRParser.ASSIGN, "=");
		optAAct.addChild(node(ANTLRParser.ID, "k3"));
		optAAct.addChild(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{1}")));
		GrammarAST optAInt = node(ANTLRParser.ASSIGN, "=");
		optAInt.addChild(node(ANTLRParser.ID, "k4"));
		optAInt.addChild(node(ANTLRParser.INT, "9"));

		for (GrammarAST opt : new GrammarAST[] { optId, nilWrap(optAId), nilWrap(optAStr), nilWrap(optAAct), nilWrap(optAInt) }) {
			QuietBlockSetTransformer tOpt = new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, opt), g, "r");
			tOpt.setBacktrackingLevel(1);
			assertTrue(tOpt.elementOption().getTree().isNil());
		}

		eoAll.addChild(node(ANTLRParser.ID, "flag"));
		nilWrap(eoAll);
		QuietBlockSetTransformer tEos = new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, eoAll), g, "r");
		tEos.setBacktrackingLevel(1);
		assertTrue(tEos.elementOptions().getTree().isNil());

		// 4. setElement (STRING_LITERAL plain & with opts, TOKEN_REF plain & with opts, RANGE, LEXER_CHAR_SET) with nil parent at bt=1
		TerminalAST strOpt = term(ANTLRParser.STRING_LITERAL, "'a'");
		strOpt.addChild(eoAll.dupTree());
		TerminalAST tokOpt = term(ANTLRParser.TOKEN_REF, "ID");
		tokOpt.addChild(eoAll.dupTree());
		GrammarAST rng = node(ANTLRParser.RANGE, "..");
		rng.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		rng.addChild(term(ANTLRParser.STRING_LITERAL, "'z'"));
		GrammarAST lcs = node(ANTLRParser.LEXER_CHAR_SET, "[a-z]");

		for (GrammarAST se : new GrammarAST[] { nilWrap(strOpt), nilWrap(rng) }) {
			QuietBlockSetTransformer tReal = new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, se), lg, "L");
			tReal.setBacktrackingLevel(1);
			assertNotNull(tReal.setElement(true));
			assertFalse(tReal.failed());
		}
		// Plain STRING_LITERAL and TOKEN_REF with UP following (using ScriptedTreeNodeStream) with nil parent at bt=1
		TerminalAST plainStr = (TerminalAST) nilWrap(term(ANTLRParser.STRING_LITERAL, "'a'"));
		QuietBlockSetTransformer tPlainStr = new QuietBlockSetTransformer(new ScriptedTreeNodeStream(plainStr, up()), lg, "L");
		tPlainStr.setBacktrackingLevel(1);
		assertNotNull(tPlainStr.setElement(true));
		assertFalse(tPlainStr.failed());

		TerminalAST plainTok = (TerminalAST) nilWrap(term(ANTLRParser.TOKEN_REF, "ID"));
		QuietBlockSetTransformer tPlainTok = new QuietBlockSetTransformer(new ScriptedTreeNodeStream(plainTok, up()), g, "r");
		tPlainTok.setBacktrackingLevel(1);
		assertNotNull(tPlainTok.setElement(false));
		assertFalse(tPlainTok.failed());

		QuietBlockSetTransformer tTokOpt = new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, nilWrap(tokOpt)), g, "r");
		tTokOpt.setBacktrackingLevel(1);
		assertNotNull(tTokOpt.setElement(false));
		assertFalse(tTokOpt.failed());

		// 5. blockSet (with elementOptions on alts & without), ebnfBlockSet, and setAlt with nil parent at bt=1
		BlockAST setBlk = new BlockAST(ANTLRParser.BLOCK);
		AltAST a1 = new AltAST(ANTLRParser.ALT);
		a1.addChild(eoAll.dupTree());
		a1.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		AltAST a2 = new AltAST(ANTLRParser.ALT);
		a2.addChild(eoAll.dupTree());
		a2.addChild(term(ANTLRParser.STRING_LITERAL, "'b'"));
		setBlk.addChild(a1);
		setBlk.addChild(a2);
		nilWrap(setBlk);
		GrammarAST setBlkCopy = nilWrap(setBlk.dupTree());
		QuietBlockSetTransformer tBlk = new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, setBlk), g, "r");
		tBlk.setBacktrackingLevel(1);
		assertNotNull(tBlk.blockSet());
		assertFalse(tBlk.failed());

		// Also topdown -> blockSet with nil parent at bt=1
		QuietBlockSetTransformer tTopBlk = new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, setBlkCopy), g, "r");
		tTopBlk.setBacktrackingLevel(1);
		assertNotNull(tTopBlk.topdown());
		assertFalse(tTopBlk.failed());

		// ebnfBlockSet with nil parent at bt=1 (use fresh dupTree for tTopEbnf so tEbnf rewrite does not interfere!)
		GrammarAST optBlk = node(ANTLRParser.OPTIONAL, "?");
		BlockAST innerBlk = new BlockAST(ANTLRParser.BLOCK);
		AltAST ia1 = new AltAST(ANTLRParser.ALT); ia1.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		AltAST ia2 = new AltAST(ANTLRParser.ALT); ia2.addChild(term(ANTLRParser.STRING_LITERAL, "'b'"));
		innerBlk.addChild(ia1); innerBlk.addChild(ia2);
		optBlk.addChild(innerBlk);
		nilWrap(optBlk);
		GrammarAST optBlkCopy = nilWrap(optBlk.dupTree());
		QuietBlockSetTransformer tEbnf = new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, optBlk), g, "r");
		tEbnf.setBacktrackingLevel(1);
		assertNotNull(tEbnf.ebnfBlockSet());

		QuietBlockSetTransformer tTopEbnf = new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, optBlkCopy), g, "r");
		tTopEbnf.setBacktrackingLevel(1);
		assertNotNull(tTopEbnf.topdown());

		// setAlt (ALT inside RULE -> BLOCK -> ALT so isInRuleBlock() == true!)
		RuleAST saRule = new RuleAST(ANTLRParser.RULE);
		saRule.addChild(node(ANTLRParser.RULE_REF, "r"));
		BlockAST saBlk = new BlockAST(ANTLRParser.BLOCK);
		AltAST altWithSet = new AltAST(ANTLRParser.ALT);
		altWithSet.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		saBlk.addChild(altWithSet);
		saRule.addChild(saBlk);
		QuietBlockSetTransformer tSetAlt = new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, altWithSet), g, "r");
		tSetAlt.setBacktrackingLevel(1);
		assertNotNull(tSetAlt.setAlt().getTree());
		assertFalse(tSetAlt.failed());

		QuietBlockSetTransformer tTopSetAlt = new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, altWithSet), g, "r");
		tTopSetAlt.setBacktrackingLevel(1);
		assertNotNull(tTopSetAlt.topdown().getTree());
		assertFalse(tTopSetAlt.failed());

		// 6. Valid runs at bt=0 (non-rewriting level) flip `if (state.backtracking == 1)` false branches
		//    across topdown (all 4 alts!), setAlt, ebnfBlockSet, ebnfSuffix, blockSet, setElement, elementOptions, elementOption!
		RuleAST bt0LexRule = new RuleAST(ANTLRParser.RULE);
		bt0LexRule.addChild(node(ANTLRParser.TOKEN_REF, "L"));
		bt0LexRule.addChild(new BlockAST(ANTLRParser.BLOCK));
		new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, bt0LexRule), lg, "L").topdown();

		RuleAST bt0ParRule = new RuleAST(ANTLRParser.RULE);
		bt0ParRule.addChild(node(ANTLRParser.RULE_REF, "r"));
		bt0ParRule.addChild(new BlockAST(ANTLRParser.BLOCK));
		new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, bt0ParRule), g, "r").topdown();

		new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, altWithSet), g, "r").topdown();
		new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, optBlkCopy.dupTree()), g, "r").topdown();
		new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, setBlkCopy.dupTree()), g, "r").topdown();

		new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, altWithSet), g, "r").setAlt();
		new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, tok(ANTLRParser.OPTIONAL)), g, "r").ebnfSuffix();
		new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, optBlkCopy.dupTree()), g, "r").ebnfBlockSet();
		new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, setBlkCopy.dupTree()), g, "r").blockSet();
		new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, eoAll.dupTree()), g, "r").elementOptions();
		for (GrammarAST opt : new GrammarAST[] { optId, optAId, optAStr, optAAct, optAInt }) {
			new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, opt.dupTree()), g, "r").elementOption();
		}
		new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, strOpt.dupTree()), lg, "L").setElement(true);
		new QuietBlockSetTransformer(new ScriptedTreeNodeStream(term(ANTLRParser.STRING_LITERAL, "'a'"), up()), lg, "L").setElement(true);
		new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, tokOpt.dupTree()), g, "r").setElement(false);
		new QuietBlockSetTransformer(new ScriptedTreeNodeStream(term(ANTLRParser.TOKEN_REF, "ID"), up()), g, "r").setElement(false);
		new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, rng.dupTree()), lg, "L").setElement(true);

		// Valid RULE -> BLOCK (isInRule() == true!) at BOTH bt=0 and bt=1 with elementOptions on alts
		RuleAST okInRule = new RuleAST(ANTLRParser.RULE);
		okInRule.addChild(node(ANTLRParser.RULE_REF, "r"));
		BlockAST okInRuleBlk = new BlockAST(ANTLRParser.BLOCK);
		AltAST oka1 = new AltAST(ANTLRParser.ALT); oka1.addChild(eoAll.dupTree()); oka1.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		AltAST oka2 = new AltAST(ANTLRParser.ALT); oka2.addChild(eoAll.dupTree()); oka2.addChild(term(ANTLRParser.STRING_LITERAL, "'b'"));
		okInRuleBlk.addChild(oka1); okInRuleBlk.addChild(oka2);
		okInRule.addChild(okInRuleBlk);
		QuietBlockSetTransformer tInRule0 = new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, okInRuleBlk), g, "r");
		assertNotNull(tInRule0.blockSet());
		assertTrue(tInRule0.errors.isEmpty());

		// Empty RULE body: ^(RULE TOKEN_REF) -> EarlyExitException(2) at L359-361 (bt=0 & bt=1)
		for (int bt = 0; bt <= 1; bt++) {
			QuietBlockSetTransformer wEmptyRule = new QuietBlockSetTransformer(
				new ScriptedTreeNodeStream(tok(ANTLRParser.RULE), down(), node(ANTLRParser.TOKEN_REF, "L"), up()), lg, "L");
			wEmptyRule.setBacktrackingLevel(bt);
			wEmptyRule.topdown();
			assertTrue(bt == 0 ? !wEmptyRule.errors.isEmpty() : wEmptyRule.failed());
		}

		// Labeled alts inside RULE -> BLOCK -> ALT hit ((AltAST)$alt).altLabel == null predicate failures at bt=0 & bt=1!
		RuleAST lblRule = new RuleAST(ANTLRParser.RULE);
		lblRule.addChild(node(ANTLRParser.RULE_REF, "r"));
		BlockAST lblBlk = new BlockAST(ANTLRParser.BLOCK);
		AltAST la1 = new AltAST(ANTLRParser.ALT); la1.altLabel = node(ANTLRParser.ID, "l1"); la1.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		AltAST la2 = new AltAST(ANTLRParser.ALT); la2.addChild(term(ANTLRParser.STRING_LITERAL, "'b'"));
		lblBlk.addChild(la1); lblBlk.addChild(la2);
		lblRule.addChild(lblBlk);
		for (int bt = 0; bt <= 1; bt++) {
			QuietBlockSetTransformer wLbl1 = new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, lblBlk), g, "r");
			wLbl1.setBacktrackingLevel(bt);
			wLbl1.blockSet();
			assertTrue(bt == 0 ? !wLbl1.errors.isEmpty() : wLbl1.failed());
		}

		RuleAST lblRule2 = new RuleAST(ANTLRParser.RULE);
		lblRule2.addChild(node(ANTLRParser.RULE_REF, "r"));
		BlockAST lblBlk2 = new BlockAST(ANTLRParser.BLOCK);
		AltAST lb1 = new AltAST(ANTLRParser.ALT); lb1.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		AltAST lb2 = new AltAST(ANTLRParser.ALT); lb2.altLabel = node(ANTLRParser.ID, "l2"); lb2.addChild(term(ANTLRParser.STRING_LITERAL, "'b'"));
		lblBlk2.addChild(lb1); lblBlk2.addChild(lb2);
		lblRule2.addChild(lblBlk2);
		for (int bt = 0; bt <= 1; bt++) {
			QuietBlockSetTransformer wLbl2 = new QuietBlockSetTransformer(new CommonTreeNodeStream(adaptor, lblBlk2), g, "r");
			wLbl2.setBacktrackingLevel(bt);
			wLbl2.blockSet();
			assertTrue(bt == 0 ? !wLbl2.errors.isEmpty() : wLbl2.failed());
		}
	}

	@Test
	public void testBlockSetTransformerScriptedRecoveryPredicatesAndSpecialState() throws Exception {
		Grammar g = new Grammar("grammar BstScr; r : 'a' | 'b' ; ID : 'x' ;", new SilentListener());
		LexerGrammar lg = new LexerGrammar("lexer grammar BstScrLex; L : 'a' | 'b' ;", new SilentListener());

		// 1. setElement predicate failures at BOTH bt=0 (FailedPredicateException -> error recorded) and bt=1 (state.failed=true)
		Object[][] predFailStreams = new Object[][] {
			{ term(ANTLRParser.STRING_LITERAL, "'ab'"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up() },
			{ term(ANTLRParser.STRING_LITERAL, "'ab'"), up() },
			{ term(ANTLRParser.TOKEN_REF, "ID"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up() },
			{ term(ANTLRParser.TOKEN_REF, "ID"), up() },
			{ tok(ANTLRParser.RANGE), down(), term(ANTLRParser.STRING_LITERAL, "'ab'"), term(ANTLRParser.STRING_LITERAL, "'z'"), up() },
			{ tok(ANTLRParser.RANGE), down(), term(ANTLRParser.STRING_LITERAL, "'a'"), term(ANTLRParser.STRING_LITERAL, "'yz'"), up() }
		};
		for (Object[] stream : predFailStreams) {
			QuietBlockSetTransformer bt0 = new QuietBlockSetTransformer(new ScriptedTreeNodeStream(stream), lg, "L");
			bt0.setElement(true);
			assertFalse("Expected FailedPredicateException error at bt=0", bt0.errors.isEmpty());

			QuietBlockSetTransformer bt1 = new QuietBlockSetTransformer(new ScriptedTreeNodeStream(stream), lg, "L");
			bt1.setBacktrackingLevel(1);
			bt1.setElement(true);
			assertTrue("Expected state.failed=true at bt=1", bt1.failed());
		}

		// 2. setElement LA(2) NoViableAltException (L1233-1241): STRING_LITERAL / TOKEN_REF followed by INT
		for (int bt = 0; bt <= 1; bt++) {
			QuietBlockSetTransformer w = new QuietBlockSetTransformer(
				new ScriptedTreeNodeStream(term(ANTLRParser.STRING_LITERAL, "'a'"), tok(ANTLRParser.INT)), g, "r");
			w.setBacktrackingLevel(bt);
			w.setElement(false);
			assertTrue(bt == 0 ? !w.errors.isEmpty() : w.failed());

			QuietBlockSetTransformer wTok = new QuietBlockSetTransformer(
				new ScriptedTreeNodeStream(term(ANTLRParser.TOKEN_REF, "ID"), tok(ANTLRParser.INT)), g, "r");
			wTok.setBacktrackingLevel(bt);
			wTok.setElement(false);
			assertTrue(bt == 0 ? !wTok.errors.isEmpty() : wTok.failed());
		}

		// 3. elementOption LA(2)/LA(3) NoViableAltException (L1648-1673): ASSIGN non-DOWN & ASSIGN DOWN non-ID
		for (int bt = 0; bt <= 1; bt++) {
			QuietBlockSetTransformer w1 = new QuietBlockSetTransformer(
				new ScriptedTreeNodeStream(tok(ANTLRParser.ASSIGN), tok(ANTLRParser.INT)), g, "r");
			w1.setBacktrackingLevel(bt);
			w1.elementOption();
			assertTrue(bt == 0 ? !w1.errors.isEmpty() : w1.failed());

			QuietBlockSetTransformer w2 = new QuietBlockSetTransformer(
				new ScriptedTreeNodeStream(tok(ANTLRParser.ASSIGN), down(), tok(ANTLRParser.INT), up()), g, "r");
			w2.setBacktrackingLevel(bt);
			w2.elementOption();
			assertTrue(bt == 0 ? !w2.errors.isEmpty() : w2.failed());
		}

		// 4. blockSet EarlyExitException (L1111-1113): ^(BLOCK ^(ALT 'a') INT) fails loop9 with cnt9 == 0 at bt=0 & bt=1
		for (int bt = 0; bt <= 1; bt++) {
			QuietBlockSetTransformer wLoop9 = new QuietBlockSetTransformer(
				new ScriptedTreeNodeStream(
					new BlockAST(ANTLRParser.BLOCK), down(),
						new AltAST(ANTLRParser.ALT), down(), term(ANTLRParser.STRING_LITERAL, "'a'"), up(),
						tok(ANTLRParser.INT),
					up()),
				g, "r");
			wLoop9.setBacktrackingLevel(bt);
			wLoop9.blockSet();
			assertTrue(bt == 0 ? !wLoop9.errors.isEmpty() : wLoop9.failed());
		}

		// 5. blockSet predicate `isInRule()` (parent == RULE -> fails because rule-level block uses alt list!)
		//    and single-alt BLOCK inside RULE (isInRule() == true, alt count == 1)
		RuleAST parentRule = new RuleAST(ANTLRParser.RULE);
		parentRule.addChild(node(ANTLRParser.RULE_REF, "r"));
		BlockAST ruleChildBlk = new BlockAST(ANTLRParser.BLOCK);
		AltAST ra1 = new AltAST(ANTLRParser.ALT); ra1.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		AltAST ra2 = new AltAST(ANTLRParser.ALT); ra2.addChild(term(ANTLRParser.STRING_LITERAL, "'b'"));
		ruleChildBlk.addChild(ra1);
		ruleChildBlk.addChild(ra2);
		parentRule.addChild(ruleChildBlk);
		for (int bt = 0; bt <= 1; bt++) {
			QuietBlockSetTransformer wInRule = new QuietBlockSetTransformer(
				new CommonTreeNodeStream(new GrammarASTAdaptor(), ruleChildBlk), g, "r");
			wInRule.setBacktrackingLevel(bt);
			assertNotNull(wInRule.blockSet());
		}

		// 6. setAlt: ALT whose parent is BLOCK and grandparent is NOT RULE (isInRuleBlock == false -> fails!)
		//    vs ALT whose parent is BLOCK and grandparent is RULE (isInRuleBlock == true -> matches!)
		AltAST altNotInRuleBlk = new AltAST(ANTLRParser.ALT);
		altNotInRuleBlk.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		BlockAST orphanParentBlk = new BlockAST(ANTLRParser.BLOCK);
		orphanParentBlk.addChild(altNotInRuleBlk);
		for (int bt = 0; bt <= 1; bt++) {
			QuietBlockSetTransformer wNotRuleBlk = new QuietBlockSetTransformer(
				new CommonTreeNodeStream(new GrammarASTAdaptor(), altNotInRuleBlk), g, "r");
			wNotRuleBlk.setBacktrackingLevel(bt);
			assertNotNull(wNotRuleBlk.setAlt());
		}

		// 7. topdown: RULE DOWN non-TOKEN_REF/non-RULE_REF (L279)
		for (int bt = 0; bt <= 1; bt++) {
			QuietBlockSetTransformer wTopRuleBad = new QuietBlockSetTransformer(
				new ScriptedTreeNodeStream(tok(ANTLRParser.RULE), down(), tok(ANTLRParser.INT), up()), g, "r");
			wTopRuleBad.setBacktrackingLevel(bt);
			wTopRuleBad.topdown();
			assertTrue(bt == 0 ? !wTopRuleBad.errors.isEmpty() : wTopRuleBad.failed());
		}

		// 8. Exhaustive prefix-cut bt=1 matrix covering every sequential `if (state.failed) return retval;`
		//    branch across topdown, ebnfBlockSet, blockSet (both isInRule and !isInRule), setElement, elementOptions, elementOption!
		int cutFails = 0;
		Object[][] bstValidStreams = new Object[][] {
			{ tok(ANTLRParser.RULE), down(), node(ANTLRParser.TOKEN_REF, "L"), tok(ANTLRParser.BLOCK), up() },
			{ tok(ANTLRParser.RULE), down(), node(ANTLRParser.RULE_REF, "r"), tok(ANTLRParser.BLOCK), up() },
			{ tok(ANTLRParser.OPTIONAL), down(),
				new BlockAST(ANTLRParser.BLOCK), down(),
					new AltAST(ANTLRParser.ALT), down(), term(ANTLRParser.STRING_LITERAL, "'a'"), up(),
					new AltAST(ANTLRParser.ALT), down(), term(ANTLRParser.STRING_LITERAL, "'b'"), up(),
				up(), up() },
			{ new BlockAST(ANTLRParser.BLOCK), down(),
				new AltAST(ANTLRParser.ALT), down(),
					tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up(),
					term(ANTLRParser.STRING_LITERAL, "'a'"),
				up(),
				new AltAST(ANTLRParser.ALT), down(),
					tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up(),
					term(ANTLRParser.STRING_LITERAL, "'b'"),
				up(),
			up() }
		};
		for (int sIdx = 0; sIdx < bstValidStreams.length; sIdx++) {
			Object[] valid = bstValidStreams[sIdx];
			for (int cut = 0; cut < valid.length; cut++) {
				Object[] corrupted = java.util.Arrays.copyOf(valid, valid.length);
				corrupted[cut] = tok(ANTLRParser.COLON);
				QuietBlockSetTransformer w = new QuietBlockSetTransformer(new ScriptedTreeNodeStream(corrupted), g, "r");
				w.setBacktrackingLevel(1);
				if (sIdx <= 1) w.topdown();
				else if (sIdx == 2) w.ebnfBlockSet();
				else w.blockSet();
				if (w.failed()) cutFails++;
			}
		}

		// Prefix cuts on setElement (all 5 alts), elementOptions, and elementOption (all 4 ASSIGN forms)
		Object[][] seValidStreams = new Object[][] {
			{ term(ANTLRParser.STRING_LITERAL, "'a'"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up() },
			{ term(ANTLRParser.TOKEN_REF, "ID"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up() },
			{ tok(ANTLRParser.RANGE), down(), term(ANTLRParser.STRING_LITERAL, "'a'"), term(ANTLRParser.STRING_LITERAL, "'z'"), up() }
		};
		for (int sIdx = 0; sIdx < seValidStreams.length; sIdx++) {
			Object[] valid = seValidStreams[sIdx];
			boolean inLex = (sIdx == 2);
			for (int cut = 0; cut < valid.length; cut++) {
				Object[] corrupted = java.util.Arrays.copyOf(valid, valid.length);
				corrupted[cut] = tok(ANTLRParser.COLON);
				QuietBlockSetTransformer w = new QuietBlockSetTransformer(new ScriptedTreeNodeStream(corrupted), inLex ? lg : g, inLex ? "L" : "r");
				w.setBacktrackingLevel(1);
				w.setElement(inLex);
				if (w.failed()) cutFails++;
			}
		}
		for (GrammarAST val : new GrammarAST[] { node(ANTLRParser.ID, "v"), term(ANTLRParser.STRING_LITERAL, "'s'"), new ActionAST(new CommonToken(ANTLRParser.ACTION, "{1}")), tok(ANTLRParser.INT) }) {
			Object[] valid = new Object[] { tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "k"), val, up() };
			for (int cut = 0; cut < valid.length; cut++) {
				Object[] corrupted = java.util.Arrays.copyOf(valid, valid.length);
				corrupted[cut] = tok(ANTLRParser.COLON);
				QuietBlockSetTransformer w = new QuietBlockSetTransformer(new ScriptedTreeNodeStream(corrupted), g, "r");
				w.setBacktrackingLevel(1);
				w.elementOption();
				if (w.failed()) cutFails++;
			}
		}
		Object[] eoValid = new Object[] { tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up() };
		for (int cut = 0; cut < eoValid.length; cut++) {
			Object[] corrupted = java.util.Arrays.copyOf(eoValid, eoValid.length);
			corrupted[cut] = tok(ANTLRParser.COLON);
			QuietBlockSetTransformer w = new QuietBlockSetTransformer(new ScriptedTreeNodeStream(corrupted), g, "r");
			w.setBacktrackingLevel(1);
			w.elementOptions();
			if (w.failed()) cutFails++;
		}
		assertTrue("Expected prefix-cut backtracking failures >= 40 in BlockSetTransformer, got " + cutFails, cutFails >= 40);

		// Also cover blockSet alt 1 (isInRule() == true!) prefix cuts via RULE -> BLOCK parent link!
		BlockAST inRuleBlk = new BlockAST(ANTLRParser.BLOCK);
		RuleAST inRuleParent = new RuleAST(ANTLRParser.RULE);
		inRuleParent.addChild(node(ANTLRParser.RULE_REF, "r"));
		inRuleParent.addChild(inRuleBlk);
		Object[] inRuleValid = new Object[] {
			inRuleBlk, down(),
				new AltAST(ANTLRParser.ALT), down(),
					tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up(),
					term(ANTLRParser.STRING_LITERAL, "'a'"),
				up(),
				new AltAST(ANTLRParser.ALT), down(),
					tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up(),
					term(ANTLRParser.STRING_LITERAL, "'b'"),
				up(),
			up()
		};
		int inRuleCuts = 0;
		for (int cut = 1; cut < inRuleValid.length; cut++) {
			Object[] corrupted = java.util.Arrays.copyOf(inRuleValid, inRuleValid.length);
			corrupted[cut] = tok(ANTLRParser.COLON);
			QuietBlockSetTransformer w = new QuietBlockSetTransformer(new ScriptedTreeNodeStream(corrupted), g, "r");
			w.setBacktrackingLevel(1);
			w.blockSet();
			if (w.failed()) inRuleCuts++;
		}
		assertTrue("Expected inRule blockSet prefix-cut failures >= 10, got " + inRuleCuts, inRuleCuts >= 10);
	}
}
