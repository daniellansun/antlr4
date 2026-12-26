/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.tree.pattern;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.MultiMap;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import static org.antlr.v4.runtime.RuntimeCoreTestSupport.captureErr;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated tests for {@code org.antlr.v4.runtime.tree.pattern}:
 * chunks, tag tokens, {@link ParseTreeMatch}, {@link ParseTreePattern},
 * and {@link ParseTreePatternMatcher} splitting, tokenizing, compiling, and matching.
 */
public class TestParseTreePattern {

	private static final class RuleCtx extends ParserRuleContext {
		private final int idx;
		RuleCtx(int idx) { this.idx = idx; }
		@Override public int getRuleIndex() { return idx; }
	}

	private static final class ExposedMatcher extends ParseTreePatternMatcher {
		ExposedMatcher(Lexer lexer, Parser parser) { super(lexer, parser); }
		ParseTree callMatchImpl(ParseTree tree, ParseTree pattern, MultiMap<String, ParseTree> labels) {
			return matchImpl(tree, pattern, labels);
		}
		RuleTagToken callGetRuleTagToken(ParseTree t) {
			return getRuleTagToken(t);
		}
	}

	private static final class SerParserInterpreter extends ParserInterpreter {
		private final String serialized;
		SerParserInterpreter(Vocabulary vocab, ATN atn, TokenStream input, String serialized) {
			super("P.g4", vocab, Collections.singletonList("s"), atn, input);
			this.serialized = serialized;
		}
		@Override public String getSerializedATN() { return serialized; }
	}

	@Test
	public void chunksTagTokensAndParseTreeMatch() {
		// TextChunk & TagChunk
		TextChunk tc = new TextChunk("abc");
		assertEquals("abc", tc.getText());
		assertEquals("'abc'", tc.toString());
		assertThrows(IllegalArgumentException.class, () -> new TextChunk(null));

		TagChunk unl = new TagChunk("ID");
		assertEquals("ID", unl.getTag());
		assertNull(unl.getLabel());
		assertEquals("ID", unl.toString());
		TagChunk lab = new TagChunk("id", "ID");
		assertEquals("id:ID", lab.toString());
		assertThrows(IllegalArgumentException.class, () -> new TagChunk(null));
		assertThrows(IllegalArgumentException.class, () -> new TagChunk(""));
		assertThrows(IllegalArgumentException.class, () -> new TagChunk("l", null));

		// RuleTagToken & TokenTagToken
		RuleTagToken rt = new RuleTagToken("expr", 99);
		assertEquals("expr", rt.getRuleName());
		assertNull(rt.getLabel());
		assertEquals(99, rt.getType());
		assertEquals(Token.DEFAULT_CHANNEL, rt.getChannel());
		assertEquals("<expr>", rt.getText());
		assertEquals(0, rt.getLine());
		assertEquals(-1, rt.getCharPositionInLine());
		assertEquals(-1, rt.getTokenIndex());
		assertEquals(-1, rt.getStartIndex());
		assertEquals(-1, rt.getStopIndex());
		assertNull(rt.getTokenSource());
		assertNull(rt.getInputStream());
		assertEquals("expr:99", rt.toString());
		assertEquals("<e:expr>", new RuleTagToken("expr", 99, "e").getText());
		assertThrows(IllegalArgumentException.class, () -> new RuleTagToken(null, 1));
		assertThrows(IllegalArgumentException.class, () -> new RuleTagToken("", 1));

		TokenTagToken tt = new TokenTagToken("ID", 1);
		assertEquals("ID", tt.getTokenName());
		assertNull(tt.getLabel());
		assertEquals("<ID>", tt.getText());
		assertEquals("ID:1", tt.toString());
		assertEquals("<id:ID>", new TokenTagToken("ID", 1, "id").getText());

		// ParseTreeMatch & exceptions
		final ParserRuleContext tree = new ParserRuleContext();
		final ParseTreePatternMatcher matcher = new ParseTreePatternMatcher(null, null);
		TerminalNodeImpl patNode = new TerminalNodeImpl(new CommonToken(1, "x"));
		final ParseTreePattern pattern = new ParseTreePattern(matcher, "x", 0, patNode);
		final MultiMap<String, ParseTree> labels = new MultiMap<String, ParseTree>();
		labels.map("id", new TerminalNodeImpl(new CommonToken(1, "x")));
		labels.map("id", new TerminalNodeImpl(new CommonToken(1, "y")));
		labels.put("empty", new ArrayList<ParseTree>());

		ParseTreeMatch ok = new ParseTreeMatch(tree, pattern, labels, null);
		assertTrue(ok.succeeded());
		assertNull(ok.getMismatchedNode());
		assertSame(tree, ok.getTree());
		assertSame(pattern, ok.getPattern());
		assertSame(labels, ok.getLabels());
		assertEquals("y", ok.get("id").getText());
		assertEquals(2, ok.getAll("id").size());
		assertTrue(ok.getAll("missing").isEmpty());
		assertNull(ok.get("missing"));
		assertNull(ok.get("empty"));
		assertTrue(ok.toString().contains("succeeded"));

		ParseTreeMatch failMatch = new ParseTreeMatch(tree, pattern, new MultiMap<String, ParseTree>(), tree);
		assertFalse(failMatch.succeeded());
		assertSame(tree, failMatch.getMismatchedNode());
		assertTrue(failMatch.toString().contains("failed"));

		assertThrows(IllegalArgumentException.class, () -> new ParseTreeMatch(null, pattern, labels, null));
		assertThrows(IllegalArgumentException.class, () -> new ParseTreeMatch(tree, null, labels, null));
		assertThrows(IllegalArgumentException.class, () -> new ParseTreeMatch(tree, pattern, null, null));

		assertNotNull(new ParseTreePatternMatcher.CannotInvokeStartRule(new RuntimeException("x")).getCause());
		assertNull(new ParseTreePatternMatcher.StartRuleDoesNotConsumeFullPattern().getMessage());
	}

