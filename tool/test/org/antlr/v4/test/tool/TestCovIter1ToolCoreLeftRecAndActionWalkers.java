/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ActionSplitter;
import org.antlr.v4.parse.ActionSplitterListener;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.LeftRecursiveRuleWalker;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Direct coverage tests for legacy ANTLR 3 {@link LeftRecursiveRuleWalker}
 * (both backtracking syntactic-predicate evaluation and normal execution across
 * every rule/element/option/set/atom form) and {@link ActionSplitter}.
 */
public class TestCovIter1ToolCoreLeftRecAndActionWalkers {

	private static final class RecordingLRWalker extends LeftRecursiveRuleWalker {
		final List<String> events = new ArrayList<String>();

		RecordingLRWalker(CommonTreeNodeStream nodes) {
			super(nodes);
		}

		@Override
		public void setAltAssoc(AltAST altTree, int alt) {
			super.setAltAssoc(altTree, alt);
			events.add("assoc:" + alt);
		}

		@Override
		public void binaryAlt(AltAST altTree, int alt) {
			super.binaryAlt(altTree, alt);
			events.add("binary:" + alt);
		}

		@Override
		public void prefixAlt(AltAST altTree, int alt) {
			super.prefixAlt(altTree, alt);
			events.add("prefix:" + alt);
		}

		@Override
		public void suffixAlt(AltAST altTree, int alt) {
			super.suffixAlt(altTree, alt);
			events.add("suffix:" + alt);
		}

		@Override
		public void otherAlt(AltAST altTree, int alt) {
			super.otherAlt(altTree, alt);
			events.add("other:" + alt);
		}

		@Override
		public void setReturnValues(GrammarAST t) {
			super.setReturnValues(t);
			events.add("returns:" + t.getText());
		}
	}

	private static final class RecordingSplitterListener implements ActionSplitterListener {
		final List<String> events = new ArrayList<String>();

		@Override
		public void qualifiedAttr(String expr, Token x, Token y) {
			events.add("q:" + x.getText() + "." + y.getText());
		}

		@Override
		public void setAttr(String expr, Token x, Token rhs) {
			events.add("set:" + x.getText() + "=" + rhs.getText());
		}

		@Override
		public void attr(String expr, Token x) {
			events.add("attr:" + x.getText());
		}

		@Override
		public void setNonLocalAttr(String expr, Token x, Token y, Token rhs) {
			events.add("setnl:" + x.getText() + "::" + y.getText() + "=" + rhs.getText());
		}

		@Override
		public void nonLocalAttr(String expr, Token x, Token y) {
			events.add("nl:" + x.getText() + "::" + y.getText());
		}

		@Override
		public void text(String text) {
			events.add("txt:" + text);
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

	private static GrammarAST allElemOpts() {
		GrammarAST eo = new GrammarAST(ANTLRParser.ELEMENT_OPTIONS);
		eo.addChild(node(ANTLRParser.ID, "flag"));
		GrammarAST a1 = node(ANTLRParser.ASSIGN, "=");
		a1.addChild(node(ANTLRParser.ID, "k1"));
		a1.addChild(node(ANTLRParser.ID, "v1"));
		eo.addChild(a1);
		GrammarAST a2 = node(ANTLRParser.ASSIGN, "=");
		a2.addChild(node(ANTLRParser.ID, "k2"));
		a2.addChild(term(ANTLRParser.STRING_LITERAL, "'s'"));
		eo.addChild(a2);
		GrammarAST a3 = node(ANTLRParser.ASSIGN, "=");
		a3.addChild(node(ANTLRParser.ID, "k3"));
		a3.addChild(act(ANTLRParser.ACTION, "{1}"));
		eo.addChild(a3);
		GrammarAST a4 = node(ANTLRParser.ASSIGN, "=");
		a4.addChild(node(ANTLRParser.ID, "k4"));
		a4.addChild(node(ANTLRParser.INT, "7"));
		eo.addChild(a4);
		return eo;
	}

	@Test
	public void testLeftRecursiveRuleWalkerAllRuleFormsAndBacktracking() throws Exception {
		Tool tool = new Tool();
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});

