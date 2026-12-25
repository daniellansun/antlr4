/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.AttributeDict;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Targeted edge-case coverage tests for {@link ScopeParser},
 * {@link TokenVocabParser}, {@link GrammarToken}, and {@link Tool} CLI/path helpers.
 */
public class TestCovIter1ToolCoreScopeAndVocab {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private static final class CapturingListener implements ANTLRToolListener {
		final List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
		final List<ANTLRMessage> warnings = new ArrayList<ANTLRMessage>();

		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { errors.add(msg); }
		@Override public void warning(ANTLRMessage msg) { warnings.add(msg); }
	}

	@Test
	public void testScopeParserMultilineCommentsStringsAndPostfixDecls() throws Exception {
		CapturingListener listener = new CapturingListener();
		Grammar g = new Grammar("grammar ScopeCov; r : 'a' ;", listener);

		// Multiline ActionAST with // comment, escaped string literal init, and second-line decl
		String rawText = "[// leading comment\nString s = \"a\\\"b\", int x = 1]";
		ANTLRStringStream cs = new ANTLRStringStream(rawText);
		CommonToken tok = new CommonToken(cs, ANTLRParser.ARG_ACTION, 0, 0, rawText.length() - 1);
		tok.setLine(1);
		tok.setCharPositionInLine(2);
		String innerText = rawText.substring(1, rawText.length() - 1);
		tok.setText(innerText);
		ActionAST act = new ActionAST(tok);

		AttributeDict dict = ScopeParser.parseTypedArgList(act, innerText, g);
		assertNotNull(dict.get("s"));
		assertNotNull(dict.get("x"));
		assertEquals("s", dict.get("s").token.getText());
		assertEquals("x", dict.get("x").token.getText());

		// Prefix decl with null ActionAST and missing identifier -> reports error and returns null attr
		Attribute badPrefix = new Attribute();
		assertEquals(Integer.valueOf(-1), ScopeParser._parsePrefixDecl(badPrefix, "   ", null, g).getItem1());

		// Postfix decl forms: "name : Type", "name", " : Type" (missing name with null ActionAST), "name_1"
		Attribute post1 = new Attribute();
		assertEquals(Integer.valueOf(0), ScopeParser._parsePostfixDecl(post1, "myVar : int", null, g).getItem1());
		assertEquals("myVar", post1.name);
		assertEquals("int", post1.type);

		Attribute post2 = new Attribute();
		assertEquals(Integer.valueOf(0), ScopeParser._parsePostfixDecl(post2, "bareName", null, g).getItem1());
		assertEquals("bareName", post2.name);
		assertNull(post2.type);

		Attribute postBad = new Attribute();
		assertEquals(Integer.valueOf(-1), ScopeParser._parsePostfixDecl(postBad, " : int", null, g).getItem1());
		assertFalse(listener.errors.isEmpty());
	}

	@Test
	public void testTokenVocabParserGrammarTokenAndToolCliEdgeBranches() throws Exception {
		CapturingListener listener = new CapturingListener();
		File dir = tmp.getRoot();

		// TokenVocabParser: valid tokens + malformed line + bad number + missing file
		File tokFile = new File(dir, "MyVocab.tokens");
		Files.write(tokFile.toPath(), (
			"ID=1\n" +
			"'+'=2\n" +
			"BAD_LINE_NO_EQ\n" +
			"BAD_NUM=notAnInt\n" +
			"=\n").getBytes(StandardCharsets.UTF_8));
		Tool tool = new Tool(new String[] { "-lib", dir.getAbsolutePath() + "/", "-o", dir.getAbsolutePath() + "/" });
		tool.addListener(listener);
		Grammar g = new Grammar(tool, tool.parseGrammarFromString(
			"parser grammar UsesVocab;\n" +
			"options { tokenVocab = MyVocab; }\n" +
			"s : ID ;\n"));
		g.fileName = new File(dir, "UsesVocab.g4").getAbsolutePath();
		g.ast.setOption("tokenVocab", new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.ID, "MyVocab")));
		TokenVocabParser tvp = new TokenVocabParser(g);
		Map<String, Integer> loaded = tvp.load();
		assertEquals(Integer.valueOf(1), loaded.get("ID"));

		// Missing .tokens file exercises FileNotFoundException catch path
		Grammar gMissing = new Grammar(tool, tool.parseGrammarFromString(
			"parser grammar MissingVocab;\n" +
			"options { tokenVocab = DoesNotExistVocab; }\n" +
			"s : 'a' ;\n"));
		gMissing.fileName = new File(dir, "MissingVocab.g4").getAbsolutePath();
		gMissing.ast.setOption("tokenVocab", new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.ID, "DoesNotExistVocab")));
		assertTrue(new TokenVocabParser(gMissing).load().isEmpty());

		// GrammarToken toString() with channel > 0, null text, and escaped control characters
		CommonToken base = new CommonToken(ANTLRParser.ID, "a\nb\rc\td");
		base.setChannel(2);
		GrammarToken gt = new GrammarToken(g, base);
		String s1 = gt.toString();
		assertTrue(s1.contains("channel=2"));
		assertTrue(s1.contains("\\n") && s1.contains("\\r") && s1.contains("\\t"));

		CommonToken nullTextTok = new CommonToken(ANTLRParser.ID, (String) null);
		GrammarToken gtNull = new GrammarToken(g, nullTextTok);
		assertTrue(gtNull.toString().contains("<no text>"));

		// Tool edge paths: trailing backslash on -o / -lib, getOutputDirectory with relative & bare file, inputDirectory loadGrammar
		Tool bsTool = new Tool(new String[] { "-o", dir.getAbsolutePath() + "\\", "-lib", dir.getAbsolutePath() + "\\" });
		assertFalse(bsTool.outputDirectory.endsWith("\\"));
		assertFalse(bsTool.libDirectory.endsWith("\\"));
		assertNotNull(bsTool.getOutputDirectory("rel/Sub.g4"));
		assertEquals(new File(bsTool.outputDirectory).getCanonicalFile(),
			bsTool.getOutputDirectory("BareName.g4").getCanonicalFile());

		File relGrammar = new File(dir, "RelLoad.g4");
		Files.write(relGrammar.toPath(), "grammar RelLoad; r : 'a' ;".getBytes(StandardCharsets.UTF_8));
		Tool inDirTool = new Tool();
		inDirTool.addListener(listener);
		inDirTool.inputDirectory = dir;
		assertNotNull(inDirTool.loadGrammar("RelLoad.g4"));

		Tool noOutTool = new Tool();
		noOutTool.addListener(listener);
		assertNotNull(noOutTool.getOutputDirectory("OnlyName.g4"));
		assertNotNull(noOutTool.getOutputDirectory(new File(dir, "Sub.g4").getAbsolutePath()));
		// process() with g.ast == null returns cleanly
		g.ast = null;
		noOutTool.process(g, false);
	}
}
