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
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.SourceGenTriggers;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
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
 * Iteration 3 final reachable-branch tests for the legacy ANTLR 3
 * {@link SourceGenTriggers} walker covering {@code ASSIGN} atom kinds,
 * {@code ^(DOT ID STRING_LITERAL)}, {@code blockSet} with {@code RULE_REF},
 * {@code block} with {@code PlusBlock}/{@code StarBlock} {@code ebnfRoot},
 * and {@code OPTIONS}/{@code TOKEN_REF} boundary lookahead tokens.
 */
public class TestCovIter3SourceGenTriggersFinal {

	@Test
	public void testSourceGenTriggersRemainingReachableBranches() throws Exception {
		Grammar g = buildProcessedGrammar(
			"grammar SgtFinal3;\n" +
			"s : x=A B 'lit' . (A | B) (A B | A C)+ (A B | A C)* sub ;\n" +
			"sub : A ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n");
		Rule sRule = g.getRule("s");
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(factory);
		factory.setController(ctrl);
		RuleFunction sRf = factory.rule(sRule);
		ctrl.currentRule.push(sRf);
		ctrl.setCurrentOuterMostAlt(sRule.alt[1]);
		ctrl.currentOuterMostAlternativeBlock = new CodeBlockForOuterMostAlt(factory, sRule.alt[1]);

		TerminalAST realA = (TerminalAST) sRule.ast.getFirstDescendantWithType(ANTLRParser.TOKEN_REF);
		TerminalAST realStr = (TerminalAST) sRule.ast.getFirstDescendantWithType(ANTLRParser.STRING_LITERAL);
		GrammarAST realWc = (GrammarAST) sRule.ast.getFirstDescendantWithType(ANTLRParser.WILDCARD);
		GrammarAST setRoot = (GrammarAST) sRule.ast.getFirstDescendantWithType(ANTLRParser.SET);
		GrammarAST rrNode = (GrammarAST) sRule.ast.getFirstDescendantWithType(ANTLRParser.RULE_REF);

		// 1. ASSIGN with NOT, RANGE, DOT, WILDCARD, SET, RULE_REF (L712 remaining branches!)
		GrammarAST assignParent = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		GrammarAST xId = new GrammarAST(new CommonToken(ANTLRParser.ID, "x"));
		assignParent.addChild(xId);

		QuietSourceGenTriggers trANot = scripted(ctrl, tok(ANTLRParser.ASSIGN), down(), xId, tok(ANTLRParser.NOT), down(), realA.dupNode(), up(), up());
		assertNotNull(trANot.labeledElement());
		assertTrue(trANot.errors.isEmpty());

		QuietSourceGenTriggers trARange = scripted(ctrl, tok(ANTLRParser.ASSIGN), down(), xId, tok(ANTLRParser.RANGE), down(), realStr.dupNode(), realStr.dupNode(), up(), up());
		assertEquals(null, trARange.labeledElement());
		assertTrue(trARange.errors.isEmpty());

		QuietSourceGenTriggers trADot = scripted(ctrl, tok(ANTLRParser.ASSIGN), down(), xId, tok(ANTLRParser.DOT), down(), tok(ANTLRParser.ID), realStr.dupNode(), up(), up());
		assertEquals(null, trADot.labeledElement());
		assertTrue(trADot.errors.isEmpty());

		QuietSourceGenTriggers trAWc = scripted(ctrl, tok(ANTLRParser.ASSIGN), down(), xId, realWc.dupNode(), up());
		assertNotNull(trAWc.labeledElement());
		assertTrue(trAWc.errors.isEmpty());

		QuietSourceGenTriggers trASet = scripted(ctrl, tok(ANTLRParser.ASSIGN), down(), xId, setRoot.dupNode(), down(), realA.dupNode(), up(), up());
		assertNotNull(trASet.labeledElement());
		assertTrue(trASet.errors.isEmpty());

		// 2. ^(DOT ID STRING_LITERAL) directly in atom() (L1143 remaining branch!)
		QuietSourceGenTriggers trDotStr = scripted(ctrl, tok(ANTLRParser.DOT), down(), tok(ANTLRParser.ID), realStr.dupNode(), up());
		assertEquals(null, trDotStr.atom(null, false));
		assertTrue(trDotStr.errors.isEmpty());

		// 3. blockSet containing RULE_REF (L1066 remaining branch!)
		QuietSourceGenTriggers trSetRr = scripted(ctrl, setRoot.dupNode(), down(), rrNode.dupNode(), up());
		assertNotNull(trSetRr.blockSet(null, false));
		assertTrue(trSetRr.errors.isEmpty());

		// 4. ^(BLOCK ^(OPTIONS ...)) with EOF terminating options loop (L233 & L236!)
		QuietSourceGenTriggers trOptEof = scripted(ctrl,
			new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK")), down(),
			tok(ANTLRParser.OPTIONS), down(), tok(ANTLRParser.ID), eof());
		trOptEof.block(null, null);
		assertFalse("Unexpected EOF inside OPTIONS must record recognition error", trOptEof.errors.isEmpty());

		// 5. ^(TOKEN_REF ARG_ACTION DOWN) (L1512) and ^(TOKEN_REF WILDCARD) (L1531)
		QuietSourceGenTriggers trTokArgDown = scripted(ctrl, realA.dupNode(), down(), tok(ANTLRParser.ARG_ACTION), down(), up(), up());
		trTokArgDown.terminal(null);
		assertFalse("Unexpected DOWN after ARG_ACTION must record error", trTokArgDown.errors.isEmpty());

		QuietSourceGenTriggers trTokWc = scripted(ctrl, realA.dupNode(), down(), tok(ANTLRParser.WILDCARD), up());
		assertNotNull(trTokWc.terminal(null));
		assertTrue(trTokWc.errors.isEmpty());

		// 6. Full walk of rule 's' containing BOTH non-LL1 + (PlusBlock) and * (StarBlock) via SourceGenTriggers (L303!)
		GrammarAST ruleBlk = (GrammarAST) sRule.ast.getFirstChildWithType(ANTLRParser.BLOCK);
		QuietSourceGenTriggers trFull = new QuietSourceGenTriggers(
			new CommonTreeNodeStream(new GrammarASTAdaptor(), ruleBlk), ctrl);
		assertNotNull(trFull.block(null, null));
		assertTrue("Walking rule with non-LL1 + and * subrules must set walker.hasLookaheadBlock", trFull.hasLookaheadBlock);
		assertTrue(trFull.errors.isEmpty());
	}

	private static QuietSourceGenTriggers scripted(OutputModelController ctrl, Object... nodes) {
		return new QuietSourceGenTriggers(new ScriptedTreeNodeStream(nodes), ctrl);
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