		// Rich left-recursive grammar exercising binary, prefix, suffix, and nonLeftRecur alts
		// containing every element/atom/set/ebnf/epsilonElement/elementOption form.
		String grammarText =
			"grammar RichLR;\n" +
			"expr returns [int v] locals [int tmp]\n" +
			"options { k = 1; }\n" +
			"@init { tmp = 0; }\n" +
			"    : <assoc=right> l=expr ('+' | '-') r=expr { tmp++; } { true }?<fail='m'>\n" +
			"    | <assoc=left> xs+=expr '*' xs+=expr { tmp--; }\n" +
			"    | '-'<flag, k=v, s='q', a={2}, i=3> ~('a' | 'b') ID<flag> 'lit'<k=1> .<flag> . sub[1]<flag> Imp.ID ('x' | 'y')? ('a')* ('b')+ ('c') expr { tmp = 1; }\n" +
			"    | expr '++'<flag> a=ID b+=NUM\n" +
			"    | ~ID ('a' | 'b')? ('c')* ('d')+ (ID | NUM) .<flag> . sub[1] Imp.ID { tmp = 2; } { true }?<fail='x'>\n" +
			"    | ID\n" +
			"    ;\n" +
			"catch [Exception e] { tmp = -1; }\n" +
			"finally { v = tmp; }\n" +
			"sub[int a] : ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"NUM : [0-9]+ ;\n";

		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		GrammarAST rules = (GrammarAST) root.getFirstChildWithType(ANTLRParser.RULES);
		RuleAST exprRule = (RuleAST) rules.getChild(0);

		GrammarASTAdaptor adaptor = new GrammarASTAdaptor();
		RecordingLRWalker walker = new RecordingLRWalker(new CommonTreeNodeStream(adaptor, exprRule));
		assertTrue(walker.rec_rule());
		assertEquals(6, walker.numAlts);
		assertTrue("events=" + walker.events, walker.events.contains("binary:1"));
		assertTrue("events=" + walker.events, walker.events.contains("binary:2"));
		assertTrue("events=" + walker.events, walker.events.contains("prefix:3"));
		assertTrue("events=" + walker.events, walker.events.contains("suffix:4"));
		assertTrue("events=" + walker.events, walker.events.contains("other:5"));
		assertTrue("events=" + walker.events, walker.events.contains("other:6"));
		assertTrue("events=" + walker.events, walker.events.contains("returns:int v"));
		assertNotNull(walker.getTokenNames());
		assertEquals("org/antlr/v4/parse/LeftRecursiveRuleWalker.g", walker.getGrammarFileName());

		// Crafted RuleAST hitting forms rarely produced by default ANTLRParser:
		// ruleModifier (PUBLIC/PRIVATE/PROTECTED), ^(SET setElement+ with all 4 forms),
		// ^(RANGE atom atom), ^(BLOCK ACTION alternative+), EPSILON in epsilonElement,
		// bare RULE_REF in element, and non-matching outer alternatives.
		for (int modType : new int[] { ANTLRParser.PUBLIC, ANTLRParser.PRIVATE, ANTLRParser.PROTECTED }) {
			RuleAST crafted = new RuleAST(ANTLRParser.RULE);
			crafted.addChild(node(ANTLRParser.RULE_REF, "e"));
			crafted.addChild(node(modType, ANTLRParser.tokenNames[modType]));
			BlockAST rb = new BlockAST(ANTLRParser.BLOCK);

			// Alt 1: prefix containing SET(4 forms), RANGE, BLOCK(ACTION + alt), EPSILON, bare RULE_REF, DOT, WILDCARD+opts, recurse + epsilonElements
			AltAST alt1 = new AltAST(ANTLRParser.ALT);
			alt1.addChild(allElemOpts());
			GrammarAST setNode = node(ANTLRParser.SET, "SET");
			TerminalAST sOpt = term(ANTLRParser.STRING_LITERAL, "'a'");
			sOpt.addChild(allElemOpts());
			TerminalAST tOpt = term(ANTLRParser.TOKEN_REF, "ID");
			tOpt.addChild(allElemOpts());
			setNode.addChild(sOpt);
			setNode.addChild(tOpt);
			setNode.addChild(term(ANTLRParser.STRING_LITERAL, "'b'"));
			setNode.addChild(term(ANTLRParser.TOKEN_REF, "NUM"));
			alt1.addChild(setNode);

			GrammarAST rng = node(ANTLRParser.RANGE, "..");
			rng.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
			rng.addChild(term(ANTLRParser.STRING_LITERAL, "'z'"));
			alt1.addChild(rng);

			BlockAST blkWithAct = new BlockAST(ANTLRParser.BLOCK);
			blkWithAct.addChild(act(ANTLRParser.ACTION, "{int k;}"));
			AltAST subAlt = new AltAST(ANTLRParser.ALT);
			subAlt.addChild(allElemOpts());
			subAlt.addChild(node(ANTLRParser.EPSILON, "EPSILON"));
			blkWithAct.addChild(subAlt);
			alt1.addChild(blkWithAct);

			RuleRefAST rrWithArgOpt = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "other"));
			rrWithArgOpt.addChild(act(ANTLRParser.ARG_ACTION, "[1]"));
			rrWithArgOpt.addChild(allElemOpts());
			alt1.addChild(rrWithArgOpt);

