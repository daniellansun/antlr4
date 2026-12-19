/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.analysis.LeftFactoringRuleTransformer;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.misc.Utils;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.junit.Test;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STErrorListener;
import org.stringtemplate.v4.misc.STMessage;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * End-to-end and unit tests for E2 Tool / Java.stg / ATNDeserializer bugfixes:
 * accessLevel normalization and wiring, rewritten catch/finally preservation,
 * ANTLRMessage zero-arg rendering, and @leftfactor soundness + FOLLOW return edges.
 */
public class TestE2ToolAndCodegenFixes extends BaseTest {

	// -------------------------------------------------------------------------
	// E2.1: accessLevel normalization, validation, and Java.stg wiring
	// -------------------------------------------------------------------------

	@Test
	public void testAccessLevelDefaultIsPublic() throws Exception {
		String grammar =
			"grammar T;\n" +
			"s : 'a' EOF ;\n";
		assertTrue(rawGenerateAndBuildRecognizer("T.g4", grammar, "TParser", "TLexer", "-listener", "-visitor"));
		assertTrue(Modifier.isPublic(loadClassFromTempDir("TParser").getModifiers()));
		assertTrue(Modifier.isPublic(loadClassFromTempDir("TLexer").getModifiers()));
		assertTrue(Modifier.isPublic(loadClassFromTempDir("TListener").getModifiers()));
		assertTrue(Modifier.isPublic(loadClassFromTempDir("TBaseListener").getModifiers()));
		assertTrue(Modifier.isPublic(loadClassFromTempDir("TVisitor").getModifiers()));
		assertTrue(Modifier.isPublic(loadClassFromTempDir("TBaseVisitor").getModifiers()));
	}

	@Test
	public void testAccessLevelExplicitPublic() throws Exception {
		String grammar =
			"grammar T;\n" +
			"options { accessLevel='public'; }\n" +
			"s : 'a' {System.out.println(\"ok\");} EOF ;\n";
		String found = execParser("T.g4", grammar, "TParser", "TLexer", "s", "a", false);
		assertEquals("ok\n", found);
		assertTrue(Modifier.isPublic(loadClassFromTempDir("TParser").getModifiers()));
		assertTrue(Modifier.isPublic(loadClassFromTempDir("TLexer").getModifiers()));
	}

	@Test
	public void testAccessLevelPackagePrivateAcrossAllGeneratedFiles() throws Exception {
		String[] variants = {
			"options { accessLevel=package; }",
			"options { accessLevel='package-private'; }",
			"options { accessLevel=''; }"
		};
		for (String opt : variants) {
			eraseTempDir();
			String grammar =
				"grammar T;\n" +
				opt + "\n" +
				"s : 'a' EOF ;\n";
			assertTrue("Failed for " + opt,
				rawGenerateAndBuildRecognizer("T.g4", grammar, "TParser", "TLexer", "-listener", "-visitor"));
			String[] generatedNames = {
				"TParser", "TLexer", "TListener", "TBaseListener", "TVisitor", "TBaseVisitor"
			};
			for (String clsName : generatedNames) {
				Class<?> cls = loadClassFromTempDir(clsName);
				int mods = cls.getModifiers();
				assertFalse(clsName + " must be package-private for " + opt, Modifier.isPublic(mods));
				assertFalse(clsName + " must not be private", Modifier.isPrivate(mods));
				assertFalse(clsName + " must not be protected", Modifier.isProtected(mods));
			}
			// Verify no stray leading whitespace on top-level declaration
			String parserSrc = new String(Utils.readFile(new File(tmpdir, "TParser.java").getPath()));
			assertTrue(parserSrc.contains("\nclass TParser extends Parser {"));
			String lexerSrc = new String(Utils.readFile(new File(tmpdir, "TLexer.java").getPath()));
			assertTrue(lexerSrc.contains("\nclass TLexer extends Lexer {"));
		}
	}

	@Test
	public void testAccessLevelCommandLineAndAbstractModifier() throws Exception {
		String grammar =
			"grammar T;\n" +
			"options { abstract=true; }\n" +
			"s : 'a' EOF ;\n";
		ErrorQueue eq = antlr("T.g4", grammar, false, "-listener", "-visitor", "-DaccessLevel=package");
		assertTrue(eq.errors.toString(), eq.errors.isEmpty());
		String parserSrc = new String(Utils.readFile(new File(tmpdir, "AbstractTParser.java").getPath()));
		assertTrue(parserSrc.contains("\nabstract class AbstractTParser extends Parser {"));
		String lexerSrc = new String(Utils.readFile(new File(tmpdir, "TLexer.java").getPath()));
		assertTrue(lexerSrc.contains("\nclass TLexer extends Lexer {"));
	}

