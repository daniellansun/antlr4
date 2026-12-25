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
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.SourceGenTriggers;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 2 targeted lookahead-error, early-exit, and follow-set recovery
 * tests for the legacy ANTLR 3 {@link SourceGenTriggers} tree walker, using
 * deterministic scripted tree-node streams with quiet error capture.
 */
public class TestCovIter2SourceGenTriggersRecovery {

	@Test
	public void testScriptedTreeStreamLookaheadAndEarlyExitRecoveryPaths() throws Exception {
		Grammar g = buildProcessedGrammar("grammar SgtRec2; s : A ; A : 'a' ;");
		Rule sRule = g.getRule("s");
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(factory);
		factory.setController(ctrl);
		ctrl.currentRule.push(factory.rule(sRule));
		ctrl.setCurrentOuterMostAlt(sRule.alt[1]);

		// 1. block: ^(BLOCK ^(OPTIONS) ...) with empty OPTIONS body (DOWN immediately followed by UP -> EarlyExitException 1 at L250-251)
		assertRecovery(scripted(ctrl, blk(), down(), tok(ANTLRParser.OPTIONS), down(), up(), up()),
			tr -> tr.block(null, null));

		// 2. alt: ^(ALT ^(ELEMENT_OPTIONS ID) INT) enters alt7=1 and exits element+ loop with cnt5 == 0 -> EarlyExitException 5 at L445-446
		assertRecovery(scripted(ctrl, alt(sRule), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), tok(ANTLRParser.ID), up(), tok(ANTLRParser.INT), up()),
			tr -> tr.alt(false));
		assertRecovery(scripted(ctrl, alt(sRule), down(), tok(ANTLRParser.INT), up()),
			tr -> tr.alt(false));

		// 3. element: ACTION followed by invalid sibling INT (L556-564) and SEMPRED followed by invalid sibling INT (L580-588)
		assertRecovery(scripted(ctrl, act("{}"), tok(ANTLRParser.INT)),
			tr -> tr.element());
		assertRecovery(scripted(ctrl, pred("{true}?"), tok(ANTLRParser.INT)),
			tr -> tr.element());

		// 4. labeledElement:
		//    - ASSIGN not followed by DOWN (L752-760)
		//    - ASSIGN DOWN non-ID (L736-746)
		//    - PLUS_ASSIGN not followed by DOWN (L810-818)
		//    - PLUS_ASSIGN DOWN non-ID (L794-804)
		assertRecovery(scripted(ctrl, tok(ANTLRParser.ASSIGN), tok(ANTLRParser.INT)),
			tr -> tr.labeledElement());
		assertRecovery(scripted(ctrl, tok(ANTLRParser.ASSIGN), down(), tok(ANTLRParser.INT), up()),
			tr -> tr.labeledElement());
		assertRecovery(scripted(ctrl, tok(ANTLRParser.PLUS_ASSIGN), tok(ANTLRParser.INT)),
			tr -> tr.labeledElement());
		assertRecovery(scripted(ctrl, tok(ANTLRParser.PLUS_ASSIGN), down(), tok(ANTLRParser.INT), up()),
			tr -> tr.labeledElement());

		// 5. blockSet: ^(SET INT) -> EarlyExitException 12 at L1083-1084
		assertRecovery(scripted(ctrl, tok(ANTLRParser.SET), down(), tok(ANTLRParser.INT), up()),
			tr -> tr.blockSet(null, false));

		// 6. atom:
		//    - DOT not followed by DOWN (L1183-1191)
		//    - DOT DOWN non-ID (L1167-1177)
		//    - WILDCARD followed by invalid sibling INT (L1207-1215)
		assertRecovery(scripted(ctrl, tok(ANTLRParser.DOT), tok(ANTLRParser.INT)),
			tr -> tr.atom(null, false));
		assertRecovery(scripted(ctrl, tok(ANTLRParser.DOT), down(), tok(ANTLRParser.INT), up()),
			tr -> tr.atom(null, false));
		assertRecovery(scripted(ctrl, tok(ANTLRParser.WILDCARD), tok(ANTLRParser.INT)),
			tr -> tr.atom(null, false));

		// 7. terminal:
		//    - STRING_LITERAL followed by invalid sibling INT (L1491-1499)
		//    - TOKEN_REF DOWN ARG_ACTION UP -> alt16=4 (L1512-1513) — valid!
		//    - TOKEN_REF DOWN ARG_ACTION EOF -> NoViableAltException (L1517-1526)
		//    - TOKEN_REF DOWN EOF -> NoViableAltException (L1536-1545)
		//    - TOKEN_REF followed by invalid sibling INT -> NoViableAltException
		assertRecovery(scripted(ctrl, term(ANTLRParser.STRING_LITERAL, "'a'"), tok(ANTLRParser.INT)),
			tr -> tr.terminal(null));

