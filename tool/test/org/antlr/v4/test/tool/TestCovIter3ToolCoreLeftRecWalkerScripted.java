/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.runtime.tree.TreeNodeStream;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.LeftRecursiveRuleWalker;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Scripted {@link CommonTreeNodeStream} tests driving {@link LeftRecursiveRuleWalker}
 * across all early-exit, lookahead recovery, follow-set disjunction, and
 * prefix-truncated {@code state.failed} backtracking branches with quiet error
 * capture.
 */
public class TestCovIter3ToolCoreLeftRecWalkerScripted {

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

	private static final class QuietWalker extends LeftRecursiveRuleWalker {
		final List<String> errors = new ArrayList<String>();

		QuietWalker(TreeNodeStream input, String ruleName) throws RecognitionException {
			super(new ScriptedTreeNodeStream(
				new RuleAST(ANTLRParser.RULE), down(), rref(ruleName),
				new BlockAST(ANTLRParser.BLOCK), down(),
					new AltAST(ANTLRParser.ALT), down(), tref("ID"), up(),
				up(), up()));
			rec_rule();
			setTreeNodeStream(input);
			errors.clear();
		}

		@Override
		public void emitErrorMessage(String msg) {
			errors.add(msg);
		}
	}

	private interface WalkerCall {
		void call(QuietWalker w) throws RecognitionException;
	}

	private static GrammarAST tok(int type) {
		return new GrammarAST(new CommonToken(type, "T" + type));
	}

	private static GrammarAST node(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	private static GrammarAST down() {
		return new GrammarAST(new CommonToken(Token.DOWN, "DOWN"));
	}

	private static GrammarAST up() {
		return new GrammarAST(new CommonToken(Token.UP, "UP"));
	}

	private static ActionAST act() {
		return new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}"));
	}

	private static PredAST pred() {
		return new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{t}?"));
	}