	@Test
	public void testAccessLevelInvalidModifierReportsSingleErrorAndWritesNoFiles() throws Exception {
		String[] badValues = { "internal", "'private'", "'protected'" };
		for (String bad : badValues) {
			eraseTempDir();
			String grammar =
				"grammar T;\n" +
				"options { accessLevel=" + bad + "; }\n" +
				"s : 'a' EOF ;\n";
			ErrorQueue eq = antlr("T.g4", grammar, false, "-listener", "-visitor");
			assertEquals("Expected single error for " + bad + ", got: " + eq.errors, 1, eq.errors.size());
			assertEquals(ErrorType.INVALID_TARGET_OPTION_VALUE, eq.errors.get(0).getErrorType());
			assertFalse("Parser file must not be written on error", new File(tmpdir, "TParser.java").exists());
			assertFalse("Lexer file must not be written on error", new File(tmpdir, "TLexer.java").exists());
			assertFalse("Tokens file must not be written on error", new File(tmpdir, "T.tokens").exists());
			assertFalse("Lexer tokens file must not be written on error", new File(tmpdir, "TLexer.tokens").exists());
		}

		// Pure parser grammar with -listener -visitor exercises 5-file deduplication on one JavaTarget
		eraseTempDir();
		String pureParser =
			"parser grammar P;\n" +
			"options { accessLevel=internal; }\n" +
			"tokens { A }\n" +
			"s : A EOF ;\n";
		ErrorQueue parserEq = antlr("P.g4", pureParser, false, "-listener", "-visitor");
		assertEquals("Expected single deduplicated error across parser+listener+visitor, got: " + parserEq.errors,
			1, parserEq.errors.size());
		assertEquals(ErrorType.INVALID_TARGET_OPTION_VALUE, parserEq.errors.get(0).getErrorType());
		assertFalse(new File(tmpdir, "P.java").exists());
		assertFalse(new File(tmpdir, "PListener.java").exists());
		assertFalse(new File(tmpdir, "PVisitor.java").exists());
		assertFalse(new File(tmpdir, "P.tokens").exists());

		// CLI -DaccessLevel overrides valid grammar option and reports toolError once
		eraseTempDir();
		String validGrammar =
			"grammar T;\n" +
			"options { accessLevel='public'; }\n" +
			"s : 'a' EOF ;\n";
		ErrorQueue cliEq = antlr("T.g4", validGrammar, false, "-listener", "-visitor", "-DaccessLevel=internal");
		assertEquals("Expected single CLI error, got: " + cliEq.errors, 1, cliEq.errors.size());
		assertEquals(ErrorType.INVALID_TARGET_OPTION_VALUE, cliEq.errors.get(0).getErrorType());
		assertFalse(new File(tmpdir, "TParser.java").exists());
	}

	@Test
	public void testTargetBaseNormalizeAccessLevelPassthrough() throws Exception {
		Grammar g = new Grammar("grammar T; s : 'a' ;");
		g.tool.process(g, false);
		CodeGenerator gen = new CodeGenerator(g);
		Target customTarget = new Target(gen, "Custom") {
			@Override
			protected void appendUnicodeEscapedCodePoint(int codePoint, StringBuilder sb) {
				sb.appendCodePoint(codePoint);
			}

			@Override
			public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator generator, String literal, boolean addQuotes) {
				return literal;
			}

			@Override
			public String encodeIntAsCharEscape(int v) {
				return String.valueOf((char) v);
			}

			@Override
			protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(org.antlr.v4.tool.ast.GrammarAST idNode) {
				return false;
			}
		};
		assertEquals("internal", customTarget.normalizeAccessLevel(g, "internal"));
		assertNull(customTarget.normalizeAccessLevel(g, null));

		// Direct JavaTarget.normalizeAccessLevel edge cases: deduplication, null grammar, CLI-only error
		org.antlr.v4.codegen.target.JavaTarget jt = new org.antlr.v4.codegen.target.JavaTarget(gen);
		assertEquals("public ", jt.normalizeAccessLevel(null, "  public  "));
		assertEquals("", jt.normalizeAccessLevel(null, "   "));
		assertEquals("public ", jt.normalizeAccessLevel(null, "internal"));
		int errsBefore = g.tool.errMgr.getNumErrors();
		assertEquals("public ", jt.normalizeAccessLevel(g, "internal"));
		assertEquals(errsBefore + 1, g.tool.errMgr.getNumErrors());
		// Second invalid call on same JavaTarget is deduplicated
		assertEquals("public ", jt.normalizeAccessLevel(g, "private"));
		assertEquals(errsBefore + 1, g.tool.errMgr.getNumErrors());

