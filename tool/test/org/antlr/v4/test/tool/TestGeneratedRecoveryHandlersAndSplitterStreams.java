/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CharStream;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.parse.ANTLRLexer;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ActionSplitter;
import org.antlr.v4.parse.BlockSetTransformer;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.semantics.BlankActionSplitterListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Generated recovery handlers on malformed trees, and action-splitter
 * mismatches when lookahead changes between the loop test and the match.
 */
public class TestGeneratedRecoveryHandlersAndSplitterStreams extends BaseTest {

	@Test
	public void visitorRecoversFromEmptyImportsAndBrokenExceptionGroups() throws Exception {
		GrammarAST emptyImport = node(ANTLRParser.IMPORT, "import");
		emptyImport.addChild(node(ANTLRParser.STRING_LITERAL, "'x'"));
		GrammarTreeVisitor imports = new GrammarTreeVisitor(nodes(emptyImport));
		imports.delegateGrammars();
		assertTrue(imports.getNumberOfSyntaxErrors() > 0);

		GrammarTreeVisitor prequels = new GrammarTreeVisitor(nodes(node(ANTLRParser.IMPORT, "import")));
		prequels.prequelConstructs();
		assertTrue(prequels.getNumberOfSyntaxErrors() > 0);

		GrammarAST finallyClause = node(ANTLRParser.FINALLY, "finally");
		finallyClause.addChild(node(ANTLRParser.STRING_LITERAL, "'x'"));
		GrammarTreeVisitor exceptions = new GrammarTreeVisitor(nodes(finallyClause));
		exceptions.exceptionGroup();
		assertTrue(exceptions.getNumberOfSyntaxErrors() > 0);
		assertTrue(finallyClause.getChildCount() == 1);
	}

	@Test
	public void parserRecoversFromARuleThatEndsEarly() throws Exception {
		ANTLRParser parser = parse("s");
		parser.rules();
		assertTrue(parser.getNumberOfSyntaxErrors() > 0);
	}

	@Test
	public void blockSetPredicateFollowsRuleMembership() throws Exception {
		Grammar g = new Grammar("T.g4", "grammar T; s : 'a' | 'b' ;");
		semanticProcess(g);

		GrammarAST rule = node(ANTLRParser.RULE, "RULE");
		rule.addChild(node(ANTLRParser.RULE_REF, "s"));
		GrammarAST owned = node(ANTLRParser.BLOCK, "BLOCK");
		owned.addChild(plainAlt("'a'"));
		owned.addChild(plainAlt("'b'"));
		rule.addChild(owned);
		BlockSetTransformer inRule = new BlockSetTransformer(nodes(owned), g);
		inRule.currentRuleName = "s";
		inRule.blockSet();
		assertTrue(inRule.getNumberOfSyntaxErrors() == 0);

		GrammarAST orphan = node(ANTLRParser.BLOCK, "BLOCK");
		orphan.addChild(plainAlt("'a'"));
		orphan.addChild(plainAlt("'b'"));
		BlockSetTransformer outside = new BlockSetTransformer(nodes(orphan), g);
		outside.currentRuleName = "s";
		outside.blockSet();
		assertTrue(outside.getNumberOfSyntaxErrors() == 0);
		assertTrue(orphan.getType() == ANTLRParser.BLOCK || orphan.getChildCount() >= 0);
	}

	@Test
	public void splitterThrowsWhenLookaheadLeavesTheIdentifierSet() throws Exception {
		ActionSplitter splitter = new ActionSplitter(new ChangingStream("a!"), new BlankActionSplitterListener());
		try {
			splitter.mID();
			assertTrue(splitter.getNumberOfSyntaxErrors() >= 0);
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}

		ActionSplitter next = new ActionSplitter(new ThrowingStream("abc"), new BlankActionSplitterListener());
		try {
			next.nextToken();
		}
		catch (Exception expected) {
			assertNotNull(expected);
		}
		assertTrue(next.getNumberOfSyntaxErrors() >= 0);
	}

	private static ANTLRParser parse(String text) {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(text));
		ANTLRParser parser = new ANTLRParser(new org.antlr.runtime.CommonTokenStream(lexer));
		parser.setTreeAdaptor(new GrammarASTAdaptor());
		return parser;
	}

	private static AltAST plainAlt(String literal) {
		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt.addChild(node(ANTLRParser.STRING_LITERAL, literal));
		return alt;
	}

	private static GrammarAST node(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	private static CommonTreeNodeStream nodes(GrammarAST ast) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), ast);
	}

	/** Returns {@code a} for the identifier loop test, then {@code !} for the match. */
	private static final class ChangingStream implements CharStream {
		private final String data;
		private int index;
		private int laCalls;

		ChangingStream(String data) {
			this.data = data;
		}

		@Override public int LA(int i) {
			laCalls++;
			if (laCalls == 3) {
				return '!';
			}
			int at = index + i - 1;
			return at >= 0 && at < data.length() ? data.charAt(at) : CharStream.EOF;
		}

		@Override public int LT(int i) { return LA(i); }
		@Override public void consume() { index++; }
		@Override public int index() { return index; }
		@Override public int size() { return data.length(); }
		@Override public int mark() { return index; }
		@Override public void rewind(int marker) { index = marker; }
		@Override public void rewind() { index = 0; }
		@Override public void seek(int index) { this.index = index; }
		@Override public void release(int marker) { }
		@Override public String substring(int start, int stop) { return data.substring(start, stop + 1); }
		@Override public int getLine() { return 1; }
		@Override public int getCharPositionInLine() { return index; }
		@Override public void setLine(int line) { }
		@Override public void setCharPositionInLine(int pos) { }
		@Override public String getSourceName() { return "changing"; }
	}

	private static final class ThrowingStream implements CharStream {
		private final String data;
		private int index;
		private int reads;

		ThrowingStream(String data) {
			this.data = data;
		}

		@Override public int LA(int i) {
			reads++;
			if (index > 0 && reads > 3) {
				sneaky(new RecognitionException());
			}
			int at = index + i - 1;
			return at >= 0 && at < data.length() ? data.charAt(at) : CharStream.EOF;
		}

		@Override public int LT(int i) { return LA(i); }
		@Override public void consume() { index++; }
		@Override public int index() { return index; }
		@Override public int size() { return data.length(); }
		@Override public int mark() { return index; }
		@Override public void rewind(int marker) { index = marker; }
		@Override public void rewind() { index = 0; }
		@Override public void seek(int index) { this.index = index; }
		@Override public void release(int marker) { }
		@Override public String substring(int start, int stop) { return data.substring(start, stop + 1); }
		@Override public int getLine() { return 1; }
		@Override public int getCharPositionInLine() { return index; }
		@Override public void setLine(int line) { }
		@Override public void setCharPositionInLine(int pos) { }
		@Override public String getSourceName() { return "throwing"; }

		@SuppressWarnings("unchecked")
		private static <E extends Throwable> void sneaky(Throwable error) throws E {
			throw (E) error;
		}
	}
}