		TerminalAST realA = (TerminalAST) sRule.ast.getFirstDescendantWithType(ANTLRParser.TOKEN_REF);
		QuietSourceGenTriggers trTokArgOnly = scripted(ctrl, realA.dupNode(), down(), tok(ANTLRParser.ARG_ACTION), up());
		assertNotNull(trTokArgOnly.terminal(null));
		assertTrue("Expected zero errors for ^(TOKEN_REF ARG_ACTION) alt16=4", trTokArgOnly.errors.isEmpty());

		assertRecovery(scripted(ctrl, realA.dupNode(), down(), tok(ANTLRParser.ARG_ACTION), eof()),
			tr -> tr.terminal(null));
		assertRecovery(scripted(ctrl, realA.dupNode(), down(), eof()),
			tr -> tr.terminal(null));
		assertRecovery(scripted(ctrl, realA.dupNode(), tok(ANTLRParser.INT)),
			tr -> tr.terminal(null));

		// 8. elementOptions: ^(ELEMENT_OPTIONS INT) -> EarlyExitException 17 at L1671-1672
		assertRecovery(scripted(ctrl, tok(ANTLRParser.ELEMENT_OPTIONS), down(), tok(ANTLRParser.INT), up()),
			tr -> tr.elementOptions());

		// 9. elementOption:
		//    - ASSIGN not followed by DOWN (L1762-1770)
		//    - ASSIGN DOWN non-ID (L1746-1756)
		assertRecovery(scripted(ctrl, tok(ANTLRParser.ASSIGN), tok(ANTLRParser.INT)),
			tr -> tr.elementOption());
		assertRecovery(scripted(ctrl, tok(ANTLRParser.ASSIGN), down(), tok(ANTLRParser.INT), up()),
			tr -> tr.elementOption());
	}

	@Test
	public void testIsInRuleBlockParentChainsAndFollowSetBranchMatrix() throws Exception {
		Grammar g = buildProcessedGrammar(
			"grammar SgtFollow;\n" +
			"s : xs+=A B 'x' . ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		Rule sRule = g.getRule("s");
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(factory);
		factory.setController(ctrl);
		ctrl.currentRule.push(factory.rule(sRule));
		ctrl.setCurrentOuterMostAlt(sRule.alt[1]);
		ctrl.currentOuterMostAlternativeBlock = new CodeBlockForOuterMostAlt(factory, sRule.alt[1]);

		// 1. isInRuleBlock() parent-chain matrix (SourceGenTriggers.java:167):
		//    (a) parent is BLOCK, grandparent is null -> outerMost == false
		BlockAST orphanBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST altInOrphanBlk = alt(sRule);
		altInOrphanBlk.addChild(new GrammarAST(new CommonToken(ANTLRParser.EPSILON, "EPSILON")));
		orphanBlk.addChild(altInOrphanBlk);
		QuietSourceGenTriggers trOrphanGp = new QuietSourceGenTriggers(
			new CommonTreeNodeStream(new GrammarASTAdaptor(), altInOrphanBlk), ctrl);
		assertFalse(trOrphanGp.alternative().altCodeBlock instanceof CodeBlockForOuterMostAlt);
		assertTrue(trOrphanGp.errors.isEmpty());

		//    (b) parent is NOT BLOCK (e.g. OPTIONAL) -> outerMost == false
		GrammarAST optParent = new GrammarAST(new CommonToken(ANTLRParser.OPTIONAL, "?"));
		AltAST altInOpt = alt(sRule);
		altInOpt.addChild(new GrammarAST(new CommonToken(ANTLRParser.EPSILON, "EPSILON")));
		optParent.addChild(altInOpt);
		QuietSourceGenTriggers trNonBlkParent = new QuietSourceGenTriggers(
			new CommonTreeNodeStream(new GrammarASTAdaptor(), altInOpt), ctrl);
		assertFalse(trNonBlkParent.alternative().altCodeBlock instanceof CodeBlockForOuterMostAlt);
		assertTrue(trNonBlkParent.errors.isEmpty());

		// 2. Exercise follow-set sibling tokens after ACTION, SEMPRED, WILDCARD, STRING_LITERAL, and TOKEN_REF
		//    to cover LA(2) follow-set disjunction branches in element/atom/terminal cleanly.
		TerminalAST realA = (TerminalAST) sRule.ast.getFirstDescendantWithType(ANTLRParser.TOKEN_REF);
		TerminalAST realStr = (TerminalAST) sRule.ast.getFirstDescendantWithType(ANTLRParser.STRING_LITERAL);
		GrammarAST realWc = (GrammarAST) sRule.ast.getFirstDescendantWithType(ANTLRParser.WILDCARD);
		ActionAST realPred = (ActionAST) buildProcessedGrammar("grammar SgtP; s : {true}? A ; A : 'a' ;")
			.getRule("s").ast.getFirstDescendantWithType(ANTLRParser.SEMPRED);

		int[] followTokens = new int[]{
			Token.UP, ANTLRParser.ACTION, ANTLRParser.ASSIGN, ANTLRParser.DOT, ANTLRParser.NOT,
			ANTLRParser.PLUS_ASSIGN, ANTLRParser.RANGE, ANTLRParser.RULE_REF, ANTLRParser.SEMPRED,
			ANTLRParser.STRING_LITERAL, ANTLRParser.TOKEN_REF, ANTLRParser.BLOCK, ANTLRParser.CLOSURE,
			ANTLRParser.OPTIONAL, ANTLRParser.POSITIVE_CLOSURE, ANTLRParser.SET, ANTLRParser.WILDCARD
		};
		for (int ft : followTokens) {
			QuietSourceGenTriggers trAct = scripted(ctrl, act("{ int x = 1; }"), tok(ft));
			assertNotNull(trAct.element());
			assertTrue("Unexpected error for ACTION followed by " + ft, trAct.errors.isEmpty());

			QuietSourceGenTriggers trPred = scripted(ctrl, realPred.dupNode(), tok(ft));
			assertNotNull(trPred.element());
			assertTrue("Unexpected error for SEMPRED followed by " + ft, trPred.errors.isEmpty());

			QuietSourceGenTriggers trWc = scripted(ctrl, realWc.dupNode(), tok(ft));
			assertNotNull(trWc.atom(null, false));
			assertTrue("Unexpected error for WILDCARD followed by " + ft, trWc.errors.isEmpty());

			QuietSourceGenTriggers trStr = scripted(ctrl, realStr.dupNode(), tok(ft));
			assertNotNull(trStr.terminal(null));
			assertTrue("Unexpected error for STRING_LITERAL followed by " + ft, trStr.errors.isEmpty());

			QuietSourceGenTriggers trTok = scripted(ctrl, realA.dupNode(), tok(ft));
			assertNotNull(trTok.terminal(null));
			assertTrue("Unexpected error for TOKEN_REF followed by " + ft, trTok.errors.isEmpty());
		}

		// 3. Test non-TOKEN_REF/non-STRING_LITERAL first child of ^(TOKEN_REF <child>) for alt16=4 (L1531)
		QuietSourceGenTriggers trTokActionChild = scripted(ctrl, realA.dupNode(), down(), tok(ANTLRParser.ACTION), up());
		assertNotNull(trTokActionChild.terminal(null));
		assertTrue(trTokActionChild.errors.isEmpty());
		QuietSourceGenTriggers trTokIdChild = scripted(ctrl, realA.dupNode(), down(), tok(ANTLRParser.ID), up());
		assertNotNull(trTokIdChild.terminal(null));
		assertTrue(trTokIdChild.errors.isEmpty());

		// 4. Test blockSet with multiple atom kinds (L1066) and PLUS_ASSIGN with multiple atom kinds (L770)
		GrammarAST setRoot = (GrammarAST) buildProcessedGrammar("grammar SgtSet; s : (A | B) ; A:'a'; B:'b';")
			.getRule("s").ast.getFirstDescendantWithType(ANTLRParser.SET);
		QuietSourceGenTriggers trSetMulti = scripted(ctrl,
			setRoot.dupNode(), down(),
				tok(ANTLRParser.NOT), down(), realA.dupNode(), up(),
				tok(ANTLRParser.RANGE), down(), realStr.dupNode(), realStr.dupNode(), up(),
				tok(ANTLRParser.DOT), down(), tok(ANTLRParser.ID), realA.dupNode(), up(),
				realWc.dupNode(),
				realStr.dupNode(),
				realA.dupNode(),
				setRoot.dupNode(), down(), realA.dupNode(), up(),
			up());
		assertNotNull(trSetMulti.blockSet(null, false));
		assertTrue(trSetMulti.errors.isEmpty());

		// PLUS_ASSIGN with NOT, RANGE, DOT, WILDCARD, SET (L770)
		GrammarAST plusParent = new GrammarAST(new CommonToken(ANTLRParser.PLUS_ASSIGN, "+="));
		GrammarAST xsId = new GrammarAST(new CommonToken(ANTLRParser.ID, "xs"));
		plusParent.addChild(xsId);
		QuietSourceGenTriggers trPaNot = scripted(ctrl, tok(ANTLRParser.PLUS_ASSIGN), down(), xsId, tok(ANTLRParser.NOT), down(), realA.dupNode(), up(), up());
		assertNotNull(trPaNot.labeledElement());
		assertTrue(trPaNot.errors.isEmpty());
		QuietSourceGenTriggers trPaRange = scripted(ctrl, tok(ANTLRParser.PLUS_ASSIGN), down(), xsId, tok(ANTLRParser.RANGE), down(), realStr.dupNode(), realStr.dupNode(), up(), up());
		assertEquals(null, trPaRange.labeledElement());
		assertTrue(trPaRange.errors.isEmpty());
		QuietSourceGenTriggers trPaDot = scripted(ctrl, tok(ANTLRParser.PLUS_ASSIGN), down(), xsId, tok(ANTLRParser.DOT), down(), tok(ANTLRParser.ID), realA.dupNode(), up(), up());
		assertEquals(null, trPaDot.labeledElement());
		assertTrue(trPaDot.errors.isEmpty());
		QuietSourceGenTriggers trPaWc = scripted(ctrl, tok(ANTLRParser.PLUS_ASSIGN), down(), xsId, realWc.dupNode(), up());
		assertNotNull(trPaWc.labeledElement());
		assertTrue(trPaWc.errors.isEmpty());
		QuietSourceGenTriggers trPaSet = scripted(ctrl, tok(ANTLRParser.PLUS_ASSIGN), down(), xsId, setRoot.dupNode(), down(), realA.dupNode(), up(), up());
		assertNotNull(trPaSet.labeledElement());
		assertTrue(trPaSet.errors.isEmpty());
	}

	private interface TriggerCall {
		void call(QuietSourceGenTriggers tr) throws RecognitionException;
	}

	private static void assertRecovery(QuietSourceGenTriggers tr, TriggerCall call) throws Exception {
		call.call(tr);
		assertFalse("Expected recognition error to be recorded during recovery", tr.errors.isEmpty());
	}

	private static QuietSourceGenTriggers scripted(OutputModelController ctrl, Object... nodes) {
		return new QuietSourceGenTriggers(new ScriptedTreeNodeStream(nodes), ctrl);
	}

	private static BlockAST blk() {
		return new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
	}

	private static AltAST alt(Rule r) {
		AltAST a = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		a.alt = r.alt[1];
		return a;
	}

	private static ActionAST act(String text) {
		return new ActionAST(new CommonToken(ANTLRParser.ACTION, text));
	}

	private static ActionAST pred(String text) {
		return new ActionAST(new CommonToken(ANTLRParser.SEMPRED, text));
	}

	private static TerminalAST term(int type, String text) {
		return new TerminalAST(new CommonToken(type, text));
	}

	private static GrammarAST tok(int type) {
		return new GrammarAST(new CommonToken(type, "T" + type));
	}

	private static GrammarAST down() {
		return new GrammarAST(new CommonToken(Token.DOWN, "DOWN"));
	}

	private static GrammarAST up() {
		return new GrammarAST(new CommonToken(Token.UP, "UP"));
	}

	private static GrammarAST eof() {
		return new GrammarAST(new CommonToken(Token.EOF, "EOF"));
	}

	private static Grammar buildProcessedGrammar(String grammarText) throws Exception {
		Tool tool = new Tool();
		Grammar g = tool.createGrammar(tool.parseGrammarFromString(grammarText));
		g.fileName = g.name + ".g4";
		tool.process(g, false);
		assertEquals("Unexpected grammar errors for " + g.name, 0, tool.getNumErrors());
		return g;
	}

	/** Scripted {@link CommonTreeNodeStream} serving an exact flat sequence of AST/navigation nodes. */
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
				if (isEOF(next)) {
					return eof;
				}
				return next;
			}
			return eof;
		}
	}

	/** Subclass capturing ANTLR 3 recognition errors without printing to stderr. */
	private static final class QuietSourceGenTriggers extends SourceGenTriggers {
		final List<String> errors = new ArrayList<String>();

		QuietSourceGenTriggers(TreeNodeStream input, OutputModelController controller) {
			super(input, controller);
		}

		@Override
		public void emitErrorMessage(String msg) {
			errors.add(msg);
		}
	}
}