		// RuleFunction.fillNamedActions with null r.exceptions
		org.antlr.v4.codegen.ParserFactory pf = new org.antlr.v4.codegen.ParserFactory(gen);
		pf.setController(new org.antlr.v4.codegen.OutputModelController(pf));
		org.antlr.v4.tool.Rule sRule = g.getRule("s");
		sRule.exceptions = null;
		org.antlr.v4.codegen.model.RuleFunction rf = new org.antlr.v4.codegen.model.RuleFunction(pf, sRule);
		rf.fillNamedActions(pf, sRule);
		assertNull(rf.exceptions);
	}

	// -------------------------------------------------------------------------
	// E2.2: catch / finally preservation on left-recursive and @leftfactor rules
	// -------------------------------------------------------------------------

	@Test
	public void testLeftRecursiveRuleCustomCatchAndFinally() throws Exception {
		String grammar =
			"grammar T;\n" +
			"s : e EOF ;\n" +
			"e\n" +
			"  : e '+' e #Add\n" +
			"  | ID      #Id\n" +
			"  | INT     #Int\n" +
			"  ;\n" +
			"  catch [RecognitionException re] { System.out.println(\"caught-lr\"); }\n" +
			"  finally { System.out.println(\"finally-lr\"); }\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";

		String okOut = execParser("T.g4", grammar, "TParser", "TLexer", "s", "a + b", false);
		assertEquals("finally-lr\nfinally-lr\n", okOut);

		// '+' cannot start primary (ID | INT) -> NoViableAltException triggers custom catch + finally
		String errOut = execParser("T.g4", grammar, "TParser", "TLexer", "s", "+", false);
		assertTrue("Expected custom catch output, got: " + errOut, errOut.contains("caught-lr"));
		assertTrue("Expected finally output, got: " + errOut, errOut.contains("finally-lr"));

		// Verify $local, $retval, $ctx, multiple catch clauses, and baseContext + catch work cleanly
		eraseTempDir();
		String attrCatchGrammar =
			"grammar T;\n" +
			"s : e EOF ;\n" +
			"e returns [int v] locals [int tag = 7]\n" +
			"  : e '+' e\n" +
			"  | ID ID { $v = 1; }\n" +
			"  | INT INT { $v = 2; }\n" +
			"  ;\n" +
			"  catch [InputMismatchException ime] { $v = $tag; System.out.println(\"ime=\" + $v + \":\" + ($ctx != null)); }\n" +
			"  catch [RecognitionException re] { System.out.println(\"other\"); }\n" +
			"  finally { System.out.println(\"done=\" + $v); }\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		String attrOut = execParser("T.g4", attrCatchGrammar, "TParser", "TLexer", "s", "+", false);
		assertTrue("Expected ime=7:true, got: " + attrOut, attrOut.contains("ime=7:true"));
		assertTrue("Expected done=7, got: " + attrOut, attrOut.contains("done=7"));

		// baseContext rule with catch + finally must not recurse infinitely in RuleFunction
		eraseTempDir();
		String baseCtxGrammar =
			"grammar T;\n" +
			"s : alias EOF ;\n" +
			"alias options { baseContext=base; } : ('p' 'p' | 'r' 'r') ;\n" +
			"  catch [RecognitionException re] { System.out.println(\"caught-alias:\" + ($ctx != null)); }\n" +
			"  finally { System.out.println(\"finally-alias\"); }\n" +
			"base : ('p' 'p' | 'r' 'r') ;\n" +
			"  catch [RecognitionException re] { System.out.println(\"caught-base\"); }\n" +
			"  finally { System.out.println(\"finally-base\"); }\n" +
			"Z : 'z' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		String baseCtxOut = execParser("T.g4", baseCtxGrammar, "TParser", "TLexer", "s", "z", false);
		assertTrue("Expected caught-alias:true, got: " + baseCtxOut, baseCtxOut.contains("caught-alias:true"));
		assertTrue("Expected finally-alias, got: " + baseCtxOut, baseCtxOut.contains("finally-alias"));
	}

	@Test
	public void testLeftFactoredAndUnfactoredRuleCustomCatchAndFinally() throws Exception {
		String grammar =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a} : b '1' | a '2' ;\n" +
			"b : a 'k' ('p' 'p' | 'r' 'r') | 'w' ('q' 'q' | 't' 't') ;\n" +
			"  catch [RecognitionException re] { System.out.println(\"caught-b\"); }\n" +
			"  finally { System.out.println(\"finally-b\"); }\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";

		// Valid factored path (b$lf$a)
		String lfOk = execParser("T.g4", grammar, "TParser", "TLexer", "s", "a k p p 1", false);
		assertEquals("finally-b\n", lfOk);

		// Valid unfactored path (b$nolf$a)
		String nolfOk = execParser("T.g4", grammar, "TParser", "TLexer", "s", "w q q 1", false);
		assertEquals("finally-b\n", nolfOk);

		// Multi-alt mismatch inside b$lf$a triggers custom catch + finally
		String lfErr = execParser("T.g4", grammar, "TParser", "TLexer", "s", "a k 1", false);
		assertTrue("Expected caught-b on factored variant, got: " + lfErr, lfErr.contains("caught-b"));
		assertTrue("Expected finally-b on factored variant, got: " + lfErr, lfErr.contains("finally-b"));

		// Multi-alt mismatch inside b$nolf$a triggers custom catch + finally
		String nolfErr = execParser("T.g4", grammar, "TParser", "TLexer", "s", "w 1", false);
		assertTrue("Expected caught-b on unfactored variant, got: " + nolfErr, nolfErr.contains("caught-b"));
		assertTrue("Expected finally-b on unfactored variant, got: " + nolfErr, nolfErr.contains("finally-b"));

		// Verify generated b, b$lf$a, and b$nolf$a all contain the custom catch clause
		String parserSrc = new String(Utils.readFile(new File(tmpdir, "TParser.java").getPath()));
		int firstCatch = parserSrc.indexOf("caught-b");
		int secondCatch = parserSrc.indexOf("caught-b", firstCatch + 1);
		int thirdCatch = parserSrc.indexOf("caught-b", secondCatch + 1);
		assertTrue("Expected custom catch in b, b$lf$a, and b$nolf$a", firstCatch >= 0 && secondCatch > firstCatch && thirdCatch > secondCatch);
	}

	// -------------------------------------------------------------------------
	// E2.3: ANTLRMessage 0-arg rendering without ST undefined-attribute error
	// -------------------------------------------------------------------------

	@Test
	public void testANTLRMessageZeroArgsRendersWithoutSTErrors() {
		ANTLRMessage msg = new ANTLRMessage(ErrorType.INTERNAL_ERROR);
		ST st = msg.getMessageTemplate(false);
		final List<STMessage> stErrors = new ArrayList<STMessage>();
		String rendered = st.render();
		assertNotNull(rendered);
		// Also render via explicit listener to prove zero ST attribute errors
		st.write(new org.stringtemplate.v4.AutoIndentWriter(new java.io.StringWriter()), new STErrorListener() {
			@Override public void compileTimeError(STMessage m) { stErrors.add(m); }
			@Override public void runTimeError(STMessage m) { stErrors.add(m); }
			@Override public void IOError(STMessage m) { stErrors.add(m); }
			@Override public void internalError(STMessage m) { stErrors.add(m); }
		});
		assertTrue("Unexpected ST errors: " + stErrors, stErrors.isEmpty());
	}

	// -------------------------------------------------------------------------
	// E2.4: @leftfactor soundness and ATNDeserializer FOLLOW return edges
	// -------------------------------------------------------------------------

	@Test
	public void testLeftFactorFollowReturnEdgePreservedInSllAndLL() throws Exception {
		String grammar =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a} : b '1' | a '2' ;\n" +
			"b : a c | 'w' ;\n" +
			"c : '1' 'x' | ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";

		assertGrammarAcceptsAndRejects(grammar, "s",
			Arrays.asList("a 1", "a 1 x 1", "a 2", "w 1"),
			Arrays.asList("a 1 x", "a 3", "w 2", ""));
	}

	@Test
	public void testLeftFactorPartialFactoredVariantDoesNotCorruptUncombinedAlts() throws Exception {
		String grammar =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a} : b 'x' | 'z' ;\n" +
			"b : a '1' 'p' | a '2' 'q' | 'w' ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";

		assertGrammarAcceptsAndRejects(grammar, "s",
			Arrays.asList("a 1 p x", "a 2 q x", "w x", "z"),
			Arrays.asList("a 1 q x", "a 2 p x", "a 1 x", "a 2 x"));
	}

	@Test
	public void testLeftFactorCombiningWithBlockChildSuffixesPreservesExactLanguage() throws Exception {
		String grammar1 =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a} : a ('1' | '2') 'x' | a '3' ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertGrammarAcceptsAndRejects(grammar1, "s",
			Arrays.asList("a 1 x", "a 2 x", "a 3"),
			Arrays.asList("a 3 x", "a 1", "a 2"));

		eraseTempDir();
		String grammar2 =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a} : a '1' | a ('2' | '3') ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertGrammarAcceptsAndRejects(grammar2, "s",
			Arrays.asList("a 1", "a 2", "a 3"),
			Arrays.asList("a 4", "a"));
	}

	@Test
	public void testLeftFactorNestedBlocksOptionsAndNoSilentDropInvariant() throws Exception {
		// Two-level nested block
		String nested2 =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a} : ((a '1' | 'w') 'p') | a '2' ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertGrammarAcceptsAndRejects(nested2, "s",
			Arrays.asList("a 1 p", "w p", "a 2"),
			Arrays.asList("a 2 p", "w", "a 1"));

		// Nested block with options { sll=true; }: cannot hoist past options -> must NOT drop a '1' 'p'!
		eraseTempDir();
		String nestedWithOptions =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a} : (options { sll=true; } : a '1' | 'w') 'p' | a '2' ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertGrammarAcceptsAndRejects(nestedWithOptions, "s",
			Arrays.asList("a 1 p", "w p", "a 2"),
			Arrays.asList("a 2 p", "w"));

		// Top-level block with leading options { sll=true; } preserved across rewrite
		eraseTempDir();
		String topLevelOptions =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a}\n" +
			"  : (options { sll=true; } : a '1' | a '2')\n" +
			"  ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertGrammarAcceptsAndRejects(topLevelOptions, "s",
			Arrays.asList("a 1", "a 2"),
			Arrays.asList("a 3", "1"));

		// Multi-alt nested block inside variant rule b$lf$a (includeFactoredElement == false)
		eraseTempDir();
		String variantMultiAltBlock =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a} : b 'x' | 'z' ;\n" +
			"b : (a '1' | a '2') 'p' | 'w' ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertGrammarAcceptsAndRejects(variantMultiAltBlock, "s",
			Arrays.asList("a 1 p x", "a 2 p x", "w x", "z"),
			Arrays.asList("a 3 p x", "a 1 x"));

		// Non-adjacent factored alts inside nested block under PARTIAL_FACTORED
		eraseTempDir();
		String nonAdjacentNested =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a} : (a '1' | 'w' | a '2') 'p' | a '3' ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertGrammarAcceptsAndRejects(nonAdjacentNested, "s",
			Arrays.asList("a 1 p", "a 2 p", "w p", "a 3"),
			Arrays.asList("a 3 p", "w"));
	}

	@Test
	public void testLeftFactorPreservesAltLabelsLabeledElementsPositiveClosureAndInnerBlock() throws Exception {
		// #AltLabel preservation: must not merge labeled outer alternatives AND must instantiate concrete FirstContext/SecondContext
		String altLabels =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a}\n" +
			"  : a '1' #First\n" +
			"  | a '2' #Second\n" +
			"  ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertGrammarAcceptsAndRejects(altLabels, "s",
			Arrays.asList("a 1", "a 2"),
			Arrays.asList("a 3"));
		URLClassLoader altLoader = new URLClassLoader(
			new URL[] { new File(tmpdir).toURI().toURL() }, getClass().getClassLoader());
		try {
			Class<? extends Lexer> lc = altLoader.loadClass("TLexer").asSubclass(Lexer.class);
			Class<? extends Parser> pc = altLoader.loadClass("TParser").asSubclass(Parser.class);
			Parser p1 = pc.getConstructor(TokenStream.class).newInstance(
				new CommonTokenStream(lc.getConstructor(org.antlr.v4.runtime.CharStream.class).newInstance(CharStreams.fromString("a 1"))));
			RuleContext s1 = (RuleContext) pc.getMethod("s").invoke(p1);
			assertEquals("FirstContext", s1.getChild(0).getClass().getSimpleName());
			Parser p2 = pc.getConstructor(TokenStream.class).newInstance(
				new CommonTokenStream(lc.getConstructor(org.antlr.v4.runtime.CharStream.class).newInstance(CharStreams.fromString("a 2"))));
			RuleContext s2 = (RuleContext) pc.getMethod("s").invoke(p2);
			assertEquals("SecondContext", s2.getChild(0).getClass().getSimpleName());
		}
		finally {
			altLoader.close();
		}

		// Labeled elements (x=a and x='w') are never dropped
		eraseTempDir();
		String labeledElems =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a}\n" +
			"  : x=a '1'\n" +
			"  | a '2'\n" +
			"  | y='w'\n" +
			"  ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertGrammarAcceptsAndRejects(labeledElems, "s",
			Arrays.asList("a 1", "a 2", "w"),
			Arrays.asList("a 3", "z"));

		// Positive closure a+ and optional a? and closure a*
		eraseTempDir();
		String quantifiers =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a}\n" +
			"  : a+ '1'\n" +
			"  | a? '2'\n" +
			"  | a* '3'\n" +
			"  ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertGrammarAcceptsAndRejects(quantifiers, "s",
			Arrays.asList("a 1", "a a 1", "2", "a 2", "3", "a 3", "a a 3"),
			Arrays.asList("1", "a a 2"));

		// Inner block factoring when outer block has 0 factored alts
		eraseTempDir();
		String innerBlockOnly =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a} : 'x' (a '1' | a '2') ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertGrammarAcceptsAndRejects(innerBlockOnly, "s",
			Arrays.asList("x a 1", "x a 2"),
			Arrays.asList("x a 3", "a 1"));

		// Repeated calls to same helper rule b (exercises variantCache hit) + fully factored helper c + LR factored rule
		eraseTempDir();
		String repeatedAndLr =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a}\n" +
			"  : b '1'\n" +
			"  | b '2'\n" +
			"  | c '3'\n" +
			"  ;\n" +
			"b : a 'p' | 'w' ;\n" +
			"c : a 'q' ;\n" +
			"a : a '+' 'x' | 'x' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertGrammarAcceptsAndRejects(repeatedAndLr, "s",
			Arrays.asList("x p 1", "x + x p 2", "w 1", "w 2", "x q 3"),
			Arrays.asList("x q 1", "w 3"));
	}

	@Test
	public void testLeftFactorValidationCyclesAndErrorHandling() throws Exception {
		// Missing factored rule emits UNDEFINED_RULE_REF up front (with whitespace trimming)
		String missingTarget =
			"grammar T;\n" +
			"r @leftfactor{ missing } : 'a' | 'b' ;\n";
		ErrorQueue eqMissing = antlr("T.g4", missingTarget, false);
		assertTrue("Expected UNDEFINED_RULE_REF, got: " + eqMissing.errors,
			hasErrorType(eqMissing, ErrorType.UNDEFINED_RULE_REF));

		// Empty @leftfactor{} and @leftfactor{ , } are harmless no-ops
		eraseTempDir();
		ErrorQueue eqBlank = antlr("T.g4", "grammar T;\nr @leftfactor{} : 'a' | 'b' ;\n", false);
		assertTrue(eqBlank.errors.toString(), eqBlank.errors.isEmpty());

		eraseTempDir();
		String emptyAction =
			"grammar T;\n" +
			"r @leftfactor{ , } : 'a' | 'b' ;\n";
		ErrorQueue eqEmpty = antlr("T.g4", emptyAction, false);
		assertTrue(eqEmpty.errors.toString(), eqEmpty.errors.isEmpty());

		// Empty suffix combine (a | a '1') + positive closure on rule ref (b+) + FINE logging + idempotent second pass
		eraseTempDir();
		java.util.logging.Logger lfLogger = java.util.logging.Logger.getLogger(LeftFactoringRuleTransformer.class.getName());
		java.util.logging.Level prevLevel = lfLogger.getLevel();
		lfLogger.setLevel(java.util.logging.Level.FINE);
		try {
			String emptyTailAndPlus =
				"grammar T;\n" +
				"s : r EOF ;\n" +
				"r @leftfactor{a}\n" +
				"  : a\n" +
				"  | a '1'\n" +
				"  | b+ '2'\n" +
				"  ;\n" +
				"b : a 'p' ;\n" +
				"a : 'a' ;\n" +
				"WS : [ \\t\\r\\n]+ -> skip ;\n";
			assertGrammarAcceptsAndRejects(emptyTailAndPlus, "s",
				Arrays.asList("a", "a 1", "a p 2", "a p a p 2"),
				Arrays.asList("a 2", "1"));
		}
		finally {
			lfLogger.setLevel(prevLevel);
		}

		// Direct LeftFactoringRuleTransformer edge cases: undefined rule ref inside alt,
		// idempotent re-run when variant already exists, null-text action, unknown AST element type.
		Grammar undefDirect = new Grammar("grammar T;\nr @leftfactor{a} : a '1' | missingRule '2' ;\na : 'a' ;\n");
		org.antlr.v4.semantics.RuleCollector rc = new org.antlr.v4.semantics.RuleCollector(undefDirect);
		rc.process(undefDirect.ast);
		new LeftFactoringRuleTransformer(undefDirect.ast, rc.rules, undefDirect).translateLeftFactoredRules();
		assertNotNull(rc.rules.get("r"));

		Grammar idempotentG = new Grammar("grammar T;\nr @leftfactor{a} : b '1' | a '2' ;\nb : a 'p' | 'w' ;\na : 'a' ;\n");
		LeftFactoringRuleTransformer secondPass = new LeftFactoringRuleTransformer(idempotentG.ast, idempotentG.rules, idempotentG);
		secondPass.translateLeftFactoredRules();
		assertNotNull(idempotentG.getRule("b$lf$a"));

		// Direct protected method edge cases: null action text & unknown AST element
		org.antlr.v4.tool.ast.ActionAST nullTextAction = new org.antlr.v4.tool.ast.ActionAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ACTION, null));
		idempotentG.getRule("r").namedActions.put(LeftFactoringRuleTransformer.LEFTFACTOR, nullTextAction);
		secondPass.translateLeftFactoredRules();

		// Subclass probe for unknown AST element type and labeled element without rule ancestor
		LeftFactoringRuleTransformer probe = new LeftFactoringRuleTransformer(idempotentG.ast, idempotentG.rules, idempotentG) {
			void checkEdgeCases() {
				org.antlr.v4.tool.ast.GrammarAST unknown = new org.antlr.v4.tool.ast.GrammarAST(
					new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.LEXER, "lexer"));
				assertNull(translateLeftFactoredElement(unknown, "a", false, DecisionFactorMode.PARTIAL_FACTORED, true));
				// Attached labeled element with RuleAST ancestor vs detached without currentRuleName
				org.antlr.v4.tool.ast.GrammarAST assign = new org.antlr.v4.tool.ast.GrammarAST(
					new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ASSIGN, "="));
				assign.addChild(new org.antlr.v4.tool.ast.GrammarAST(
					new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "x")));
				assign.addChild(new org.antlr.v4.tool.ast.RuleRefAST(
					new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.RULE_REF, "a")));
				assertNull(translateLeftFactoredElement(assign, "a", false, DecisionFactorMode.PARTIAL_FACTORED, true));
			}
		};
		probe.translateLeftFactoredRules();
		try {
			probe.getClass().getDeclaredMethod("checkEdgeCases").invoke(probe);
		}
		catch (Exception ex) {
			throw new AssertionError(ex);
		}

		// Mutual left-edge cycle under @leftfactor terminates without SOE and reports LEFT_RECURSION_CYCLES
		eraseTempDir();
		String mutualCycle =
			"grammar T;\n" +
			"r @leftfactor{a} : b 'x' | a 'y' ;\n" +
			"b : c '1' | 'w' ;\n" +
			"c : b '2' | a '3' ;\n" +
			"a : 'a' ;\n";
		ErrorQueue eqCycle = antlr("T.g4", mutualCycle, false);
		assertTrue("Expected LEFT_RECURSION_CYCLES, got: " + eqCycle.errors,
			hasErrorType(eqCycle, ErrorType.LEFT_RECURSION_CYCLES));

		// Undefined rule ref inside an alternative is preserved so SymbolChecks reports UNDEFINED_RULE_REF
		eraseTempDir();
		String undefRefInAlt =
			"grammar T;\n" +
			"r @leftfactor{a} : a '1' | missingRule '2' ;\n" +
			"a : 'a' ;\n";
		ErrorQueue eqUndefAlt = antlr("T.g4", undefRefInAlt, false);
		assertTrue("Expected UNDEFINED_RULE_REF, got: " + eqUndefAlt.errors,
			hasErrorType(eqUndefAlt, ErrorType.UNDEFINED_RULE_REF));

		// Chained @leftfactor{a, b} fails fast with UnsupportedOperationException
		try {
			new Grammar("grammar T;\nr @leftfactor{a, b} : a '1' | b '2' ;\na : 'a' ;\nb : 'b' ;\n");
			fail("Expected UnsupportedOperationException for chained @leftfactor");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("Chained left factoring"));
		}

		// Left-factoring a rule with parameters throws UnsupportedOperationException (indirect AND direct refs)
		try {
			new Grammar("grammar T;\nr @leftfactor{a} : b '1' | a[1] '2' ;\nb : a[1] 'p' ;\na[int x] : 'a' ;\n");
			fail("Expected UnsupportedOperationException for indirect parameterized factored rule");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("arguments"));
		}
		try {
			new Grammar("grammar T;\nr @leftfactor{a} : a[1] '1' | a[2] '2' ;\na[int x] : 'a' ;\n");
			fail("Expected UnsupportedOperationException for direct parameterized factored rule");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("arguments"));
		}

		// Direct guard checks on DecisionFactorMode invariants and duplicate variant registration
		final Grammar simpleG = new Grammar("grammar T;\nr @leftfactor{a} : b '1' | a '2' ;\nb : a 'p' | 'w' ;\na : 'a' ;\n");
		LeftFactoringRuleTransformer guardProbe = new LeftFactoringRuleTransformer(simpleG.ast, simpleG.rules, simpleG) {
			void checkGuards() {
				org.antlr.v4.tool.ast.GrammarAST blk = (org.antlr.v4.tool.ast.GrammarAST) simpleG.getRule("b").ast.getFirstChildWithType(org.antlr.v4.parse.ANTLRParser.BLOCK);
				try {
					translateLeftFactoredDecision(blk, "a", false, DecisionFactorMode.PARTIAL_UNFACTORED, true);
					fail("Expected IllegalArgumentException");
				}
				catch (IllegalArgumentException expected) {
					assertNotNull(expected.getMessage());
				}
				try {
					translateLeftFactoredDecision(blk, "a", false, DecisionFactorMode.COMBINED_FACTOR, false);
					fail("Expected IllegalArgumentException");
				}
				catch (IllegalArgumentException expected) {
					assertNotNull(expected.getMessage());
				}
				// Re-creating already-registered variant hits _g.getRule(variantName) != null idempotently
				assertEquals(RuleVariants.PARTIALLY_FACTORED, createLeftFactoredRuleVariant(simpleG.getRule("b"), "a"));
			}
		};
		try {
			guardProbe.getClass().getDeclaredMethod("checkGuards").invoke(guardProbe);
		}
		catch (Exception ex) {
			throw new AssertionError(ex);
		}
	}

	@Test
	public void testLeftFactorReviewBoardSoundnessRegressions() throws Exception {
		// B1: FULL_FACTOR must not drop unfactored alts of a PARTIALLY_FACTORED transitive helper rule
		String b1 =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a} : b 'x' | a 'y' ;\n" +
			"b : c 'p' ;\n" +
			"c : a '1' | 'w' ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertGrammarAcceptsAndRejects(b1, "s",
			Arrays.asList("a 1 p x", "w p x", "a y"),
			Arrays.asList("w x", "a 1 x", "w p y"));

		// B2: Terminal SET ('w' | 'z') must not crash or be silently dropped in helper rules or nested blocks
		eraseTempDir();
		String b2Helper =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a} : b 'x' | a 'y' ;\n" +
			"b : a '1' | ('w' | 'z') '2' ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertGrammarAcceptsAndRejects(b2Helper, "s",
			Arrays.asList("a 1 x", "w 2 x", "z 2 x", "a y"),
			Arrays.asList("w x", "z x", "a 2 x"));

		eraseTempDir();
		String b2Nested =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a} : (a '1' | ('w' | 'z') '2') 'p' | a '3' ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertGrammarAcceptsAndRejects(b2Nested, "s",
			Arrays.asList("a 1 p", "w 2 p", "z 2 p", "a 3"),
			Arrays.asList("w p", "z p", "a 3 p"));

		// B3: a+ '1' and (a | 'w') '1' inside helper rules must not emit invalid (ALT EPSILON ...) crashing ATNBuilder
		eraseTempDir();
		String b3Plus =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a} : b 'x' | a 'y' ;\n" +
			"b : a+ '1' ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertGrammarAcceptsAndRejects(b3Plus, "s",
			Arrays.asList("a 1 x", "a a 1 x", "a a a 1 x", "a y"),
			Arrays.asList("1 x", "a x", "a 1 y"));

		eraseTempDir();
		String b3Block =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a} : b 'x' | a 'y' ;\n" +
			"b : (a | 'w') '1' ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertGrammarAcceptsAndRejects(b3Block, "s",
			Arrays.asList("a 1 x", "w 1 x", "a y"),
			Arrays.asList("1 x", "a x", "w x"));

		// B4: 2-level nested block containing inner options { sll=true; } must not silently drop a '1' 'q' 'p'
		eraseTempDir();
		String b4 =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a} : ((options { sll=true; } : a '1' | 'w') 'q' | a '2') 'p' | a '3' ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertGrammarAcceptsAndRejects(b4, "s",
			Arrays.asList("a 1 q p", "w q p", "a 2 p", "a 3"),
			Arrays.asList("a 3 p", "w p", "a 1 p"));

		// M3: Non-greedy a+? must stay non-greedy (a a*?) rather than becoming greedy a a*
		eraseTempDir();
		String m3 =
			"grammar T;\n" +
			"s : r EOF ;\n" +
			"r @leftfactor{a} : a+? 'a' | a 'b' ;\n" +
			"a : 'a' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertGrammarAcceptsAndRejects(m3, "s",
			Arrays.asList("a a", "a a a", "a b"),
			Arrays.asList("a", "b"));
	}

	private static boolean hasErrorType(ErrorQueue eq, ErrorType type) {
		for (ANTLRMessage msg : eq.errors) {
			if (msg.getErrorType() == type) {
				return true;
			}
		}
		return false;
	}

	private void assertGrammarAcceptsAndRejects(
		String grammar,
		String startRule,
		List<String> validInputs,
		List<String> invalidInputs) throws Exception
	{
		assertTrue("Grammar failed to generate/compile",
			rawGenerateAndBuildRecognizer("T.g4", grammar, "TParser", "TLexer"));
		URLClassLoader loader = new URLClassLoader(
			new URL[] { new File(tmpdir).toURI().toURL() },
			getClass().getClassLoader());
		try {
			Class<? extends Lexer> lexerClass = loader.loadClass("TLexer").asSubclass(Lexer.class);
			Class<? extends Parser> parserClass = loader.loadClass("TParser").asSubclass(Parser.class);
			Constructor<? extends Lexer> lexerCtor = lexerClass.getConstructor(org.antlr.v4.runtime.CharStream.class);
			Constructor<? extends Parser> parserCtor = parserClass.getConstructor(TokenStream.class);
			Method startMethod = parserClass.getMethod(startRule);

			PredictionMode[] modes = { PredictionMode.SLL, PredictionMode.LL };
			for (PredictionMode mode : modes) {
				for (String input : validInputs) {
					int errors = parseAndCountErrors(lexerCtor, parserCtor, startMethod, input, mode);
					assertEquals("Expected 0 errors in " + mode + " for valid input '" + input + "'", 0, errors);
				}
				for (String input : invalidInputs) {
					int errors = parseAndCountErrors(lexerCtor, parserCtor, startMethod, input, mode);
					assertTrue("Expected >0 errors in " + mode + " for invalid input '" + input + "'", errors > 0);
				}
			}
		}
		finally {
			loader.close();
		}
	}

	private static int parseAndCountErrors(
		Constructor<? extends Lexer> lexerCtor,
		Constructor<? extends Parser> parserCtor,
		Method startMethod,
		String input,
		PredictionMode mode) throws Exception
	{
		Lexer lexer = lexerCtor.newInstance(CharStreams.fromString(input));
		lexer.removeErrorListeners();
		CommonTokenStream tokens = new CommonTokenStream(lexer);
		Parser parser = parserCtor.newInstance(tokens);
		parser.removeErrorListeners();
		parser.getInterpreter().setPredictionMode(mode);
		RuleContext ctx = (RuleContext) startMethod.invoke(parser);
		assertNotNull(ctx);
		return parser.getNumberOfSyntaxErrors();
	}
}
