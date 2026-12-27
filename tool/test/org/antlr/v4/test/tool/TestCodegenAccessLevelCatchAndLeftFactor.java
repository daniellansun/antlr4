/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.analysis.LeftFactoringRuleTransformer;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.CodegenTestSupport.MinimalTarget;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.semantics.RuleCollector;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.junit.Test;
import org.stringtemplate.v4.AutoIndentWriter;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STErrorListener;
import org.stringtemplate.v4.misc.STMessage;

import java.io.File;
import java.io.StringWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.antlr.v4.codegen.CodegenTestSupport.ast;
import static org.antlr.v4.codegen.CodegenTestSupport.readUtf8;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end and unit tests for {@code accessLevel} normalization/wiring,
 * custom {@code catch}/{@code finally} preservation on rewritten rules,
 * zero-arg {@link ANTLRMessage} rendering, and {@code @leftfactor} soundness
 * and validation invariants.
 */
public class TestCodegenAccessLevelCatchAndLeftFactor extends BaseTest {

	@Test
	public void testAccessLevelPublicPackagePrivateCliAbstractInvalidAndBaseTarget() throws Exception {
		String[] allNames = {"TParser", "TLexer", "TListener", "TBaseListener", "TVisitor", "TBaseVisitor"};
		assertTrue(rawGenerateAndBuildRecognizer("T.g4", "grammar T; s : 'a' EOF ;", "TParser", "TLexer", "-listener", "-visitor"));
		for (String n : allNames) assertTrue(Modifier.isPublic(loadClassFromTempDir(n).getModifiers()));

		eraseTempDir();
		assertEquals("ok\n", execParser("T.g4", "grammar T; options { accessLevel='public'; } s : 'a' {System.out.println(\"ok\");} EOF ;",
			"TParser", "TLexer", "s", "a", false));
		assertTrue(Modifier.isPublic(loadClassFromTempDir("TParser").getModifiers()) && Modifier.isPublic(loadClassFromTempDir("TLexer").getModifiers()));

		for (String opt : new String[]{"options { accessLevel=package; }", "options { accessLevel='package-private'; }", "options { accessLevel=''; }"}) {
			eraseTempDir();
			assertTrue(rawGenerateAndBuildRecognizer("T.g4", "grammar T;\n" + opt + "\ns : 'a' EOF ;", "TParser", "TLexer", "-listener", "-visitor"));
			for (String n : allNames) {
				int m = loadClassFromTempDir(n).getModifiers();
				assertFalse(Modifier.isPublic(m) || Modifier.isPrivate(m) || Modifier.isProtected(m));
			}
			assertTrue(readUtf8(new File(tmpdir, "TParser.java")).contains("\nclass TParser extends Parser {"));
			assertTrue(readUtf8(new File(tmpdir, "TLexer.java")).contains("\nclass TLexer extends Lexer {"));
		}

		eraseTempDir();
		ErrorQueue absEq = antlr("T.g4", "grammar T; options { abstract=true; } s : 'a' EOF ;", false, "-listener", "-visitor", "-DaccessLevel=package");
		assertTrue(absEq.errors.isEmpty());
		assertTrue(readUtf8(new File(tmpdir, "AbstractTParser.java")).contains("\nabstract class AbstractTParser extends Parser {"));
		assertTrue(readUtf8(new File(tmpdir, "TLexer.java")).contains("\nclass TLexer extends Lexer {"));

		for (String bad : new String[]{"internal", "'private'", "'protected'"}) {
			eraseTempDir();
			ErrorQueue eq = antlr("T.g4", "grammar T; options { accessLevel=" + bad + "; } s : 'a' EOF ;", false, "-listener", "-visitor");
			assertTrue(eq.errors.size() == 1 && eq.errors.get(0).getErrorType() == ErrorType.INVALID_TARGET_OPTION_VALUE);
			for (String f : new String[]{"TParser.java", "TLexer.java", "T.tokens", "TLexer.tokens"}) {
				assertFalse(new File(tmpdir, f).exists());
			}
		}

		eraseTempDir();
		ErrorQueue pEq = antlr("P.g4", "parser grammar P; options { accessLevel=internal; } tokens { A } s : A EOF ;", false, "-listener", "-visitor");
		assertTrue(pEq.errors.size() == 1 && pEq.errors.get(0).getErrorType() == ErrorType.INVALID_TARGET_OPTION_VALUE
			&& !new File(tmpdir, "P.java").exists() && !new File(tmpdir, "PListener.java").exists() && !new File(tmpdir, "P.tokens").exists());

		eraseTempDir();
		ErrorQueue cliEq = antlr("T.g4", "grammar T; options { accessLevel='public'; } s : 'a' EOF ;", false, "-listener", "-visitor", "-DaccessLevel=internal");
		assertTrue(cliEq.errors.size() == 1 && cliEq.errors.get(0).getErrorType() == ErrorType.INVALID_TARGET_OPTION_VALUE
			&& !new File(tmpdir, "TParser.java").exists());

		// Base Target passthrough, JavaTarget edge trimming/dedup, and RuleFunction.fillNamedActions(null exceptions)
		Grammar g = new Grammar("grammar T; s : 'a' ;");
		g.tool.process(g, false);
		CodeGenerator gen = new CodeGenerator(g);
		Target custom = new MinimalTarget(gen, "Custom");
		assertEquals("internal", custom.normalizeAccessLevel(g, "internal"));
		assertNull(custom.normalizeAccessLevel(g, null));
		JavaTarget jt = new JavaTarget(gen);
		assertEquals("public ", jt.normalizeAccessLevel(null, "  public  "));
		assertEquals("", jt.normalizeAccessLevel(null, "   "));
		assertEquals("public ", jt.normalizeAccessLevel(null, "internal"));
		int before = g.tool.errMgr.getNumErrors();
		assertEquals("public ", jt.normalizeAccessLevel(g, "internal"));
		assertEquals("public ", jt.normalizeAccessLevel(g, "private"));
		assertEquals(before + 1, g.tool.errMgr.getNumErrors());

		ParserFactory pf = new ParserFactory(gen);
		pf.setController(new OutputModelController(pf));
		Rule sRule = g.getRule("s");
		sRule.exceptions = null;
		RuleFunction rf = new RuleFunction(pf, sRule);
		rf.fillNamedActions(pf, sRule);
		assertNull(rf.exceptions);
	}