	@Test
	public void delimitersSplitAndDirectTreeMatching() {
		final ExposedMatcher matcher = new ExposedMatcher(null, null);
		assertNull(matcher.getLexer());
		assertNull(matcher.getParser());

		matcher.setDelimiters("<", ">", "\\");
		List<Chunk> chunks = matcher.split("<ID> = <e:expr> ;");
		assertEquals(4, chunks.size());
		assertEquals("ID", ((TagChunk) chunks.get(0)).getTag());
		assertEquals(" = ", ((TextChunk) chunks.get(1)).getText());
		assertEquals("e", ((TagChunk) chunks.get(2)).getLabel());
		assertEquals(" ;", ((TextChunk) chunks.get(3)).getText());
		assertEquals(1, matcher.split("x = 0;").size());
		assertEquals("<notag>", ((TextChunk) matcher.split("\\<notag\\>").get(0)).getText());
		assertEquals(1, matcher.split("<ID>").size());
		assertEquals(3, matcher.split("a<ID>b").size());

		String[][] badDelims = { { null, ">" }, { "", ">" }, { "<", null }, { "<", "" } };
		for (final String[] d : badDelims) {
			assertThrows(IllegalArgumentException.class, () -> matcher.setDelimiters(d[0], d[1], "\\"));
		}
		for (final String badPat : new String[] { "<ID", "ID>", ">ID<" }) {
			assertThrows(IllegalArgumentException.class, () -> matcher.split(badPat));
		}

		// Token tag, literal, text mismatch, type mismatch, ParseTreePattern accessors
		TerminalNodeImpl actual = new TerminalNodeImpl(new CommonToken(1, "foo"));
		TerminalNodeImpl tagPatNode = new TerminalNodeImpl(new TokenTagToken("ID", 1, "id"));
		ParseTreePattern tagPat = new ParseTreePattern(matcher, "<id:ID>", 3, tagPatNode);
		assertSame(matcher, tagPat.getMatcher());
		assertEquals("<id:ID>", tagPat.getPattern());
		assertEquals(3, tagPat.getPatternRuleIndex());
		assertSame(tagPatNode, tagPat.getPatternTree());
		assertTrue(tagPat.matches(actual));
		ParseTreeMatch tm = tagPat.match(actual);
		assertTrue(tm.succeeded() && tm.get("id") == actual && tm.get("ID") == actual);
		assertTrue(matcher.matches(actual, new ParseTreePattern(matcher, "foo", 0, new TerminalNodeImpl(new CommonToken(1, "foo")))));
		assertSame(actual, matcher.match(actual, new ParseTreePattern(matcher, "bar", 0, new TerminalNodeImpl(new CommonToken(1, "bar")))).getMismatchedNode());
		assertFalse(matcher.matches(actual, new ParseTreePattern(matcher, "x", 0, new TerminalNodeImpl(new CommonToken(2, "foo")))));

		// Rule tag, labeled rule tag, structural match, rule/child/type mismatches, null args, getRuleTagToken
		RuleCtx ruleActual = new RuleCtx(0);
		ruleActual.addChild(new TerminalNodeImpl(new CommonToken(1, "x")));
		RuleCtx patRuleTag = new RuleCtx(0);
		patRuleTag.addChild(new TerminalNodeImpl(new RuleTagToken("expr", 100)));
		assertSame(ruleActual, matcher.match(ruleActual, new ParseTreePattern(matcher, "<expr>", 0, patRuleTag)).get("expr"));

		RuleCtx patLabeled = new RuleCtx(0);
		patLabeled.addChild(new TerminalNodeImpl(new RuleTagToken("expr", 100, "e")));
		ParseTreePattern lp = new ParseTreePattern(matcher, "<e:expr>", 0, patLabeled);
		ParseTreeMatch lm = matcher.match(ruleActual, lp);
		assertTrue(lm.succeeded() && lm.get("e") == ruleActual && lm.get("expr") == ruleActual);
		assertFalse(matcher.matches(new RuleCtx(1), lp));

		RuleCtx patStruct = new RuleCtx(0);
		patStruct.addChild(new TerminalNodeImpl(new CommonToken(1, "x")));
		assertTrue(matcher.matches(ruleActual, new ParseTreePattern(matcher, "x", 0, patStruct)));

		RuleCtx patTwo = new RuleCtx(0);
		patTwo.addChild(new TerminalNodeImpl(new CommonToken(1, "x")));
		patTwo.addChild(new TerminalNodeImpl(new CommonToken(1, "y")));
		assertFalse(matcher.matches(ruleActual, new ParseTreePattern(matcher, "xy", 0, patTwo)));
		assertFalse(matcher.matches(ruleActual, new ParseTreePattern(matcher, "t", 0, actual)));

		// Protected matchImpl null guards & child mismatch & getRuleTagToken edges
		final MultiMap<String, ParseTree> lbls = new MultiMap<String, ParseTree>();
		assertThrows(IllegalArgumentException.class, () -> matcher.callMatchImpl(null, actual, lbls));
		assertThrows(IllegalArgumentException.class, () -> matcher.callMatchImpl(actual, null, lbls));
		assertThrows(RuntimeException.class, () -> matcher.match(null, tagPat));
		assertNotNull(matcher.callMatchImpl(ruleActual, patTwo, lbls));
		RuleCtx left = new RuleCtx(0), right = new RuleCtx(0);
		left.addChild(new TerminalNodeImpl(new CommonToken(1, "a")));
		right.addChild(new TerminalNodeImpl(new CommonToken(2, "b")));
		assertSame(left.getChild(0), matcher.callMatchImpl(left, right, lbls));

		assertNull(matcher.callGetRuleTagToken(actual));
		ParserRuleContext ruleWithRuleChild = new ParserRuleContext();
		ruleWithRuleChild.addChild(new ParserRuleContext());
		assertNull(matcher.callGetRuleTagToken(ruleWithRuleChild));
	}