			// Trailing recurse + all 5 epsilonElement forms
			alt1.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "e")));
			alt1.addChild(act(ANTLRParser.ACTION, "{}"));
			alt1.addChild(pred("{true}?"));
			alt1.addChild(node(ANTLRParser.EPSILON, "EPSILON"));
			ActionAST actOpt = act(ANTLRParser.ACTION, "{}");
			actOpt.addChild(allElemOpts());
			alt1.addChild(actOpt);
			PredAST predOpt = pred("{true}?");
			predOpt.addChild(allElemOpts());
			alt1.addChild(predOpt);
			rb.addChild(alt1);

			// Alt 2: nonLeftRecur with same rich elements so binary/prefix/suffix synpreds fail on them
			AltAST alt2 = (AltAST) alt1.dupTree();
			// Replace recurse 'e' with non-recursive token 'ID'
			alt2.setChild(5, term(ANTLRParser.TOKEN_REF, "ID"));
			rb.addChild(alt2);

			crafted.addChild(rb);
			RecordingLRWalker w2 = new RecordingLRWalker(new CommonTreeNodeStream(adaptor, crafted));
			assertFalse(w2.rec_rule());
			assertTrue(w2.events.contains("prefix:1"));
			assertTrue(w2.events.contains("other:2"));
		}

		// Direct token() rule covering all 6 alternatives: ASSIGN, PLUS_ASSIGN, STRING_LITERAL, STRING_LITERAL+opts, TOKEN_REF+opts, TOKEN_REF
		GrammarAST assignTok = node(ANTLRParser.ASSIGN, "=");
		assignTok.addChild(node(ANTLRParser.ID, "a"));
		TerminalAST sWithOpt = term(ANTLRParser.STRING_LITERAL, "'x'");
		sWithOpt.addChild(allElemOpts());
		assignTok.addChild(sWithOpt);

		GrammarAST plusAssignTok = node(ANTLRParser.PLUS_ASSIGN, "+=");
		plusAssignTok.addChild(node(ANTLRParser.ID, "b"));
		TerminalAST tWithOpt = term(ANTLRParser.TOKEN_REF, "ID");
		tWithOpt.addChild(allElemOpts());
		plusAssignTok.addChild(tWithOpt);

		GrammarAST assignBareStr = node(ANTLRParser.ASSIGN, "=");
		assignBareStr.addChild(node(ANTLRParser.ID, "c"));
		assignBareStr.addChild(term(ANTLRParser.STRING_LITERAL, "'y'"));

		GrammarAST plusBareTok = node(ANTLRParser.PLUS_ASSIGN, "+=");
		plusBareTok.addChild(node(ANTLRParser.ID, "d"));
		plusBareTok.addChild(term(ANTLRParser.TOKEN_REF, "NUM"));

		GrammarAST[] tokenTrees = new GrammarAST[] {
			assignTok,
			plusAssignTok,
			assignBareStr,
			plusBareTok
		};
		for (GrammarAST tt : tokenTrees) {
			LeftRecursiveRuleWalker tw = new LeftRecursiveRuleWalker(new CommonTreeNodeStream(adaptor, tt));
			GrammarAST res = tw.token();
			assertNotNull(res);
		}
	}

	@Test
	public void testActionSplitterAllRulesEdgeCasesAndBacktracking() throws Exception {
		String[] inputs = new String[] {
			// Comments (block with star/non-star, line with \n and \r\n)
			"/* a * b / c ** */ // line1\n// line2\r\n",
			// SET_NONLOCAL_ATTR with and without WS (tab, space, cr, lf)
			"$Scope::x = 1 + 2; $Scope::y\t\r\n=foo(); $Scope::z=bar;",
			// NONLOCAL_ATTR without '='
			"$Scope::attr + $Scope::attr2",
			// QUALIFIED_ATTR (not followed by '(') vs method call '$x.foo()' (falls back to ATTR + TEXT)
			"$x.text + $y.foo() + $z.line",
			// SET_ATTR with and without WS, vs equality '$x == 3;' (must NOT match SET_ATTR!)
			"$a = 42; $b \t\n = expr(1); $c=0; if ($d == 3) {}",
			// Escapes in TEXT: \$ , \n , \a , standalone $ not followed by IDStartChar ($1, $ , $$, $(, EOF $)
			"plain \\$escaped \\n \\\\ $1 $2 $+ $( $ $",
			// Trailing '$' at end of input and trailing '\' cases
			"end$",
			// Underscore & digits & mixed-case IDs
			"$_A0_z9 = $X_1.y_2 + $S_3::v_4;"
		};

		for (String src : inputs) {
			RecordingSplitterListener listener = new RecordingSplitterListener();
			ActionSplitter splitter = new ActionSplitter(new ANTLRStringStream(src), listener);
			List<Token> tokens = splitter.getActionTokens();
			assertFalse("Expected tokens for: " + src, tokens.isEmpty());
			assertFalse("Expected listener callbacks for: " + src, listener.events.isEmpty());
			assertEquals("org/antlr/v4/parse/ActionSplitter.g", splitter.getGrammarFileName());
		}

		// Verify specific parsed attribute semantics
		RecordingSplitterListener l = new RecordingSplitterListener();
		ActionSplitter s = new ActionSplitter(
			new ANTLRStringStream("$S::a = 1; $S::b + $x.y + $z = 2; $w + \\$lit + $9"), l);
		s.getActionTokens();
		assertTrue(l.events.contains("setnl:S::a= 1"));
		assertTrue(l.events.contains("nl:S::b"));
		assertTrue(l.events.contains("q:x.y"));
		assertTrue(l.events.contains("set:z= 2"));
		assertTrue(l.events.contains("attr:w"));

		// Verify initial backtracking level and memoize/alreadyParsedRule state
		ActionSplitter bt = new ActionSplitter(new ANTLRStringStream("//abc"), new RecordingSplitterListener());
		assertEquals(0, bt.getBacktrackingLevel());
		bt.memoize(bt.getCharStream(), 1, 0);
		assertFalse(bt.alreadyParsedRule(bt.getCharStream(), 1));

		// Expected matching direct rule call: TEXT on "\$" (at backtracking==0, consumes both chars without delegate callback)
		RecordingSplitterListener escListener = new RecordingSplitterListener();
		ActionSplitter matchText = new ActionSplitter(new ANTLRStringStream("\\$"), escListener);
		matchText.mTEXT();
		assertEquals(2, matchText.getCharIndex());
		assertTrue(escListener.events.isEmpty());

		// Expected RecognitionException on malformed inputs for each direct lexer rule
		String[][] throwingCalls = new String[][] {
			{ "LINE_COMMENT", "//noNewline" },
			{ "COMMENT", "/* unclosed *" },
			{ "TEXT", "$abc" },
			{ "ID", "9" },
			{ "ATTR_VALUE_EXPR", "=bad" },
			{ "WS", "x" }
		};
		for (String[] pair : throwingCalls) {
			ActionSplitter sp = new ActionSplitter(new ANTLRStringStream(pair[1]), new RecordingSplitterListener());
			try {
				if ("LINE_COMMENT".equals(pair[0])) sp.mLINE_COMMENT();
				else if ("COMMENT".equals(pair[0])) sp.mCOMMENT();
				else if ("TEXT".equals(pair[0])) sp.mTEXT();
				else if ("ID".equals(pair[0])) sp.mID();
				else if ("ATTR_VALUE_EXPR".equals(pair[0])) sp.mATTR_VALUE_EXPR();
				else if ("WS".equals(pair[0])) sp.mWS();
				fail("Expected RecognitionException for " + pair[0] + " on " + pair[1]);
			}
			catch (RecognitionException expected) {
				assertNotNull(expected);
			}
		}
	}
}