	@Test
	public void testRewrittenRuleCatchFinallyAndZeroArgANTLRMessage() throws Exception {
		// 1. Left-recursive rule custom catch + finally
		String lrG =
			"grammar T;\ns : e EOF ;\ne : e '+' e #Add | ID #Id | INT #Int ;\n" +
			"  catch [RecognitionException re] { System.out.println(\"caught-lr\"); }\n" +
			"  finally { System.out.println(\"finally-lr\"); }\nID:[a-z]+; INT:[0-9]+; WS:[ \\t\\r\\n]+ -> skip;";
		assertEquals("finally-lr\nfinally-lr\n", execParser("T.g4", lrG, "TParser", "TLexer", "s", "a + b", false));
		String lrErr = execParser("T.g4", lrG, "TParser", "TLexer", "s", "+", false);
		assertTrue(lrErr.contains("caught-lr") && lrErr.contains("finally-lr"));

		eraseTempDir();
		String attrCatchG =
			"grammar T;\ns : e EOF ;\ne returns [int v] locals [int tag = 7] : e '+' e | ID ID { $v = 1; } | INT INT { $v = 2; } ;\n" +
			"  catch [InputMismatchException ime] { $v = $tag; System.out.println(\"ime=\" + $v + \":\" + ($ctx != null)); }\n" +
			"  catch [RecognitionException re] { System.out.println(\"other\"); }\n" +
			"  finally { System.out.println(\"done=\" + $v); }\nID:[a-z]+; INT:[0-9]+; WS:[ \\t\\r\\n]+ -> skip;";
		String attrOut = execParser("T.g4", attrCatchG, "TParser", "TLexer", "s", "+", false);
		assertTrue(attrOut.contains("ime=7:true") && attrOut.contains("done=7"));

		eraseTempDir();
		String baseCtxG =
			"grammar T;\ns : alias EOF ;\nalias options { baseContext=base; } : ('p' 'p' | 'r' 'r') ;\n" +
			"  catch [RecognitionException re] { System.out.println(\"caught-alias:\" + ($ctx != null)); }\n  finally { System.out.println(\"finally-alias\"); }\n" +
			"base : ('p' 'p' | 'r' 'r') ; catch [RecognitionException re] { System.out.println(\"caught-base\"); } finally { System.out.println(\"finally-base\"); }\n" +
			"Z:'z'; WS:[ \\t\\r\\n]+ -> skip;";
		String bcOut = execParser("T.g4", baseCtxG, "TParser", "TLexer", "s", "z", false);
		assertTrue(bcOut.contains("caught-alias:true") && bcOut.contains("finally-alias"));

		// 2. @leftfactor factored & unfactored variants custom catch + finally
		eraseTempDir();
		String lfG =
			"grammar T;\ns : r EOF ;\nr @leftfactor{a} : b '1' | a '2' ;\n" +
			"b : a 'k' ('p' 'p' | 'r' 'r') | 'w' ('q' 'q' | 't' 't') ;\n" +
			"  catch [RecognitionException re] { System.out.println(\"caught-b\"); } finally { System.out.println(\"finally-b\"); }\n" +
			"a : 'a' ; WS:[ \\t\\r\\n]+ -> skip;";
		assertEquals("finally-b\n", execParser("T.g4", lfG, "TParser", "TLexer", "s", "a k p p 1", false));
		assertEquals("finally-b\n", execParser("T.g4", lfG, "TParser", "TLexer", "s", "w q q 1", false));
		String lfErr = execParser("T.g4", lfG, "TParser", "TLexer", "s", "a k 1", false);
		String nolfErr = execParser("T.g4", lfG, "TParser", "TLexer", "s", "w 1", false);
		assertTrue(lfErr.contains("caught-b") && lfErr.contains("finally-b") && nolfErr.contains("caught-b") && nolfErr.contains("finally-b"));
		String src = readUtf8(new File(tmpdir, "TParser.java"));
		int i1 = src.indexOf("caught-b"), i2 = src.indexOf("caught-b", i1 + 1), i3 = src.indexOf("caught-b", i2 + 1);
		assertTrue(i1 >= 0 && i2 > i1 && i3 > i2);

		// 3. ANTLRMessage 0-arg rendering without ST errors
		ST st = new ANTLRMessage(ErrorType.INTERNAL_ERROR).getMessageTemplate(false);
		assertNotNull(st.render());
		final List<STMessage> stErrors = new ArrayList<STMessage>();
		st.write(new AutoIndentWriter(new StringWriter()), new STErrorListener() {
			@Override public void compileTimeError(STMessage m) { stErrors.add(m); }
			@Override public void runTimeError(STMessage m) { stErrors.add(m); }
			@Override public void IOError(STMessage m) { stErrors.add(m); }
			@Override public void internalError(STMessage m) { stErrors.add(m); }
		});
		assertTrue(stErrors.isEmpty());
	}