	@Test
	public void tokenizeCompileMatchAndErrorPathsWithInterpreters() throws Exception {
		ATN lexerAtn = buildLexerA();
		ATN parserAtn = buildParserMatchA();
		String serialized = ATNSerializer.getSerializedAsString(parserAtn, Collections.singletonList("s"));
		Vocabulary vocab = new VocabularyImpl(new String[] { null, "'a'" }, new String[] { null, "A" });

		final LexerInterpreter lexer = new LexerInterpreter("L.g4", vocab, Collections.singletonList("A"), null,
			Collections.singletonList("DEFAULT_MODE"), lexerAtn, CharStreams.fromString("a"));
		final SerParserInterpreter parser = new SerParserInterpreter(vocab, parserAtn, new CommonTokenStream(lexer), serialized);

		ParserRuleContext tree = parser.parse(0);
		final ParseTreePatternMatcher matcher = new ParseTreePatternMatcher(lexer, parser);
		assertSame(lexer, matcher.getLexer());
		assertSame(parser, matcher.getParser());

		// Tokenize valid & invalid tags
		assertTrue(matcher.tokenize("<A>").get(0) instanceof TokenTagToken);
		assertEquals("id", ((TokenTagToken) matcher.tokenize("<id:A>").get(0)).getLabel());
		assertTrue(matcher.tokenize("<s>").get(0) instanceof RuleTagToken);
		assertFalse(matcher.tokenize("a").isEmpty());
		for (final String badTag : new String[] { "<NOTOKEN>", "<notrule>", "<_bad>" }) {
			assertThrows(IllegalArgumentException.class, () -> matcher.tokenize(badTag));
		}

		// Compile & match & findAll (both matching and non-matching XPath targets)
		ParseTreePattern pat = matcher.compile("<A>", 0);
		assertTrue(matcher.matches(tree, pat));
		assertTrue(matcher.matches(tree, "<A>", 0));
		assertTrue(matcher.match(tree, pat).succeeded() && matcher.match(tree, pat).get("A") != null);
		assertTrue(matcher.match(tree, "a", 0).succeeded());
		assertFalse(matcher.matches(new TerminalNodeImpl(new CommonToken(1, "z")), pat));
		assertEquals(1, pat.findAll(tree, "/*").size());

		RuleCtx mismatchTree = new RuleCtx(0);
		mismatchTree.addChild(new TerminalNodeImpl(new CommonToken(1, "b")));
		ParseTreePattern litA = new ParseTreePattern(matcher, "a", 0, new TerminalNodeImpl(new CommonToken(1, "a")));
		assertTrue(litA.findAll(mismatchTree, "/s/A").isEmpty());

		// Error paths: trailing token not consumed, empty pattern, invalid rule index (mute ConsoleErrorListener)
		captureErr(() -> {
			assertThrows(ParseTreePatternMatcher.StartRuleDoesNotConsumeFullPattern.class,
				() -> matcher.compile("a a", 0));
			assertThrows(RecognitionException.class, () -> matcher.compile("", 0));
			assertThrows(ParseTreePatternMatcher.CannotInvokeStartRule.class, () -> matcher.compile("a", 50));
		});
	}