	private static TerminalAST str(String s) {
		return new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, s));
	}

	private static TerminalAST tref(String s) {
		return new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, s));
	}

	private static RuleRefAST rref(String s) {
		return new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, s));
	}

	private static void assertRecoveryBothBt(WalkerCall call, Object... nodes) throws Exception {
		QuietWalker w0 = new QuietWalker(new ScriptedTreeNodeStream(nodes), "e");
		try {
			call.call(w0);
			fail("Expected RecognitionException at bt=0");
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}

		QuietWalker w1 = new QuietWalker(new ScriptedTreeNodeStream(nodes), "e");
		w1.setBacktrackingLevel(1);
		call.call(w1);
		assertTrue("Expected state.failed=true at bt=1", w1.failed());
	}

	/**
	 * Corrupts every single position {@code cut} of a valid scripted token stream
	 * with {@code COLON} at {@code backtracking = 1}, hitting every sequential
	 * {@code if (state.failed) return;} guard in that ANTLR 3 walker rule.
	 */
	private static int sweepPrefixCutsAtBt1(WalkerCall call, Object... validStream) throws Exception {
		int failedCount = 0;
		for (int cut = 0; cut < validStream.length; cut++) {
			Object[] corrupted = Arrays.copyOf(validStream, validStream.length);
			corrupted[cut] = tok(ANTLRParser.COLON);
			QuietWalker w = new QuietWalker(new ScriptedTreeNodeStream(corrupted), "e");
			w.setBacktrackingLevel(1);
			try {
				call.call(w);
				if (w.failed()) {
					failedCount++;
				}
			}
			catch (RecognitionException expected) {
				failedCount++;
			}
		}
		return failedCount;
	}

	@Test
	public void testLeftRecursiveRuleWalkerEarlyExitsLookaheadAndFollowMatrix() throws Exception {
		GrammarAST iTok = tok(ANTLRParser.INT);
		GrammarAST colon = tok(ANTLRParser.COLON);

		// 1. EarlyExitException at bt=0 & state.failed at bt=1:
		//    - prefix (L790-791): ^(ALT COLON UP) -> cnt14 == 0
		assertRecoveryBothBt(w -> w.prefix(), new AltAST(ANTLRParser.ALT), down(), colon, up());
		//    - suffix (L898-899): ^(ALT e COLON UP) -> cnt17 == 0
		assertRecoveryBothBt(w -> w.suffix(), new AltAST(ANTLRParser.ALT), down(), rref("e"), colon, up());
		//    - element SET (L1646-1647): ^(SET COLON UP) -> cnt24 == 0
		assertRecoveryBothBt(w -> w.element(), tok(ANTLRParser.SET), down(), colon, up());

		// 2. NoViableAltException at bt=0 & state.failed at bt=1:
		//    - elementOption (L1362-1388): ASSIGN DOWN non-ID UP & ASSIGN non-DOWN
		assertRecoveryBothBt(w -> w.elementOption(), tok(ANTLRParser.ASSIGN), down(), colon, up());
		assertRecoveryBothBt(w -> w.elementOption(), tok(ANTLRParser.ASSIGN), colon);
		//    - element (L1481-1490): ASSIGN non-DOWN, PLUS_ASSIGN non-DOWN
		assertRecoveryBothBt(w -> w.element(), tok(ANTLRParser.ASSIGN), colon);
		assertRecoveryBothBt(w -> w.element(), tok(ANTLRParser.PLUS_ASSIGN), colon);
		//    - setElement (L1857-1866): STRING_LITERAL/TOKEN_REF followed by INT
		assertRecoveryBothBt(w -> w.setElement(), str("'a'"), iTok);
		assertRecoveryBothBt(w -> w.setElement(), tref("ID"), iTok);

		// 3. Follow-set disjunction matrix sweeping ALL valid follow tokens across:
		//    - atom (TOKEN_REF, STRING_LITERAL, RULE_REF, WILDCARD)
		//    - epsilonElement (ACTION, SEMPRED)
		//    - token (TOKEN_REF, STRING_LITERAL)
		//    - setElement (TOKEN_REF, STRING_LITERAL)
		int[] followTokens = new int[] {
			Token.UP,
			ANTLRParser.ACTION, ANTLRParser.ASSIGN, ANTLRParser.DOT,
			ANTLRParser.NOT, ANTLRParser.PLUS_ASSIGN, ANTLRParser.RANGE, ANTLRParser.RULE_REF,
			ANTLRParser.SEMPRED, ANTLRParser.STRING_LITERAL, ANTLRParser.TOKEN_REF,
			ANTLRParser.BLOCK, ANTLRParser.CLOSURE, ANTLRParser.OPTIONAL,
			ANTLRParser.POSITIVE_CLOSURE, ANTLRParser.SET, ANTLRParser.WILDCARD
		};
		for (int ft : followTokens) {
			QuietWalker wAtomStr = new QuietWalker(new ScriptedTreeNodeStream(str("'a'"), tok(ft)), "e");
			wAtomStr.atom();
			assertTrue("atom str follow " + ft, wAtomStr.errors.isEmpty());

			QuietWalker wAtomTok = new QuietWalker(new ScriptedTreeNodeStream(tref("ID"), tok(ft)), "e");
			wAtomTok.atom();
			assertTrue("atom tok follow " + ft, wAtomTok.errors.isEmpty());

			QuietWalker wAtomRr = new QuietWalker(new ScriptedTreeNodeStream(rref("sub"), tok(ft)), "e");
			wAtomRr.atom();
			assertTrue("atom rref follow " + ft, wAtomRr.errors.isEmpty());

			QuietWalker wAtomWc = new QuietWalker(new ScriptedTreeNodeStream(tok(ANTLRParser.WILDCARD), tok(ft)), "e");
			wAtomWc.atom();
			assertTrue("atom wildcard follow " + ft, wAtomWc.errors.isEmpty());

			QuietWalker wEpsAct = new QuietWalker(new ScriptedTreeNodeStream(act(), tok(ft)), "e");
			wEpsAct.epsilonElement();
			assertTrue("epsilonElement ACTION follow " + ft, wEpsAct.errors.isEmpty());

			QuietWalker wEpsPred = new QuietWalker(new ScriptedTreeNodeStream(pred(), tok(ft)), "e");
			wEpsPred.epsilonElement();
			assertTrue("epsilonElement SEMPRED follow " + ft, wEpsPred.errors.isEmpty());
		}

		// token() accepts UP or DOWN after STRING_LITERAL / TOKEN_REF; INT triggers NoViableAltException
		QuietWalker wTokStrUp = new QuietWalker(new ScriptedTreeNodeStream(str("'a'"), up()), "e");
		assertNotNull(wTokStrUp.token());
		QuietWalker wTokRefUp = new QuietWalker(new ScriptedTreeNodeStream(tref("ID"), up()), "e");
		assertNotNull(wTokRefUp.token());
		assertRecoveryBothBt(w -> w.token(), str("'a'"), iTok);
		assertRecoveryBothBt(w -> w.token(), tref("ID"), iTok);

		for (int ft : new int[] { Token.UP, ANTLRParser.STRING_LITERAL, ANTLRParser.TOKEN_REF }) {
			QuietWalker wSeStr = new QuietWalker(new ScriptedTreeNodeStream(str("'a'"), tok(ft)), "e");
			wSeStr.setElement();
			assertTrue("setElement str follow " + ft, wSeStr.errors.isEmpty());

			QuietWalker wSeTok = new QuietWalker(new ScriptedTreeNodeStream(tref("ID"), tok(ft)), "e");
			wSeTok.setElement();
			assertTrue("setElement tref follow " + ft, wSeTok.errors.isEmpty());
		}
	}

	@Test
	public void testLeftRecursiveRuleWalkerExhaustivePrefixCutBacktrackingMatrix() throws Exception {
		// Sweep EVERY sequential `if (state.failed) return;` branch across all major LeftRecursiveRuleWalker rules!
		int totalFails = 0;

		// 1. rec_rule with modifier, RETURNS, LOCALS, OPTIONS, AT, ruleBlock, exceptionHandler, finallyClause
		totalFails += sweepPrefixCutsAtBt1(w -> w.rec_rule(),
			new RuleAST(ANTLRParser.RULE), down(),
				rref("e"),
				tok(ANTLRParser.PUBLIC),
				tok(ANTLRParser.RETURNS), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "int r")), up(),
				tok(ANTLRParser.LOCALS), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "int l")), up(),
				tok(ANTLRParser.OPTIONS), down(), tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "k"), tok(ANTLRParser.INT), up(), up(),
				tok(ANTLRParser.AT), down(), node(ANTLRParser.ID, "init"), act(), up(),
				new BlockAST(ANTLRParser.BLOCK), down(),
					new AltAST(ANTLRParser.ALT), down(), rref("e"), str("'+'"), rref("e"), up(),
					new AltAST(ANTLRParser.ALT), down(), tref("ID"), up(),
				up(),
				tok(ANTLRParser.CATCH), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "Ex e")), act(), up(),
				tok(ANTLRParser.FINALLY), down(), act(), up(),
			up());

		// 2. exceptionHandler & finallyClause individually
		totalFails += sweepPrefixCutsAtBt1(w -> w.exceptionHandler(),
			tok(ANTLRParser.CATCH), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "Ex e")), act(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.finallyClause(),
			tok(ANTLRParser.FINALLY), down(), act(), up());

		// 3. outerAlternative & binary (with elementOptions), prefix (with elementOptions), suffix (with elementOptions), nonLeftRecur
		totalFails += sweepPrefixCutsAtBt1(w -> w.binary(),
			new AltAST(ANTLRParser.ALT), down(),
				tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(),
				rref("e"), str("'+'"), rref("e"),
			up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.prefix(),
			new AltAST(ANTLRParser.ALT), down(),
				tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(),
				str("'-'"), rref("e"),
			up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.suffix(),
			new AltAST(ANTLRParser.ALT), down(),
				tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(),
				rref("e"), str("'++'"),
			up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.nonLeftRecur(),
			new AltAST(ANTLRParser.ALT), down(),
				tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(),
				tref("ID"),
			up());

		// 4. recurse (plain, labeled =, list-labeled +=)
		totalFails += sweepPrefixCutsAtBt1(w -> w.recurse(),
			tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "x"), rref("e"), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.recurse(),
			tok(ANTLRParser.PLUS_ASSIGN), down(), node(ANTLRParser.ID, "xs"), rref("e"), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.recurse(), rref("e"));

		// 5. token (plain & with elementOptions, both TOKEN_REF & STRING_LITERAL)
		totalFails += sweepPrefixCutsAtBt1(w -> w.token(),
			tref("ID"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.token(),
			str("'a'"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up());

		// 6. element (ASSIGN, PLUS_ASSIGN, NOT SET, NOT BLOCK, SET, RANGE, ebnf, atom)
		totalFails += sweepPrefixCutsAtBt1(w -> w.element(),
			tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "x"), tref("ID"), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.element(),
			tok(ANTLRParser.PLUS_ASSIGN), down(), node(ANTLRParser.ID, "xs"), tref("ID"), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.element(),
			tok(ANTLRParser.NOT), down(), tok(ANTLRParser.SET), down(), str("'a'"), up(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.element(),
			tok(ANTLRParser.NOT), down(), new BlockAST(ANTLRParser.BLOCK), down(),
				new AltAST(ANTLRParser.ALT), down(), str("'a'"), up(), up(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.element(),
			tok(ANTLRParser.SET), down(), str("'a'"), tref("ID"), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.element(),
			tok(ANTLRParser.RANGE), down(), str("'a'"), str("'z'"), up());

		// 7. ebnf (OPTIONAL, CLOSURE, POSITIVE_CLOSURE) & block (with OPTIONS, AT)
		for (int q : new int[] { ANTLRParser.OPTIONAL, ANTLRParser.CLOSURE, ANTLRParser.POSITIVE_CLOSURE }) {
			totalFails += sweepPrefixCutsAtBt1(w -> w.ebnf(),
				tok(q), down(), new BlockAST(ANTLRParser.BLOCK), down(),
					new AltAST(ANTLRParser.ALT), down(), str("'a'"), up(), up(), up());
		}
		totalFails += sweepPrefixCutsAtBt1(w -> w.block(),
			new BlockAST(ANTLRParser.BLOCK), down(),
				tok(ANTLRParser.OPTIONS), down(), tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "k"), tok(ANTLRParser.INT), up(), up(),
				tok(ANTLRParser.AT), down(), node(ANTLRParser.ID, "init"), act(), up(),
				new AltAST(ANTLRParser.ALT), down(), str("'a'"), up(),
			up());

		// 8. atom (RULE_REF with ARG & opts, DOT with RULE_REF & STRING_LITERAL & TOKEN_REF, WILDCARD with opts)
		totalFails += sweepPrefixCutsAtBt1(w -> w.atom(),
			rref("sub"), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")),
				tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.atom(),
			tok(ANTLRParser.DOT), down(), node(ANTLRParser.ID, "G"), rref("sub"), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.atom(),
			tok(ANTLRParser.DOT), down(), node(ANTLRParser.ID, "G"), str("'x'"), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.atom(),
			tok(ANTLRParser.WILDCARD), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up());

		// 9. elementOptions, elementOption (all 4 value kinds), epsilonElement (ACTION/SEMPRED with opts), setElement (with opts)
		totalFails += sweepPrefixCutsAtBt1(w -> w.elementOptions(),
			tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "f"), up());
		for (GrammarAST val : new GrammarAST[] { node(ANTLRParser.ID, "v"), str("'s'"), act(), tok(ANTLRParser.INT) }) {
			totalFails += sweepPrefixCutsAtBt1(w -> w.elementOption(),
				tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "k"), val, up());
		}
		totalFails += sweepPrefixCutsAtBt1(w -> w.epsilonElement(),
			act(), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.epsilonElement(),
			pred(), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.setElement(),
			str("'a'"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up());
		totalFails += sweepPrefixCutsAtBt1(w -> w.setElement(),
			tref("ID"), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(), up());

		// 10. alternative with elementOptions & EPSILON
		totalFails += sweepPrefixCutsAtBt1(w -> w.alternative(),
			new AltAST(ANTLRParser.ALT), down(),
				tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(),
				tok(ANTLRParser.EPSILON),
			up());

		assertTrue("Expected extensive prefix-cut backtracking failures >= 120, got " + totalFails, totalFails >= 120);

		// Valid full rec_rule run at bt=1 flips every `if (state.backtracking == 0)` false branch cleanly!
		QuietWalker wValidBt1 = new QuietWalker(new ScriptedTreeNodeStream(
			new RuleAST(ANTLRParser.RULE), down(),
				rref("e"),
				tok(ANTLRParser.PUBLIC),
				tok(ANTLRParser.RETURNS), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "int r")), up(),
				tok(ANTLRParser.LOCALS), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "int l")), up(),
				tok(ANTLRParser.OPTIONS), down(), node(ANTLRParser.ID, "k"), up(),
				tok(ANTLRParser.AT), down(), node(ANTLRParser.ID, "init"), act(), up(),
				new BlockAST(ANTLRParser.BLOCK), down(),
					new AltAST(ANTLRParser.ALT), down(), rref("e"), str("'+'"), rref("e"), up(),
					new AltAST(ANTLRParser.ALT), down(), str("'-'"), rref("e"), up(),
					new AltAST(ANTLRParser.ALT), down(), rref("e"), str("'++'"), up(),
					new AltAST(ANTLRParser.ALT), down(), tref("ID"), up(),
				up(),
				tok(ANTLRParser.CATCH), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "Ex e")), act(), up(),
				tok(ANTLRParser.FINALLY), down(), act(), up(),
			up()), "e");
		wValidBt1.setBacktrackingLevel(1);
		wValidBt1.rec_rule();
		assertFalse(wValidBt1.failed());
	}
}