	@Test
	public void testLeftFactorSoundnessMatrixAndReviewBoardRegressions() throws Exception {
		Object[][] matrix = {
			// FOLLOW return edge in SLL and LL
			{"s : r EOF ; r @leftfactor{a} : b '1' | a '2' ; b : a c | 'w' ; c : '1' 'x' | ; a : 'a' ;",
				new String[]{"a 1", "a 1 x 1", "a 2", "w 1"}, new String[]{"a 1 x", "a 3", "w 2", ""}},
			// Partial factored variant preserves uncombined alts
			{"s : r EOF ; r @leftfactor{a} : b 'x' | 'z' ; b : a '1' 'p' | a '2' 'q' | 'w' ; a : 'a' ;",
				new String[]{"a 1 p x", "a 2 q x", "w x", "z"}, new String[]{"a 1 q x", "a 2 p x", "a 1 x", "a 2 x"}},
			// Block child suffixes
			{"s : r EOF ; r @leftfactor{a} : a ('1' | '2') 'x' | a '3' ; a : 'a' ;",
				new String[]{"a 1 x", "a 2 x", "a 3"}, new String[]{"a 3 x", "a 1", "a 2"}},
			{"s : r EOF ; r @leftfactor{a} : a '1' | a ('2' | '3') ; a : 'a' ;",
				new String[]{"a 1", "a 2", "a 3"}, new String[]{"a 4", "a"}},
			// Nested blocks, options, multi-alt variant block, non-adjacent nested alts
			{"s : r EOF ; r @leftfactor{a} : ((a '1' | 'w') 'p') | a '2' ; a : 'a' ;",
				new String[]{"a 1 p", "w p", "a 2"}, new String[]{"a 2 p", "w", "a 1"}},
			{"s : r EOF ; r @leftfactor{a} : (options { sll=true; } : a '1' | 'w') 'p' | a '2' ; a : 'a' ;",
				new String[]{"a 1 p", "w p", "a 2"}, new String[]{"a 2 p", "w"}},
			{"s : r EOF ; r @leftfactor{a} : (options { sll=true; } : a '1' | a '2') ; a : 'a' ;",
				new String[]{"a 1", "a 2"}, new String[]{"a 3", "1"}},
			{"s : r EOF ; r @leftfactor{a} : b 'x' | 'z' ; b : (a '1' | a '2') 'p' | 'w' ; a : 'a' ;",
				new String[]{"a 1 p x", "a 2 p x", "w x", "z"}, new String[]{"a 3 p x", "a 1 x"}},
			{"s : r EOF ; r @leftfactor{a} : (a '1' | 'w' | a '2') 'p' | a '3' ; a : 'a' ;",
				new String[]{"a 1 p", "a 2 p", "w p", "a 3"}, new String[]{"a 3 p", "w"}},
			// Labeled elements, quantifiers, inner-block-only, repeated helper + LR factored rule
			{"s : r EOF ; r @leftfactor{a} : x=a '1' | a '2' | y='w' ; a : 'a' ;",
				new String[]{"a 1", "a 2", "w"}, new String[]{"a 3", "z"}},
			{"s : r EOF ; r @leftfactor{a} : a+ '1' | a? '2' | a* '3' ; a : 'a' ;",
				new String[]{"a 1", "a a 1", "2", "a 2", "3", "a 3", "a a 3"}, new String[]{"1", "a a 2"}},
			{"s : r EOF ; r @leftfactor{a} : 'x' (a '1' | a '2') ; a : 'a' ;",
				new String[]{"x a 1", "x a 2"}, new String[]{"x a 3", "a 1"}},
			{"s : r EOF ; r @leftfactor{a} : b '1' | b '2' | c '3' ; b : a 'p' | 'w' ; c : a 'q' ; a : a '+' 'x' | 'x' ;",
				new String[]{"x p 1", "x + x p 2", "w 1", "w 2", "x q 3"}, new String[]{"x q 1", "w 3"}},
			// Review-board soundness regressions B1, B2 (helper & nested), B3 (plus & block), B4, M3
			{"s : r EOF ; r @leftfactor{a} : b 'x' | a 'y' ; b : c 'p' ; c : a '1' | 'w' ; a : 'a' ;",
				new String[]{"a 1 p x", "w p x", "a y"}, new String[]{"w x", "a 1 x", "w p y"}},
			{"s : r EOF ; r @leftfactor{a} : b 'x' | a 'y' ; b : a '1' | ('w' | 'z') '2' ; a : 'a' ;",
				new String[]{"a 1 x", "w 2 x", "z 2 x", "a y"}, new String[]{"w x", "z x", "a 2 x"}},
			{"s : r EOF ; r @leftfactor{a} : (a '1' | ('w' | 'z') '2') 'p' | a '3' ; a : 'a' ;",
				new String[]{"a 1 p", "w 2 p", "z 2 p", "a 3"}, new String[]{"w p", "z p", "a 3 p"}},
			{"s : r EOF ; r @leftfactor{a} : b 'x' | a 'y' ; b : a+ '1' ; a : 'a' ;",
				new String[]{"a 1 x", "a a 1 x", "a a a 1 x", "a y"}, new String[]{"1 x", "a x", "a 1 y"}},
			{"s : r EOF ; r @leftfactor{a} : b 'x' | a 'y' ; b : (a | 'w') '1' ; a : 'a' ;",
				new String[]{"a 1 x", "w 1 x", "a y"}, new String[]{"1 x", "a x", "w x"}},
			{"s : r EOF ; r @leftfactor{a} : ((options { sll=true; } : a '1' | 'w') 'q' | a '2') 'p' | a '3' ; a : 'a' ;",
				new String[]{"a 1 q p", "w q p", "a 2 p", "a 3"}, new String[]{"a 3 p", "w p", "a 1 p"}},
			{"s : r EOF ; r @leftfactor{a} : a+? 'a' | a 'b' ; a : 'a' ;",
				new String[]{"a a", "a a a", "a b"}, new String[]{"a", "b"}}
		};
		for (Object[] c : matrix) {
			eraseTempDir();
			assertGrammarAcceptsAndRejects("grammar T;\n" + c[0] + "\nWS : [ \\t\\r\\n]+ -> skip ;\n",
				"s", Arrays.asList((String[]) c[1]), Arrays.asList((String[]) c[2]));
		}

		// #AltLabel preservation instantiates concrete FirstContext / SecondContext
		eraseTempDir();
		assertGrammarAcceptsAndRejects("grammar T; s : r EOF ; r @leftfactor{a} : a '1' #First | a '2' #Second ; a : 'a' ; WS : [ \\t\\r\\n]+ -> skip ;",
			"s", Arrays.asList("a 1", "a 2"), Arrays.asList("a 3"));
		try (URLClassLoader cl = new URLClassLoader(new URL[]{new File(tmpdir).toURI().toURL()}, getClass().getClassLoader())) {
			Class<? extends Lexer> lc = cl.loadClass("TLexer").asSubclass(Lexer.class);
			Class<? extends Parser> pc = cl.loadClass("TParser").asSubclass(Parser.class);
			for (String[] pair : new String[][]{{"a 1", "FirstContext"}, {"a 2", "SecondContext"}}) {
				Parser p = pc.getConstructor(TokenStream.class).newInstance(
					new CommonTokenStream(lc.getConstructor(org.antlr.v4.runtime.CharStream.class).newInstance(CharStreams.fromString(pair[0]))));
				assertEquals(pair[1], ((RuleContext) pc.getMethod("s").invoke(p)).getChild(0).getClass().getSimpleName());
			}
		}
	}

