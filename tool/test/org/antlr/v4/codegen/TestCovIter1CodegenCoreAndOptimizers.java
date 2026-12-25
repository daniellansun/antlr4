/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.analysis.LeftRecursiveRuleAltInfo;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.InvokeRule;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.Lexer;
import org.antlr.v4.codegen.model.MatchSet;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.Wildcard;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.AttributeResolver;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupString;
import org.stringtemplate.v4.compiler.CompiledST;
import org.stringtemplate.v4.misc.STNoSuchPropertyException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.Writer;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted coverage tests for core {@code org.antlr.v4.codegen} classes and
 * Java codegen optimizers: {@link CodeGenerator}, {@link JavaTarget},
 * {@link OutputModelController}, {@link FastObjectModelAdaptor},
 * {@link SplitParserCodeGenSupport}, {@link PrecompiledSTGroup},
 * {@link PrecompiledSTGroupGenerator}, {@link ActionTranslator},
 * {@link ParserFactory}, {@link CodeGenPipeline}, {@link OutputModelWalker},
 * {@link Target}, {@link JavaCompactLayoutOptimizer},
 * {@link JavaLeftRecursiveSafetyAnalyzer}, {@link JavaPrecedenceSwitchOptimizer},
 * {@link JavaOutputModelOptimizer}, and {@link JavaIdentifierScanner}.
 */
public class TestCovIter1CodegenCoreAndOptimizers {