	private static ATN buildLexerA() {
		ATN atn = new ATN(ATNType.LEXER, 1);
		TokensStartState ts = new TokensStartState();
		ts.ruleIndex = -1;
		RuleStartState start = new RuleStartState();
		BasicState mid = new BasicState();
		RuleStopState stop = new RuleStopState();
		start.ruleIndex = mid.ruleIndex = stop.ruleIndex = 0;
		start.stopState = stop;
		atn.addState(ts);
		atn.addState(start);
		atn.addState(mid);
		atn.addState(stop);
		ts.addTransition(new EpsilonTransition(start));
		start.addTransition(new AtomTransition(mid, 'a'));
		mid.addTransition(new EpsilonTransition(stop));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new LexerAction[0];
		atn.defineMode("DEFAULT_MODE", ts);
		atn.clearDFA();
		return atn;
	}

	private static ATN buildParserMatchA() {
		ATN atn = new ATN(ATNType.PARSER, 1);
		RuleStartState start = new RuleStartState();
		BasicState matchA = new BasicState();
		BasicState afterA = new BasicState();
		RuleStopState stop = new RuleStopState();
		start.ruleIndex = matchA.ruleIndex = afterA.ruleIndex = stop.ruleIndex = 0;
		start.stopState = stop;
		atn.addState(start);
		atn.addState(matchA);
		atn.addState(afterA);
		atn.addState(stop);
		start.addTransition(new EpsilonTransition(matchA));
		matchA.addTransition(new AtomTransition(afterA, 1));
		afterA.addTransition(new EpsilonTransition(stop));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.clearDFA();
		return atn;
	}
}