	@Test
	public void testLeftFactorValidationCyclesFineLoggingAndDirectGuardProbes() throws Exception {
		assertTrue(hasErrorType(antlr("T.g4", "grammar T; r @leftfactor{ missing } : 'a' | 'b' ;", false), ErrorType.UNDEFINED_RULE_REF));
		eraseTempDir();
		assertTrue(antlr("T.g4", "grammar T; r @leftfactor{} : 'a' | 'b' ;", false).errors.isEmpty());
		eraseTempDir();
		assertTrue(antlr("T.g4", "grammar T; r @leftfactor{ , } : 'a' | 'b' ;", false).errors.isEmpty());
		eraseTempDir();
		assertTrue(hasErrorType(
			antlr("T.g4", "grammar T; r @leftfactor{a} : b 'x' | a 'y' ; b : c '1' | 'w' ; c : b '2' | a '3' ; a : 'a' ;", false),
			ErrorType.LEFT_RECURSION_CYCLES));
		eraseTempDir();
		assertTrue(hasErrorType(
			antlr("T.g4", "grammar T; r @leftfactor{a} : a '1' | missingRule '2' ; a : 'a' ;", false),
			ErrorType.UNDEFINED_RULE_REF));

		// Empty suffix combine + positive closure + FINE logging
		eraseTempDir();
		Logger lfLog = Logger.getLogger(LeftFactoringRuleTransformer.class.getName());
		Level prev = lfLog.getLevel();
		lfLog.setLevel(Level.FINE);
		try {
			assertGrammarAcceptsAndRejects("grammar T; s : r EOF ; r @leftfactor{a} : a | a '1' | b+ '2' ; b : a 'p' ; a : 'a' ; WS:[ \\t\\r\\n]+ -> skip;",
				"s", Arrays.asList("a", "a 1", "a p 2", "a p a p 2"), Arrays.asList("a 2", "1"));
		}
		finally { lfLog.setLevel(prev); }

		// Chained & parameterized @leftfactor fail fast
		assertThrows(UnsupportedOperationException.class, () -> new Grammar("grammar T; r @leftfactor{a, b} : a '1' | b '2' ; a:'a'; b:'b';"));
		assertThrows(UnsupportedOperationException.class, () -> new Grammar("grammar T; r @leftfactor{a} : b '1' | a[1] '2' ; b : a[1] 'p' ; a[int x] : 'a' ;"));
		assertThrows(UnsupportedOperationException.class, () -> new Grammar("grammar T; r @leftfactor{a} : a[1] '1' | a[2] '2' ; a[int x] : 'a' ;"));

		// Direct LeftFactoringRuleTransformer edge cases & protected guards
		Grammar undefDirect = new Grammar("grammar T; r @leftfactor{a} : a '1' | missingRule '2' ; a : 'a' ;");
		RuleCollector rc = new RuleCollector(undefDirect);
		rc.process(undefDirect.ast);
		new LeftFactoringRuleTransformer(undefDirect.ast, rc.rules, undefDirect).translateLeftFactoredRules();
		assertNotNull(rc.rules.get("r"));

		final Grammar idemG = new Grammar("grammar T; r @leftfactor{a} : b '1' | a '2' ; b : a 'p' | 'w' ; a : 'a' ;");
		LeftFactoringRuleTransformer pass2 = new LeftFactoringRuleTransformer(idemG.ast, idemG.rules, idemG);
		pass2.translateLeftFactoredRules();
		assertNotNull(idemG.getRule("b$lf$a"));
		idemG.getRule("r").namedActions.put(LeftFactoringRuleTransformer.LEFTFACTOR, new ActionAST(new CommonToken(ANTLRParser.ACTION, null)));
		pass2.translateLeftFactoredRules();

		LeftFactoringRuleTransformer probe = new LeftFactoringRuleTransformer(idemG.ast, idemG.rules, idemG) {
			void checkAll() {
				assertNull(translateLeftFactoredElement(ast(ANTLRParser.LEXER, "lexer"), "a", false, DecisionFactorMode.PARTIAL_FACTORED, true));
				GrammarAST assign = ast(ANTLRParser.ASSIGN, "=", ast(ANTLRParser.ID, "x"), new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "a")));
				assertNull(translateLeftFactoredElement(assign, "a", false, DecisionFactorMode.PARTIAL_FACTORED, true));
				final GrammarAST blk = (GrammarAST) idemG.getRule("b").ast.getFirstChildWithType(ANTLRParser.BLOCK);
				assertThrows(IllegalArgumentException.class, () -> translateLeftFactoredDecision(blk, "a", false, DecisionFactorMode.PARTIAL_UNFACTORED, true));
				assertThrows(IllegalArgumentException.class, () -> translateLeftFactoredDecision(blk, "a", false, DecisionFactorMode.COMBINED_FACTOR, false));
				assertEquals(RuleVariants.PARTIALLY_FACTORED, createLeftFactoredRuleVariant(idemG.getRule("b"), "a"));
			}
		};
		probe.translateLeftFactoredRules();
		probe.getClass().getDeclaredMethod("checkAll").invoke(probe);
	}

	private static boolean hasErrorType(ErrorQueue eq, ErrorType type) {
		for (ANTLRMessage msg : eq.errors) if (msg.getErrorType() == type) return true;
		return false;
	}

	private void assertGrammarAcceptsAndRejects(String grammar, String startRule, List<String> valid, List<String> invalid) throws Exception {
		assertTrue(rawGenerateAndBuildRecognizer("T.g4", grammar, "TParser", "TLexer"));
		try (URLClassLoader loader = new URLClassLoader(new URL[]{new File(tmpdir).toURI().toURL()}, getClass().getClassLoader())) {
			Constructor<? extends Lexer> lc = loader.loadClass("TLexer").asSubclass(Lexer.class).getConstructor(org.antlr.v4.runtime.CharStream.class);
			Constructor<? extends Parser> pc = loader.loadClass("TParser").asSubclass(Parser.class).getConstructor(TokenStream.class);
			Method startM = loader.loadClass("TParser").getMethod(startRule);
			for (PredictionMode mode : new PredictionMode[]{PredictionMode.SLL, PredictionMode.LL}) {
				for (String in : valid) assertEquals(mode + " valid: " + in, 0, parseErrors(lc, pc, startM, in, mode));
				for (String in : invalid) assertTrue(mode + " invalid: " + in, parseErrors(lc, pc, startM, in, mode) > 0);
			}
		}
	}

	private static int parseErrors(Constructor<? extends Lexer> lc, Constructor<? extends Parser> pc,
								   Method startM, String input, PredictionMode mode) throws Exception {
		Lexer lex = lc.newInstance(CharStreams.fromString(input));
		lex.removeErrorListeners();
		Parser p = pc.newInstance(new CommonTokenStream(lex));
		p.removeErrorListeners();
		p.getInterpreter().setPredictionMode(mode);
		assertNotNull(startM.invoke(p));
		return p.getNumberOfSyntaxErrors();
	}
}