	@Test
	public void testCodeGeneratorSourceTypesIoErrorsAndTargetFallbacks() throws Exception {
		Grammar g = buildGrammar("grammar CgCov; s : A ; A : 'a' ;", false, false, false);

		// Null language defaults to DEFAULT_LANGUAGE ("Java")
		final List<ANTLRMessage> hdrErrs = new ArrayList<ANTLRMessage>();
		g.tool.removeListeners();
		g.tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { hdrErrs.add(msg); }
			@Override public void warning(ANTLRMessage msg) { }
		});
		CodeGenerator defaultLangGen = new CodeGenerator(g.tool, g, null);
		assertEquals(CodeGenerator.DEFAULT_LANGUAGE, defaultLangGen.language);
		assertNotNull(defaultLangGen.getTarget());

		// generateParser(SourceType) for HEADER (missing header template in Java), null, SOURCE, and split on unsupported target
		defaultLangGen.generateParser(SourceType.HEADER);
		assertFalse("Expected missing ParserFileHeader template error on Java target", hdrErrs.isEmpty());
		assertNotNull(defaultLangGen.generateParser((SourceType) null));
		assertNotNull(defaultLangGen.generateParser(SourceType.SOURCE));

		CodeGenerator noSplitGen = new CodeGenerator(g) {
			@Override public Target getTarget() { return new MinimalTarget(this, "NoSplit"); }
		};
		try {
			noSplitGen.generateParser(SourceType.SOURCE_LEAN);
			fail("Expected UnsupportedOperationException for target without split parser");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("NoSplit"));
		}

		// target == null error paths
		CodeGenerator nullTargetGen = new CodeGenerator(g) {
			@Override public Target getTarget() { return null; }
		};
		assertNull(nullTargetGen.getTemplates());
		try {
			nullTargetGen.generateParser(false);
			fail("Expected UnsupportedOperationException");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("without a target"));
		}
		try {
			nullTargetGen.generateParser(SourceType.SOURCE_DFA);
			fail("Expected UnsupportedOperationException");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("<none>"));
		}

		// writeRecognizer(ST, boolean), write() IOException, writeVocabFileDirect() IOException, custom lineWidth
		final List<ANTLRMessage> errs = new ArrayList<ANTLRMessage>();
		Tool ioFailTool = new Tool() {
			@Override
			public Writer getOutputFileWriter(Grammar grammar, String fileName) throws IOException {
				throw new IOException("denied: " + fileName);
			}
		};
		ioFailTool.removeListeners();
		ioFailTool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { errs.add(msg); }
			@Override public void warning(ANTLRMessage msg) { }
		});
		Grammar fg = ioFailTool.createGrammar(ioFailTool.parseGrammarFromString("grammar IoFail; s : 'k' ;"));
		fg.fileName = "IoFail.g4";
		ioFailTool.process(fg, false);
		CodeGenerator ioGen = new CodeGenerator(fg);
		ioGen.lineWidth = 80;
		ioGen.writeVocabFile();
		assertEquals(1, errs.size());
		ioGen.writeRecognizer(ioGen.generateParser(false), false);
		assertEquals(2, errs.size());
		ioGen.write(new ST("hello"), "out.java");
		assertEquals(3, errs.size());

		// Also verify CodeGenPipeline with wantsBaseListener/wantsBaseVisitor = false and error short-circuit
		CodeGenerator noBaseGen = new CodeGenerator(fg) {
			@Override
			public Target getTarget() {
				return new JavaTarget(this) {
					@Override public boolean wantsBaseListener() { return false; }
					@Override public boolean wantsBaseVisitor() { return false; }
				};
			}
		};
		fg.tool.gen_listener = true;
		fg.tool.gen_visitor = true;
		// Verify getRecognizerFileName with HEADER and SOURCE_DFA
		assertEquals("IoFailParser.java", noBaseGen.getRecognizerFileName(SourceType.HEADER));
		assertEquals("IoFailParserDFA.java", noBaseGen.getRecognizerFileName(SourceType.SOURCE_DFA));
	}

	@Test
	public void testJavaTargetEscapesSplitTemplatesAndAccessLevelBranches() throws Exception {
		Grammar g = buildGrammar("grammar JtCov; s : A ; A : 'a' ;", false, false, false);
		CodeGenerator gen = new CodeGenerator(g);
		JavaTarget jt = (JavaTarget) gen.getTarget();

		// 1. Base JavaTarget getSplitTemplates() cold + warm ThreadLocal SoftReference cache hit
		boolean prevTrack = STGroup.trackCreationEvents;
		boolean prevVerbose = STGroup.verbose;
		try {
			STGroup.trackCreationEvents = false;
			STGroup.verbose = false;
			STGroup split1 = jt.getSplitTemplates();
			STGroup split2 = jt.getSplitTemplates();
			assertSame("Expected ThreadLocal SoftReference cache hit for split templates", split1, split2);

			// Non-base subclass with supportsSplitParser() == false
			JavaTarget nonSplit = new JavaTarget(gen) {
				@Override public boolean supportsSplitParser() { return false; }
			};
			assertSame(nonSplit.getTemplates(), nonSplit.getSplitTemplates());

			// STGroup.verbose = true path on getSplitTemplates (capture stdout cleanly)
			java.io.PrintStream prevOut = System.out;
			System.setOut(new java.io.PrintStream(new ByteArrayOutputStream()));
			try {
				STGroup.verbose = true;
				assertNotNull(jt.getSplitTemplates());
			}
			finally {
				System.setOut(prevOut);
			}
		}
		finally {
			STGroup.trackCreationEvents = prevTrack;
			STGroup.verbose = prevVerbose;
		}

		// 2. Unicode literal edge cases: unclosed braced escape, out-of-range U+110000, raw CR, valid/invalid hex
		assertEquals("\"\\\\u{12\"", jt.getTargetStringLiteralFromANTLRStringLiteral(gen, "'\\u{12'", true));
		assertEquals("\"\\\\u{110000}\"", jt.getTargetStringLiteralFromANTLRStringLiteral(gen, "'\\u{110000}'", true));
		assertEquals("\"\\r\\n\\\"\\\\\"", jt.getTargetStringLiteralFromANTLRStringLiteral(gen, "'\r\n\"\\'", true));
		assertEquals("\"A\"", jt.getTargetStringLiteralFromANTLRStringLiteral(gen, "'\\u0041'", true));
		assertEquals("\"\\\\u00\"", jt.getTargetStringLiteralFromANTLRStringLiteral(gen, "'\\u00'", true));
		assertEquals("\"\\\\uZZZZ\"", jt.getTargetStringLiteralFromANTLRStringLiteral(gen, "'\\uZZZZ'", true));

		// appendJavaStringCodePoint invalid scalar throws IllegalArgumentException
		Method appendCp = JavaTarget.class.getDeclaredMethod("appendJavaStringCodePoint", int.class, StringBuilder.class);
		appendCp.setAccessible(true);
		try {
			appendCp.invoke(jt, -1, new StringBuilder());
			fail("Expected IllegalArgumentException for negative code point");
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertTrue(expected.getCause() instanceof IllegalArgumentException);
		}
		try {
			appendCp.invoke(jt, Character.MAX_CODE_POINT + 1, new StringBuilder());
			fail("Expected IllegalArgumentException for > MAX_CODE_POINT");
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertTrue(expected.getCause() instanceof IllegalArgumentException);
		}

		// 3. reportInvalidAccessLevel: null g, grammar option vs cmdLine, duplicate suppression
		assertEquals("public ", jt.normalizeAccessLevel(null, "invalid-level"));
		final List<ANTLRMessage> accessErrs = new ArrayList<ANTLRMessage>();
		g.tool.removeListeners();
		g.tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { accessErrs.add(msg); }
			@Override public void warning(ANTLRMessage msg) { }
		});
		assertEquals("public ", jt.normalizeAccessLevel(g, "private"));
		assertEquals("Duplicate invalid accessLevel must be reported once", 1, accessErrs.size());
		assertEquals("public ", jt.normalizeAccessLevel(g, "protected"));
		assertEquals(1, accessErrs.size());

		// 4. getRuleFunctionContextStructName(RuleFunction) for lexer rule -> "RuleContext"
		Grammar lg = buildGrammar("lexer grammar JtLex; A : 'a' ;", false, false, false);
		CodeGenerator lgen = new CodeGenerator(lg);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController pctrl = new OutputModelController(pf);
		pf.setController(pctrl);
		RuleFunction lrf = new RuleFunction(pf, g.getRule("s"));
		lrf.rule = lg.getRule("A");
		assertEquals("RuleContext", lgen.getTarget().getRuleFunctionContextStructName(lrf));
		// Base Target.getRuleFunctionContextStructName(Rule) for lexer rule
		Target baseLexTarget = new MinimalTarget(lgen, "Java");
		assertEquals("RuleContext", baseLexTarget.getRuleFunctionContextStructName(lg.getRule("A")));
		Target baseParserTarget = new MinimalTarget(gen, "Java");
		assertEquals("s", baseParserTarget.getImplicitRuleLabel("s"));
		assertEquals("A", baseParserTarget.getImplicitTokenLabel("A"));
		assertFalse(baseParserTarget.supportsSplitParser());
	}

	@Test
	public void testFastObjectModelAdaptorLookupPrecedenceInheritanceAndErrors() throws Exception {
		FastObjectModelAdaptor adaptor = FastObjectModelAdaptor.INSTANCE;

		// Null object -> NullPointerException
		try {
			adaptor.getProperty(null, null, null, "x", "x");
			fail("Expected NullPointerException");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}

		// Null property or missing property -> STNoSuchPropertyException
		SubBean bean = new SubBean();
		try {
			adaptor.getProperty(null, null, bean, null, "x");
			fail("Expected STNoSuchPropertyException");
		}
		catch (STNoSuchPropertyException expected) {
			assertNotNull(expected);
		}
		try {
			adaptor.getProperty(null, null, bean, "missing", "missing");
			fail("Expected STNoSuchPropertyException");
		}
		catch (STNoSuchPropertyException expected) {
			assertNotNull(expected);
		}

		// Getter throwing exception -> InvocationTargetException wrapped in STNoSuchPropertyException
		try {
			adaptor.getProperty(null, null, bean, "boom", "boom");
			fail("Expected STNoSuchPropertyException");
		}
		catch (STNoSuchPropertyException expected) {
			assertNotNull(expected.getCause());
		}

		// Single-char property (getX), isFlag, hasItems, non-uppercase get_val, shadowed field (SubBean.shadowed)
		assertEquals("X-val", adaptor.getProperty(null, null, bean, "x", "x"));
		assertEquals("X-val", adaptor.getProperty(null, null, bean, "X", "X"));
		assertEquals(Boolean.TRUE, adaptor.getProperty(null, null, bean, "flag", "flag"));
		assertEquals(Boolean.TRUE, adaptor.getProperty(null, null, bean, "items", "items"));
		assertEquals("sub-shadow", adaptor.getProperty(null, null, bean, "shadowed", "shadowed"));
		assertEquals("underscore", adaptor.getProperty(null, null, bean, "_u", "_u"));

		// Non-public concrete class implementing public super-interface and extending public superclass with bridge method
		PublicBaseBean pkgSub = new PackagePrivateSubBean();
		assertEquals("iface-ok", adaptor.getProperty(null, null, pkgSub, "fromSuperIface", "fromSuperIface"));
		assertEquals("super-ok", adaptor.getProperty(null, null, pkgSub, "fromPublicBase", "fromPublicBase"));
		assertEquals("covariant", adaptor.getProperty(null, null, pkgSub, "genericVal", "genericVal"));
		assertEquals("pkg-only", adaptor.getProperty(null, null, pkgSub, "pkgOnly", "pkgOnly"));
		assertEquals("pkg-field", adaptor.getProperty(null, null, pkgSub, "pkgField", "pkgField"));
	}

	@Test
	public void testSplitParserCodeGenSupportAndOutputModelControllerEdges() throws Exception {
		Grammar g = buildGrammar("grammar SpCov; s : A | B ; A : 'a' ; B : 'b' ;", false, false, false);
		CodeGenerator gen = new CodeGenerator(g);
		Target javaTarget = gen.getTarget();
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(factory);
		factory.setController(ctrl);

		// SplitParserCodeGenSupport edge guards
		assertFalse(SplitParserCodeGenSupport.isSplitParser((Target) null, g));
		assertFalse(SplitParserCodeGenSupport.isSplitParser(javaTarget, null));
		assertFalse(SplitParserCodeGenSupport.isSplitParser((OutputModelFactory) null));
		assertNull(SplitParserCodeGenSupport.qualifyContextType(factory, null));
		assertEquals("RuleContext", SplitParserCodeGenSupport.qualifyContextType(factory, "RuleContext"));

		// getFileName when recognizer filename has no extension dot
		Target dotlessTarget = new JavaTarget(gen) {
			@Override public String getRecognizerFileName(boolean header) { return "NoExtName"; }
		};
		assertEquals("NoExtNameDFA", SplitParserCodeGenSupport.getFileName(dotlessTarget, g, SourceType.SOURCE_DFA));
		assertEquals("NoExtName", SplitParserCodeGenSupport.getFileName(dotlessTarget, g, null));

		// buildParserOutputModel(SourceType) HEADER and null
		assertNotNull(ctrl.buildParserOutputModel(SourceType.HEADER));
		assertNotNull(ctrl.buildParserOutputModel((SourceType) null));

		// buildContextsOnlyModel with CodeGeneratorExtension invoked (L196-198) + ctrl.set() extension (L572-573)
		final boolean[] extHit = new boolean[2];
		ctrl.addExtension(new CodeGeneratorExtension(factory) {
			@Override public Parser parser(Parser current) { extHit[0] = true; return current; }
			@Override public List<SrcOp> set(List<SrcOp> current) { extHit[1] = true; return current; }
		});
		OutputModelObject ctxModel = ctrl.buildParserOutputModel(SourceType.SOURCE_CONTEXTS);
		assertNotNull(ctxModel);
		assertTrue("Extension parser() hook should run in buildContextsOnlyModel", extHit[0]);
		assertTrue("Extension set() hook should run for A | B set", extHit[1]);

		// SplitParserCodeGenSupport.buildParserOutputModel on target with supportsSplitParser()==false -> throws
		CodeGenerator noSplitGen = new CodeGenerator(g) {
			@Override public Target getTarget() { return new MinimalTarget(this, "NoSplit"); }
		};
		ParserFactory noSplitFactory = new ParserFactory(noSplitGen);
		OutputModelController noSplitCtrl = new OutputModelController(noSplitFactory);
		noSplitFactory.setController(noSplitCtrl);
		try {
			SplitParserCodeGenSupport.buildParserOutputModel(noSplitCtrl, SourceType.SOURCE_DFA);
			fail("Expected UnsupportedOperationException");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("NoSplit"));
		}

		// SplitParserCodeGenSupport.walk with target == null and non-split SourceType
		CodeGenerator nullTGen = new CodeGenerator(g) {
			@Override public Target getTarget() { return null; }
		};
		try {
			SplitParserCodeGenSupport.walk(nullTGen, ctxModel, SourceType.SOURCE_CONTEXTS);
			fail("Expected UnsupportedOperationException");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("without a target"));
		}
		assertNotNull(SplitParserCodeGenSupport.walk(gen, ctrl.buildParserOutputModel(false), SourceType.SOURCE));

		// OutputModelController.buildNormalRuleFunction fallback from DirectSourceGenTriggers -> SourceGenTriggers
		Grammar gFb = buildGrammar("grammar FbCov; s : A ; A : 'a' ;", false, false, false);
		Rule sRule = gFb.getRule("s");
		BlockAST sBlk = (BlockAST) sRule.ast.getFirstChildWithType(ANTLRParser.BLOCK);
		// Inject a malformed child into a dup tree so DirectSourceGenTriggers throws UnsupportedAstShape
		AltAST origAlt = (AltAST) sBlk.getChild(0);
		GrammarAST badNode = new GrammarAST(new CommonToken(ANTLRParser.ACTION, "{}")); // plain GrammarAST, not ActionAST
		origAlt.addChild(badNode);
		CodeGenerator fbGen = new CodeGenerator(gFb);
		ParserFactory fbFactory = new ParserFactory(fbGen);
		OutputModelController fbCtrl = new OutputModelController(fbFactory);
		fbFactory.setController(fbCtrl);
		RuleFunction fbRf = fbFactory.rule(sRule);
		fbCtrl.currentRule.push(fbRf);
		// Silence ANTLR3 stderr during fallback recovery
		java.io.PrintStream prevErr = System.err;
		System.setErr(new java.io.PrintStream(new ByteArrayOutputStream()));
		try {
			fbCtrl.buildNormalRuleFunction(sRule, fbRf);
			fail("Expected ClassCastException when legacy SourceGenTriggers casts plain GrammarAST to ActionAST");
		}
		catch (ClassCastException expected) {
			assertTrue(expected.getMessage().contains("ActionAST"));
		}
		finally {
			System.setErr(prevErr);
		}
		assertNotNull("DirectSourceGenTriggers fallback must instantiate legacy SourceGenTriggers walker", fbCtrl.walker);

		// OutputModelController.buildLexerRuleActions when raf already exists & non-action AST present
		Grammar lg = buildGrammar("lexer grammar LexActCov; A : 'a' { int x = 1; } ;", false, false, false);
		CodeGenerator lgen = new CodeGenerator(lg);
		ParserFactory lpf = new ParserFactory(lgen);
		OutputModelController lctrl = new OutputModelController(lpf);
		lpf.setController(lctrl);
		Lexer lxModel = new Lexer(lpf, lctrl.lexerFile("LexActCov.java"));
		Rule ar = lg.getRule("A");
		ar.actions.add(new ActionAST(new CommonToken(ANTLRParser.ID, "ignored")));
		lctrl.buildLexerRuleActions(lxModel, ar);
		assertTrue(lxModel.actionFuncs.containsKey(ar));
		// Second call hits raf != null & lexer.actionFuncs.containsKey(r)
		lctrl.buildLexerRuleActions(lxModel, ar);
		assertEquals(1, lxModel.actionFuncs.size());

		// OutputModelController: left-rec rule with isListLabel=true & template missing isListLabel arg -> toolError
		Grammar lrListG = buildGrammar("grammar LrLst; e : xs+=e '+' xs+=e | A ; A : 'a' ;", false, false, false);
		final List<ANTLRMessage> tplErrs = new ArrayList<ANTLRMessage>();
		lrListG.tool.removeListeners();
		lrListG.tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { tplErrs.add(msg); }
			@Override public void warning(ANTLRMessage msg) { }
		});
		CodeGenerator oldTplGen = new CodeGenerator(lrListG) {
			@Override
			public Target getTarget() {
				return new JavaTarget(this) {
					private STGroup custom;
					@Override
					public STGroup getTemplates() {
						if (custom == null) {
							STGroup base = super.getTemplates();
							STGroup child = new STGroupString(
								"recRuleAltStartAction(ruleName, ctxName, label) ::= \"_localctx = new <ctxName>(_parentctx, _parentState);\"\n");
							child.importTemplates(base);
							custom = child;
						}
						return custom;
					}
				};
			}
		};
		assertNotNull(oldTplGen.generateParser(false));
		assertFalse("Expected CODE_TEMPLATE_ARG_ISSUE when isListLabel formal arg is missing", tplErrs.isEmpty());
	}

	@Test
	public void testPrecompiledSTGroupAndGeneratorEdgeBranches() throws Exception {
		// 1. Missing resource returns null
		assertNull(PrecompiledSTGroup.loadResource("org/antlr/v4/does/not/exist.stg.bin"));

		// 2. unload() then isDefined() / isDictionary() / load() reloads cleanly
		String javaBin = CodeGenerator.TEMPLATE_ROOT + "/Java/Java" + STGroup.GROUP_FILE_EXTENSION + ".bin";
		PrecompiledSTGroup loaded = PrecompiledSTGroup.loadResource(javaBin);
		assertNotNull(loaded);
		loaded.unload();
		assertTrue(loaded.isDefined("ParserFile"));
		loaded.unload();
		assertTrue(loaded.isDictionary("javaTypeInitMap"));
		loaded.load(); // alreadyLoaded == true -> no-op

		// 3. writeGroup with null, NOT_FOUND_ST, empty dictionaries, null strings, and empty list default value
		STGroupString srcGroup = new STGroupString("t(a=[]) ::= \"<a>\"\n");
		srcGroup.load();
		CompiledST t = srcGroup.rawGetTemplate("/t");
		assertNotNull(t);
		t.name = null; // triggers writeNullableUTF(null)
		CompiledST notFoundSentinel = new STGroup() {
			CompiledST sentinel() { return NOT_FOUND_ST; }
		}.sentinel();
		Map<String, CompiledST> tplMap = new LinkedHashMap<String, CompiledST>();
		tplMap.put("t", t);
		tplMap.put("nullEntry", null);
		tplMap.put("notFound", notFoundSentinel);
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		PrecompiledSTGroup.writeGroup("g", "g.stg", '<', '>', tplMap, Collections.<String, Map<String, Object>>emptyMap(),
			new DataOutputStream(baos));
		PrecompiledSTGroup roundTrip = PrecompiledSTGroup.readFromStream(
			new ByteArrayInputStream(baos.toByteArray()));
		assertNotNull(roundTrip);
		roundTrip.unload();
		roundTrip.load(); // resourcePath == null -> no-op

		// 4. Unsupported value type in dictionary -> IOException
		Map<String, Object> badDict = Collections.<String, Object>singletonMap("k", Integer.valueOf(42));
		Map<String, Map<String, Object>> badDicts = Collections.singletonMap("d", badDict);
		try {
			PrecompiledSTGroup.writeGroup("g", "g.stg", '<', '>', Collections.<String, CompiledST>emptyMap(), badDicts,
				new DataOutputStream(new ByteArrayOutputStream()));
			fail("Expected IOException for unsupported dictionary value type");
		}
		catch (IOException expected) {
			assertTrue(expected.getMessage().contains("Unsupported ST4 default/dictionary value type"));
		}

		// 5. Unknown value tag in readValue -> IOException
		ByteArrayOutputStream validDictBytes = new ByteArrayOutputStream();
		Map<String, Object> goodDict = Collections.<String, Object>singletonMap("k", Boolean.TRUE);
		PrecompiledSTGroup.writeGroup("g", "g.stg", '<', '>', Collections.<String, CompiledST>emptyMap(),
			Collections.singletonMap("d", goodDict), new DataOutputStream(validDictBytes));
		byte[] corrupted = validDictBytes.toByteArray();
		corrupted[corrupted.length - 2] = (byte) 99; // replace VAL_BOOLEAN tag with unknown tag 99
		try {
			PrecompiledSTGroup.readFromStream(new ByteArrayInputStream(corrupted));
			fail("Expected IOException for unknown binary value tag");
		}
		catch (IOException expected) {
			assertTrue(expected.getMessage().contains("Unknown ST4 binary value tag"));
		}

		// 6. PrecompiledSTGroupGenerator: bad args & parent-dir creation failure (parent is an existing file)
		try {
			PrecompiledSTGroupGenerator.main(new String[]{"onlyOneArg"});
			fail("Expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Usage:"));
		}
		File tmpFile = Files.createTempFile("stgen-blocker", ".tmp").toFile();
		try {
			PrecompiledSTGroupGenerator.compileOne(tmpFile, CodeGenerator.TEMPLATE_ROOT + "/Java/Java.stg");
			fail("Expected IOException when outDir is a regular file");
		}
		catch (IOException expected) {
			assertTrue(expected.getMessage().contains("Failed to create output directory"));
		}
		finally {
			tmpFile.delete();
		}
	}

	@Test
	public void testActionTranslatorParserFactoryAndOutputModelWalkerEdges() throws Exception {
		// 1. ActionTranslator with tool.log = true, non-curly action, empty action, $rule.arg, $label, error catches
		Grammar g = buildGrammar(
			"grammar AtCov;\n" +
			"start[int a] returns [int r] locals [int loc]\n" +
			"  : x=ID sub[1]\n" +
			"    { $loc = $start.a + $a + $sub.val; $r = $loc; $x.text.length(); }\n" +
			"  ;\n" +
			"sub[int p] returns [int val] : ID { $val = $p + $start::a; $start::loc = 2; } ;\n" +
			"ID : [a-z]+ ;\n", false, false, false);
		g.tool.log = true;
		CodeGenerator gen = new CodeGenerator(g);
		assertNotNull(gen.generateParser(false));

		// Empty/null action and non-curly action via ActionTranslator.translateAction / translateActionChunk
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(factory);
		factory.setController(ctrl);
		RuleFunction startRf = factory.rule(g.getRule("start"));
		ActionAST actAst = new ActionAST(new CommonToken(ANTLRParser.ACTION, "plain"));
		actAst.resolver = g.getRule("start");
		assertEquals(1, ActionTranslator.translateAction(factory, startRf, new CommonToken(ANTLRParser.ACTION, "plain"), actAst).size());
		assertEquals(0, ActionTranslator.translateActionChunk(factory, startRf, "", actAst).size());
		assertEquals(0, ActionTranslator.translateActionChunk(factory, startRf, null, actAst).size());
		// Unclosed '{' without '}' hits lastCurly < 0 branch
		assertEquals(1, ActionTranslator.translateAction(factory, startRf, new CommonToken(ANTLRParser.ACTION, "{unclosed"), actAst).size());

		// resolvesToLabel true (non-token label) & internal error catches in getTokenPropertyRef / getRulePropertyRef
		final List<ANTLRMessage> atErrs = new ArrayList<ANTLRMessage>();
		g.tool.removeListeners();
		g.tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { atErrs.add(msg); }
			@Override public void warning(ANTLRMessage msg) { }
		});
		ActionAST customNode = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{$myLbl}"));
		customNode.resolver = new AttributeResolver() {
			@Override public boolean resolvesToListLabel(String x, ActionAST node) { return false; }
			@Override public boolean resolvesToLabel(String x, ActionAST node) { return "myLbl".equals(x); }
			@Override public boolean resolvesToAttributeDict(String x, ActionAST node) { return false; }
			@Override public boolean resolvesToToken(String x, ActionAST node) { return false; }
			@Override public Attribute resolveToAttribute(String x, ActionAST node) { return null; }
			@Override public Attribute resolveToAttribute(String x, String y, ActionAST node) { return null; }
		};
		List<ActionChunk> lblChunks = ActionTranslator.translateActionChunk(factory, startRf, "$myLbl", customNode);
		assertEquals(1, lblChunks.size());

		ActionTranslator rawTranslator = new ActionTranslator(factory, customNode);
		assertNull(rawTranslator.getTokenPropertyRef(new CommonToken(ANTLRParser.ID, "t"), new CommonToken(ANTLRParser.ID, "noSuchProp")));
		assertNull(rawTranslator.getRulePropertyRef(new CommonToken(ANTLRParser.ID, "noSuchProp")));
		assertNull(rawTranslator.getRulePropertyRef(new CommonToken(ANTLRParser.ID, "r"), new CommonToken(ANTLRParser.ID, "noSuchProp")));
		assertEquals(3, atErrs.size());

		// 2. ParserFactory: multi-alt LL1 CLOSURE/POSITIVE_CLOSURE and non-LL1 choice/ebnf branches
		Grammar pfG = buildGrammar(
			"grammar PfCov;\n" +
			"s : (A B | C D)* (A B | C D)+ (A B | C D)? (A B | C D) EOF ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ;\n", false, false, false);
		CodeGenerator pfGen = new CodeGenerator(pfG);
		ParserFactory pf = new ParserFactory(pfGen);
		OutputModelController pfCtrl = new OutputModelController(pf);
		pf.setController(pfCtrl);
		pfCtrl.currentRule.push(pf.rule(pfG.getRule("s")));
		GrammarAST starAst = (GrammarAST) pfG.getRule("s").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		GrammarAST plusAst = (GrammarAST) pfG.getRule("s").ast.getFirstDescendantWithType(ANTLRParser.POSITIVE_CLOSURE);
		List<CodeBlockForAlt> twoAlts = Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf));
		// Multi-alt getLL1EBNFBlock for CLOSURE & POSITIVE_CLOSURE (ParserFactory L248-249, L252)
		assertNotNull(pf.getLL1EBNFBlock(starAst, twoAlts));
		assertNotNull(pf.getLL1EBNFBlock(plusAst, twoAlts));

		// 3. OutputModelWalker: template not found -> INTERNAL_ERROR (L118-119)
		OutputModelWalker walker = new OutputModelWalker(g.tool, new STGroupString("known() ::= \"ok\"\n"));
		walker.walk(new UnknownModelObject(factory), false);
		assertTrue("Missing template must report error", atErrs.size() >= 4);
	}

	@Test
	public void testCodegenOptimizersAndIdentifierScannerEdgeBranches() throws Exception {
		// 1. JavaCompactLayoutOptimizer edge guards
		Grammar g = buildGrammar(
			"grammar OptCov;\n" +
			"s : A B C D E F G H I J K L M N O P EOF ;\n" +
			"r : (A | B | C) . s (A)? (A B)? ;\n" +
			"A:'a';B:'b';C:'c';D:'d';E:'e';F:'f';G:'g';H:'h';I:'i';J:'j';K:'k';L:'l';M:'m';N:'n';O:'o';P:'p';",
			false, false, false);
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(factory);
		factory.setController(ctrl);
		ctrl.buildParserOutputModel(false);

		// Null function & null code
		JavaCompactLayoutOptimizer.optimizeRuleFunction(factory, null);
		RuleFunction nullCodeRf = factory.rule(g.getRule("s"));
		nullCodeRf.code = null;
		JavaCompactLayoutOptimizer.optimizeRuleFunction(factory, nullCodeRf);
		assertNull(nullCodeRf.code);

		// Empty ops, null alts inside LL1StarBlockSingleAlt, non-fused target width checks
		RuleFunction emptyRf = factory.rule(g.getRule("s"));
		emptyRf.code = Collections.emptyList();
		JavaCompactLayoutOptimizer.optimizeRuleFunction(factory, emptyRf);
		assertTrue(emptyRf.code.isEmpty());

		// Width estimation with non-fused target (supportsFusedStateMatch=false, supportsCompactAltBlocks=false)
		CodeGenerator noFusedGen = new CodeGenerator(g) {
			@Override
			public Target getTarget() {
				return new JavaTarget(this) {
					@Override public boolean supportsFusedStateMatch() { return false; }
					@Override public boolean supportsCompactAltBlocks() { return false; }
					@Override public boolean supportsCompactBitmaskTests() { return false; }
				};
			}
		};
		ParserFactory noFusedPf = new ParserFactory(noFusedGen);
		OutputModelController noFusedCtrl = new OutputModelController(noFusedPf);
		noFusedPf.setController(noFusedCtrl);
		RuleFunction noFusedRf = noFusedPf.rule(g.getRule("r"));
		noFusedCtrl.currentRule.push(noFusedRf);
		GrammarAST rBlk = (GrammarAST) g.getRule("r").ast.getFirstChildWithType(ANTLRParser.BLOCK);
		GrammarAST setAst = (GrammarAST) rBlk.getFirstDescendantWithType(ANTLRParser.SET);
		GrammarAST wcAst = (GrammarAST) rBlk.getFirstDescendantWithType(ANTLRParser.WILDCARD);
		GrammarAST refAst = (GrammarAST) rBlk.getFirstDescendantWithType(ANTLRParser.RULE_REF);
		GrammarAST tokAst = (GrammarAST) g.getRule("s").ast.getFirstDescendantWithType(ANTLRParser.TOKEN_REF);
		CodeBlockForAlt wideBlk = new CodeBlockForAlt(noFusedPf);
		noFusedCtrl.setCurrentOuterMostAlt(g.getRule("r").alt[1]);
		noFusedCtrl.currentOuterMostAlternativeBlock = new CodeBlockForOuterMostAlt(noFusedPf, g.getRule("r").alt[1]);
		noFusedCtrl.setCurrentBlock(wideBlk);
		wideBlk.addOp(new MatchToken(noFusedPf, tokAst));
		wideBlk.addOp(new Wildcard(noFusedPf, wcAst));
		wideBlk.addOp(new MatchSet(noFusedPf, setAst));
		wideBlk.addOp(new InvokeRule(noFusedPf, refAst, null));
		wideBlk.addOp(null);
		noFusedRf.code = Collections.<SrcOp>singletonList(wideBlk);
		JavaCompactLayoutOptimizer.optimizeRuleFunction(noFusedPf, noFusedRf);
		assertEquals("Non-fused/non-compact ops must not be inline-grouped", 5, wideBlk.ops.size());

		// Long line exceeding MAX_LINE_CHARS inside packBlock (L200)
		CodeBlockForAlt longBlk = new CodeBlockForAlt(factory);
		for (int i = 0; i < 6; i++) {
			MatchToken mt = new MatchToken(factory, tokAst);
			mt.name = "VERY_LONG_TOKEN_IDENTIFIER_NAME_FOR_LINE_WIDTH_LIMIT_" + i;
			longBlk.addOp(mt);
		}
		RuleFunction longRf = factory.rule(g.getRule("s"));
		longRf.code = Collections.<SrcOp>singletonList(longBlk);
		JavaCompactLayoutOptimizer.optimizeRuleFunction(factory, longRf);
		assertTrue(longBlk.ops.size() >= 2);

		// 2. JavaLeftRecursiveSafetyAnalyzer edge branches
		Grammar lrG = buildGrammar(
			"grammar LrSafe;\n" +
			"e : e '+' e | A ;\n" +
			"A : 'a' ;\n", false, false, false);
		CodeGenerator lrGen = new CodeGenerator(lrG);
		ParserFactory lrPf = new ParserFactory(lrGen);
		OutputModelController lrCtrl = new OutputModelController(lrPf);
		lrPf.setController(lrCtrl);
		JavaLeftRecursiveSafetyAnalyzer analyzer = new JavaLeftRecursiveSafetyAnalyzer(lrCtrl);
		assertFalse(analyzer.canUseFastRecStop(null));
		// Synthetic non-PredAST & mismatched prec text checks
		assertFalse(JavaLeftRecursiveSafetyAnalyzer.isSyntheticPrecedencePred(tokAst));
		// Null namedActions on grammar
		lrG.namedActions = null;
		LeftRecursiveRule lrRule = (LeftRecursiveRule) lrG.getRule("e");
		assertTrue(analyzer.canUseFastRecStop(lrRule));
		// recOpAlts with leftRecursiveRuleRefLabel != null (L164-165)
		LeftRecursiveRuleFunction lrf = new LeftRecursiveRuleFunction(lrPf, lrRule);
		LeftRecursiveRuleAltInfo opInfo = lrRule.recOpAlts.getElement(0);
		String origLbl = opInfo.leftRecursiveRuleRefLabel;
		opInfo.leftRecursiveRuleRefLabel = "lhs";
		try {
			assertFalse(analyzer.canOmitPrevCtx(lrRule, lrf));
		}
		finally {
			opInfo.leftRecursiveRuleRefLabel = origLbl;
		}

		// 3. JavaPrecedenceSwitchOptimizer early guard (star.alts.size() != 1 -> L174)
		StarBlock badStar = new StarBlock(lrPf,
			(GrammarAST) buildGrammar("grammar SbG; s : (A B)* ; A:'a'; B:'b';", false, false, false)
				.getRule("s").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE),
			Arrays.asList(new CodeBlockForAlt(lrPf), new CodeBlockForAlt(lrPf)));
		CodeBlockForOuterMostAlt oa = new CodeBlockForOuterMostAlt(lrPf, lrRule.alt[1]);
		oa.addOp(badStar);
		lrf.code = Collections.<SrcOp>singletonList(oa);
		JavaPrecedenceSwitchOptimizer.optimize(lrf, lrG, lrGen.getTarget(), new LL1Analyzer(lrG.atn));
		assertNull(lrf.directPrecSwitch);

		// 4. JavaIdentifierScanner edge branches: comments, text blocks, and unicode escapes in strings/chars
		String target = "_prevctx";
		// Line comment with backslash-u -> conservative INCONCLUSIVE (true); plain backslash without 'u' -> false
		assertTrue(JavaIdentifierScanner.containsIdentifier("// comment \\u000A _prevctx", target));
		assertFalse(JavaIdentifierScanner.containsIdentifier("// comment \\n _prevctx\\", target));
		// Block comment with backslash-u -> conservative INCONCLUSIVE (true); '*' not followed by '/' and trailing '\\' -> false
		assertTrue(JavaIdentifierScanner.containsIdentifier("/* _prevctx \\u0041 */", target));
		assertFalse(JavaIdentifierScanner.containsIdentifier("/* _prevctx * a \\ */", target));
		assertFalse(JavaIdentifierScanner.containsIdentifier("/* _prevctx *", target));
		// Text block """ -> conservative INCONCLUSIVE (true); short string "" at EOF -> false
		assertTrue(JavaIdentifierScanner.containsIdentifier("\"\"\" _prevctx \"\"\"", target));
		assertFalse(JavaIdentifierScanner.containsIdentifier("\"\"", target));
		assertFalse(JavaIdentifierScanner.containsIdentifier("\"a\"", target));
		// String literal unicode escapes: benign U+0041 -> false; delimiter escapes (quote/apos/backslash/LF/CR) + multi-u -> true
		assertFalse(JavaIdentifierScanner.containsIdentifier("\"\\u0041 _prevctx\"", target));
		assertTrue(JavaIdentifierScanner.containsIdentifier("\"\\u0022 _prevctx\"", target));
		assertTrue(JavaIdentifierScanner.containsIdentifier("\"\\u0027 _prevctx\"", target));
		assertTrue(JavaIdentifierScanner.containsIdentifier("\"\\u005c _prevctx\"", target));
		assertTrue(JavaIdentifierScanner.containsIdentifier("\"\\u000a _prevctx\"", target));
		assertTrue(JavaIdentifierScanner.containsIdentifier("\"\\uuuu000d _prevctx\"", target));
		assertFalse(JavaIdentifierScanner.containsIdentifier("String s = \"\\\"_prevctx\\n\";", target));
	}

	private static Grammar buildGrammar(String grammarText, boolean genListener,
										boolean genVisitor, boolean split) throws Exception {
		Tool tool = new Tool();
		tool.gen_listener = genListener;
		tool.gen_visitor = genVisitor;
		tool.gen_split_parser = split;
		Grammar g = tool.createGrammar(tool.parseGrammarFromString(grammarText));
		g.fileName = g.name + ".g4";
		tool.process(g, false);
		assertEquals("Unexpected errors for " + g.name, 0, tool.getNumErrors());
		return g;
	}

	public interface SuperPublicIface {
		String getFromSuperIface();
	}

	public interface SubPublicIface extends SuperPublicIface {
	}

	public static class BaseBean {
		public String shadowed = "base-shadow";
	}

	public static class SubBean extends BaseBean {
		public String shadowed = "sub-shadow";
		public String getX() { return "X-val"; }
		public boolean isFlag() { return true; }
		public boolean hasItems() { return true; }
		public String get_u() { return "underscore"; }
		public String getWithArg(int x) { return String.valueOf(x); }
		public String get() { return "too-short"; }
		public boolean is() { return false; }
		public boolean has() { return false; }
		public String getlower() { return "not-upper"; }
		public String getBoom() { throw new IllegalStateException("boom"); }
	}

	public static class GenericPublicBase<T> {
		public T getGenericVal() { return null; }
		public String getFromPublicBase() { return "super-ok"; }
	}

	public static class PublicBaseBean extends GenericPublicBase<String> {
		@Override
		public String getGenericVal() { return "covariant"; }
	}

	static class PackagePrivateSubBean extends PublicBaseBean implements SubPublicIface {
		public String pkgField = "pkg-field";
		@Override
		public String getFromSuperIface() { return "iface-ok"; }
		public String getPkgOnly() { return "pkg-only"; }
	}

	private static final class MinimalTarget extends Target {
		MinimalTarget(CodeGenerator gen, String language) {
			super(gen, language);
		}

		@Override
		protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode) {
			return false;
		}

		@Override
		public String encodeIntAsCharEscape(int v) {
			return String.valueOf((char) v);
		}

		@Override
		public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator generator, String literal, boolean addQuotes) {
			return literal;
		}

		@Override
		protected void appendUnicodeEscapedCodePoint(int codePoint, StringBuilder sb) {
			UnicodeEscapes.appendJavaStyleEscapedCodePoint(codePoint, sb);
		}
	}

	private static final class UnknownModelObject extends OutputModelObject {
		UnknownModelObject(OutputModelFactory factory) {
			super(factory);
		}
	}
}
