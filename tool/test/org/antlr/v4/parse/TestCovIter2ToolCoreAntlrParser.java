/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.v4.Tool;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/**
 * High-coverage unit tests for {@link ANTLRParser} covering rarely exercised
 * valid grammar constructs (v3 tokens, element options inside sets and empty
 * alternatives, entry-point rules, lexer command forms, missing-semicolon
 * lexer lookahead) and syntax-error recovery across parser rules.
 */
public class TestCovIter2ToolCoreAntlrParser {

	private static final class CapturingListener implements ANTLRToolListener {
		final List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
		final List<ANTLRMessage> warnings = new ArrayList<ANTLRMessage>();

		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { errors.add(msg); }
		@Override public void warning(ANTLRMessage msg) { warnings.add(msg); }
	}

	private static ANTLRParser createParser(String input, Tool tool) {
		ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(input));
		CommonTokenStream tokens = new CommonTokenStream(lexer);
		lexer.tokens = tokens;
		ANTLRParser parser = new ToolANTLRParser(tokens, tool);
		parser.setTreeAdaptor(new GrammarASTAdaptor(lexer.getCharStream()));
		return parser;
	}

	@Test
	public void testValidRareConstructsAndStandaloneEntryRules() throws Exception {
		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool();
		tool.addListener(listener);

		// Cover:
		// - v3 token spec syntax (tokens { A = 'a'; B; })
		// - channels spec with trailing comma & multiple IDs
		// - elementOptions on empty alternative (<assoc=right>)
		// - elementOptions inside setElement (~('a'<k=v> | ID<k=v>))
		// - actionElement with options on ACTION and SEMPRED
		// - lexerCommand with bare TOKEN_REF, bare RULE_REF, call with ID, call with INT, multiple comma-separated
		// - labeledLexerElement with =, +=, block, char set, string, token ref
		// - qid with dotted names in options and element options
		String richGrammar =
			"grammar RareParserForms;\n" +
			"options { superClass = com.example.BaseParser; k = 2; }\n" +
			"import A.B, alias = C;\n" +
			"tokens { V3A = 'a'; V3B; }\n" +
			"channels { CH1, CH2, }\n" +
			"start\n" +
			"    : <assoc=right>\n" +
			"    | ~('a'<k=v> | ID<k=v>)\n" +
			"    | { int x = 1; }<k=v> { true }?<fail='msg'>\n" +
			"    | ('a' | 'b')?? ('c')*? ('d')+?\n" +
			"    | ID<pkg.opt=pkg.val, flag, s='x', a={1}, n=9>\n" +
			"    ;\n" +
			"L1 : x='a' y+='b' z=('c' | 'd') w+=('e' | 'f') -> skip, channel(2), mode(DEFAULT_MODE), BARE_TOK ;\n" +
			"L2 : 'z' -> bareRule ;\n" +
			"L3 : ('x' -> skip | 'y' -> more) ;\n" +
			"ID : [a-z]+ ;\n";

		GrammarRootAST root = tool.parseGrammarFromString(richGrammar);
		assertNotNull(root);
		assertEquals("RareParserForms", root.getGrammarName());

		// Standalone ANTLRParser entry points: alternativeEntry, elementEntry, ruleEntry, blockEntry
		ANTLRParser pAlt = createParser("ID 'a'", tool);
		ANTLRParser.alternativeEntry_return altRet = pAlt.alternativeEntry();
		assertNotNull(altRet.getTree());
		assertEquals(0, pAlt.getNumberOfSyntaxErrors());

		ANTLRParser pElem = createParser("ID+", tool);
		ANTLRParser.elementEntry_return elemRet = pElem.elementEntry();
		assertNotNull(elemRet.getTree());
		assertEquals(0, pElem.getNumberOfSyntaxErrors());

		ANTLRParser pRule = createParser("myRule : ID ;", tool);
		ANTLRParser.ruleEntry_return ruleRet = pRule.ruleEntry();
		assertNotNull(ruleRet.getTree());
		assertEquals(0, pRule.getNumberOfSyntaxErrors());

		ANTLRParser pBlock = createParser("(ID | 'x')", tool);
		ANTLRParser.blockEntry_return blkRet = pBlock.blockEntry();
		assertNotNull(blkRet.getTree());
		assertEquals(0, pBlock.getNumberOfSyntaxErrors());
	}

	@Test
	public void testLexerMissingSemicolonRecoveryAndRuleErrorRecovery() throws Exception {
		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool();
		tool.addListener(listener);

		// Missing semicolon between lexer rules triggers lexerElement lookahead rewind (L4908-4917)
		String missingSemiLexer =
			"lexer grammar MissingSemiLex;\n" +
			"A : 'a' 'b'\n" +
			"B : 'c' ;\n" +
			"fragment C : 'd'\n" +
			"D : 'e' ;\n";
		GrammarRootAST msRoot = tool.parseGrammarFromString(missingSemiLexer);
		assertNotNull(msRoot);
		assertFalse("Expected syntax errors on missing semicolons", listener.errors.isEmpty());

		// Malformed grammar snippets exercising syntax-error recovery across ANTLRParser rules
		String[] malformedGrammars = new String[] {
			"grammar BadOpts; options { = 1; } r : 'a' ;",
			"grammar BadToks; tokens { } r : 'a' ;",
			"grammar BadToks2; tokens { 123 } r : 'a' ;",
			"grammar BadCh; channels { 123 } r : 'a' ;",
			"grammar BadImp; import 123; r : 'a' ;",
			"grammar BadRule; 123 : 'a' ;",
			"grammar BadAlt; r : | ;",
			"grammar BadElemOpt; r : ID< = 1 > ;",
			"grammar BadElemOpt2; r : ID<k = > ;",
			"grammar BadSet; r : ~() ;",
			"grammar BadSetElem; r : ~(123) ;",
			"grammar BadEbnf; r : ( 'a' ) <k=v> ;",
			"grammar BadLexCmd; L : 'a' -> 123 ;",
			"grammar BadLexCmd2; L : 'a' -> mode( ) ;",
			"grammar BadLexCmd3; L : 'a' -> mode : ;",
			"grammar BadLexCmd4; L : 'a' -> MODE_TOK : ;",
			"grammar BadCatch; r : 'a' ; catch 123 finally 456",
			"grammar BadLabel; r : x= ;",
			"grammar BadLexLabel; L : x= ;",
			"grammar BadActionOpt; r : { }< = > ;",
			"grammar BadPredOpt; r : { }?< = > ;",
			"grammar BadRange; L : 'a'.. ;",
			"grammar BadMode; mode 123; A : 'a' ;",
			"grammar BadThrows; r throws 123 : 'a' ;",
			"grammar BadReturns; r returns 123 : 'a' ;",
			"grammar BadLocals; r locals 123 : 'a' ;",
			"grammar BadDot; r : A.123 ;"
		};

		int totalErrors = 0;
		for (String bad : malformedGrammars) {
			CapturingListener badListener = new CapturingListener();
			Tool t = new Tool();
			t.addListener(badListener);
			t.parseGrammarFromString(bad);
			totalErrors += badListener.errors.size();
		}
		assertTrue("Expected syntax errors across malformed grammars, got " + totalErrors, totalErrors >= 20);

		// Directly exercise error-recovery catches in standalone & internal rules on unexpected ':' token
		PrintStream origErr = System.err;
		try {
			System.setErr(new PrintStream(new ByteArrayOutputStream(), true, "UTF-8"));
			ANTLRParser p1 = createParser(":", tool);
			GrammarAST t1 = p1.alternativeEntry().getTree();
			assertNotNull(t1);
			assertTrue(p1.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p2Resync = createParser(":", tool);
			try {
				p2Resync.elementEntry();
				fail("Expected ResyncToEndOfRuleBlock on ':'");
			}
			catch (ResyncToEndOfRuleBlock expected) {
				assertNotNull(expected);
			}
			ANTLRParser p2 = createParser("123", tool);
			GrammarAST t2 = p2.elementEntry().getTree();
			assertNotNull(t2);
			assertTrue(p2.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p3 = createParser(":", tool);
			GrammarAST t3 = p3.ruleEntry().getTree();
			assertNotNull(t3);
			assertTrue(p3.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p4 = createParser(":", tool);
			GrammarAST t4 = p4.blockEntry().getTree();
			assertNotNull(t4);
			assertTrue(p4.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p5 = createParser(":", tool);
			p5.qid();
			assertTrue(p5.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p6 = createParser(":", tool);
			p6.wildcard();
			assertTrue(p6.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p7 = createParser(":", tool);
			p7.ebnf();
			assertTrue(p7.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p8 = createParser(":", tool);
			p8.blockSuffix();
			assertTrue(p8.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p9 = createParser(":", tool);
			p9.labeledAlt();
			assertTrue(p9.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p10 = createParser(":", tool);
			p10.altList();
			assertTrue(p10.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p11 = createParser(":", tool);
			p11.ruleAltList();
			assertTrue(p11.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p12 = createParser(":", tool);
			p12.lexerAltList();
			assertTrue(p12.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p13 = createParser(":", tool);
			p13.actionElement();
			assertTrue(p13.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p14 = createParser("{a} :", tool);
			p14.actionElement();
			assertTrue(p14.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p15 = createParser(":", tool);
			p15.elementOption();
			assertTrue(p15.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p16 = createParser(":", tool);
			p16.setElement();
			assertTrue(p16.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p17 = createParser(":", tool);
			p17.v3tokenSpec();
			assertTrue(p17.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p18 = createParser("options { }", tool);
			p18.exceptionGroup();
			assertEquals(0, p18.getNumberOfSyntaxErrors());

			ANTLRParser p19 = createParser(":", tool);
			p19.rules();
			assertTrue(p19.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p20 = createParser("catch 123", tool);
			p20.exceptionGroup();
			assertTrue(p20.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p21 = createParser("options { 123 }", tool);
			p21.rulePrequels();
			assertTrue(p21.getNumberOfSyntaxErrors() > 0);

			ANTLRParser p22 = createParser("A = 'a' ;", tool);
			assertNotNull(p22.v3tokenSpec().getTree());
			assertEquals(0, p22.getNumberOfSyntaxErrors());

			ANTLRParser p23 = createParser("A ;", tool);
			assertNotNull(p23.v3tokenSpec().getTree());
			assertEquals(0, p23.getNumberOfSyntaxErrors());
		}
		finally {
			System.setErr(origErr);
		}
	}
}
