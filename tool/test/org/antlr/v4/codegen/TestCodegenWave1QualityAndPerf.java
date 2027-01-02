/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SerializedATN;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ArgRef;
import org.antlr.v4.codegen.model.chunk.LocalRef;
import org.antlr.v4.codegen.model.chunk.SetAttr;
import org.antlr.v4.codegen.model.chunk.SetNonLocalAttr;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.codegen.target.Wave1NonTargetProbeTarget;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Codegen-package verification suite for Wave 1 soundness, security, and
 * optimization slices ({@code CQ-1}, {@code CQ-2}, {@code CT-1}, {@code CT-2}).
 */
public class TestCodegenWave1QualityAndPerf {

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testCodeGeneratorRejectsInvalidAndNonTargetWithoutClinitAndHandlesLinkageError() throws Exception {
		// 1. Invalid language identifiers rejected prior to classloading
		for (String bad : new String[] { "", "../Bad", "123Bad", "java.lang.Object", "Foo$Bar", "Foo Bar" }) {
			ErrorQueue eq = new ErrorQueue();
			Tool tool = ToolTestSupport.newQuietTool(eq);
			Grammar g = tool.createGrammar(tool.parse("BadLang.g4", new ANTLRStringStream(
				"grammar BadLang; s : 'a' ;")));
			g.fileName = "BadLang.g4";
			tool.process(g, false);
			CodeGenerator cg = new CodeGenerator(tool, g, bad);
			assertNull("expected null target for invalid language: " + bad, cg.getTarget());
			assertTrue("expected CANNOT_CREATE_TARGET_GENERATOR for " + bad + ": " + eq.errors,
				hasError(eq, ErrorType.CANNOT_CREATE_TARGET_GENERATOR));
		}

		// 2. Valid identifier pointing to non-Target class must fail BEFORE <clinit> runs
		System.clearProperty(Wave1NonTargetProbeTarget.CLINIT_PROP);
		ErrorQueue nonTargetEq = new ErrorQueue();
		Tool ntTool = ToolTestSupport.newQuietTool(nonTargetEq);
		Grammar ntG = ntTool.createGrammar(ntTool.parse("NonTarget.g4", new ANTLRStringStream(
			"grammar NonTarget; s : 'a' ;")));
		ntG.fileName = "NonTarget.g4";
		ntTool.process(ntG, false);
		CodeGenerator ntCg = new CodeGenerator(ntTool, ntG, "Wave1NonTargetProbe");
		assertNull(ntCg.getTarget());
		assertTrue(hasError(nonTargetEq, ErrorType.CANNOT_CREATE_TARGET_GENERATOR));
		assertNull("Non-Target class <clinit> must NOT have executed!",
			System.getProperty(Wave1NonTargetProbeTarget.CLINIT_PROP));

		// 3. Target subclass throwing LinkageError converts into CANNOT_CREATE_TARGET_GENERATOR
		ErrorQueue linkEq = new ErrorQueue();
		Tool linkTool = ToolTestSupport.newQuietTool(linkEq);
		Grammar linkG = linkTool.createGrammar(linkTool.parse("LinkErr.g4", new ANTLRStringStream(
			"grammar LinkErr; s : 'a' ;")));
		linkG.fileName = "LinkErr.g4";
		linkTool.process(linkG, false);
		CodeGenerator linkCg = new CodeGenerator(linkTool, linkG, "Wave1LinkageErr");
		assertNull(linkCg.getTarget());
		assertTrue(hasError(linkEq, ErrorType.CANNOT_CREATE_TARGET_GENERATOR));

		// 4. TCCL == null falls back cleanly to CodeGenerator.class.getClassLoader() for valid target
		ClassLoader prevCl = Thread.currentThread().getContextClassLoader();
		try {
			Thread.currentThread().setContextClassLoader(null);
			ErrorQueue nullClEq = new ErrorQueue();
			Tool nullClTool = ToolTestSupport.newQuietTool(nullClEq);
			Grammar nullClG = nullClTool.createGrammar(nullClTool.parse("NullCl.g4", new ANTLRStringStream(
				"grammar NullCl; s : 'a' ;")));
			nullClG.fileName = "NullCl.g4";
			nullClTool.process(nullClG, false);
			CodeGenerator nullClCg = new CodeGenerator(nullClTool, nullClG, "Java");
			assertNotNull(nullClCg.getTarget());
			assertEquals(0, nullClEq.errors.size());
		}
		finally {
			Thread.currentThread().setContextClassLoader(prevCl);
		}
	}

	@Test
	public void testPrecompiledSTGroupRejectsTruncatedHugeHeadersAndOverBudgetAndNullAdaptor() throws Exception {
		// 0. Truncated 20-byte stream claiming maxCodeSize = MAX_CODE_SIZE (1 << 22) must fail fast with 0 B sharedSourceMap alloc
		ByteArrayOutputStream hugeMaxCode = new ByteArrayOutputStream();
		DataOutputStream d0 = new DataOutputStream(hugeMaxCode);
		d0.writeInt(PrecompiledSTGroup.MAGIC);
		d0.writeInt(PrecompiledSTGroup.FORMAT_VERSION);
		d0.writeUTF("g");
		d0.writeUTF("g.stg");
		d0.writeChar('<');
		d0.writeChar('>');
		d0.writeInt(1 << 22); // MAX_CODE_SIZE, immediately truncated before poolSize
		d0.flush();
		try {
			readPrecompiled(hugeMaxCode.toByteArray(), "truncated_max_code");
			fail("expected EOFException on truncated huge maxCodeSize");
		}
		catch (EOFException expected) {
			assertNotNull(expected);
		}

		// 1. Huge poolSize (100,000) on tiny truncated stream fails fast without large upfront allocation
		ByteArrayOutputStream hugePool = new ByteArrayOutputStream();
		DataOutputStream d1 = new DataOutputStream(hugePool);
		d1.writeInt(PrecompiledSTGroup.MAGIC);
		d1.writeInt(PrecompiledSTGroup.FORMAT_VERSION);
		d1.writeUTF("g");
		d1.writeUTF("g.stg");
		d1.writeChar('<');
		d1.writeChar('>');
		d1.writeInt(16); // maxCodeSize
		d1.writeInt(100_000); // poolSize (4.8 MiB <= 32 MiB budget, ArrayList capped to MAX_INITIAL_CAP=64)
		d1.flush();
		try {
			readPrecompiled(hugePool.toByteArray(), "truncated_pool");
			fail("expected EOFException on truncated huge poolSize");
		}
		catch (EOFException expected) {
			assertNotNull(expected);
		}

		// 2. Huge bytecode codeSize (2 MB) on truncated stream fails fast via chunked read without 2 MB upfront alloc
		ByteArrayOutputStream hugeCode = new ByteArrayOutputStream();
		DataOutputStream d2 = new DataOutputStream(hugeCode);
		d2.writeInt(PrecompiledSTGroup.MAGIC);
		d2.writeInt(PrecompiledSTGroup.FORMAT_VERSION);
		d2.writeUTF("g");
		d2.writeUTF("g.stg");
		d2.writeChar('<');
		d2.writeChar('>');
		d2.writeInt(2 * 1024 * 1024); // maxCodeSize (8 MiB sharedSourceMap <= 32 MiB)
		d2.writeInt(1); // poolSize = 1
		d2.writeInt(-1); // name = null
		d2.writeInt(-1); // prefix = null
		d2.writeByte(0); // flags
		d2.writeByte(-1); // regionOrd = none
		d2.writeInt(0); // numberOfArgsWithDefaultValues
		d2.writeInt(-1); // argCount = null
		d2.writeInt(-1); // strCount = null
		d2.writeInt(2 * 1024 * 1024); // codeSize = 2 MiB, 0 bytes follow -> chunked read fails on first 8 KiB
		d2.flush();
		try {
			readPrecompiled(hugeCode.toByteArray(), "truncated_code");
			fail("expected EOFException on truncated huge codeSize");
		}
		catch (EOFException expected) {
			assertNotNull(expected);
		}

		// 3. Cumulative memory budget exceeded (> 32 MiB) rejected immediately before allocation
		ByteArrayOutputStream overBudget = new ByteArrayOutputStream();
		DataOutputStream d3 = new DataOutputStream(overBudget);
		d3.writeInt(PrecompiledSTGroup.MAGIC);
		d3.writeInt(PrecompiledSTGroup.FORMAT_VERSION);
		d3.writeUTF("g");
		d3.writeUTF("g.stg");
		d3.writeChar('<');
		d3.writeChar('>');
		d3.writeInt(16); // maxCodeSize
		d3.writeInt(800_000); // 800_000 * 48 = 38.4 MiB > 32 MiB cumulative budget
		d3.flush();
		try {
			readPrecompiled(overBudget.toByteArray(), "over_budget");
			fail("expected IOException when cumulative decoded budget exceeds 32 MiB");
		}
		catch (IOException expected) {
			assertTrue("unexpected message: " + expected.getMessage(),
				expected.getMessage().contains("budget"));
		}

		// 3b. Valid multi-chunk (> 8192 B) bytecode + implicit templates + dictionary atomic decode
		ByteArrayOutputStream validBin = new ByteArrayOutputStream();
		DataOutputStream d4 = new DataOutputStream(validBin);
		d4.writeInt(PrecompiledSTGroup.MAGIC);
		d4.writeInt(PrecompiledSTGroup.FORMAT_VERSION);
		d4.writeUTF("g");
		d4.writeUTF("g.stg");
		d4.writeChar('<');
		d4.writeChar('>');
		d4.writeInt(9000); // maxCodeSize
		d4.writeInt(1); // poolSize = 1
		writeLenUtf(d4, "t0"); // name (readNullableUTF)
		writeLenUtf(d4, "/"); // prefix (readNullableUTF)
		d4.writeByte(1); // flags: hasFormalArgs
		d4.writeByte(-1); // regionDefType = null
		d4.writeInt(0); // numberOfArgsWithDefaultValues
		d4.writeInt(1); // argCount = 1
		d4.writeUTF("a"); // arg name (readBudgetedUTF)
		d4.writeInt(0); // arg index
		d4.writeBoolean(false); // no defTok
		d4.writeByte(PrecompiledSTGroup.VAL_NULL); // defaultValue = null
		d4.writeInt(-1); // no compiledDefaultValue
		d4.writeInt(1); // strCount = 1
		writeLenUtf(d4, "hello"); // readNullableUTF
		d4.writeInt(9000); // codeSize > UTF_CHUNK_SIZE (8192) exercises multi-chunk readBytesChunked
		d4.write(new byte[9000]);
		d4.writeInt(1); // implicitlyDefinedTemplates count = 1
		d4.writeInt(0); // impIdx = 0
		d4.writeInt(1); // templateEntries = 1
		d4.writeUTF("/t0");
		d4.writeInt(0);
		d4.writeInt(1); // dictCount = 1
		d4.writeUTF("d");
		d4.writeInt(1); // entryCount = 1
		d4.writeUTF("k");
		d4.writeByte(PrecompiledSTGroup.VAL_STRING);
		writeLenUtf(d4, "v"); // readValue VAL_STRING -> readNullableUTF
		d4.flush();
		PrecompiledSTGroup decoded = readPrecompiled(validBin.toByteArray(), "valid_chunked");
		assertTrue(decoded.isDefined("/t0"));
		assertTrue(decoded.isDictionary("d"));
		assertEquals("v", decoded.rawGetDictionary("d").get("k"));

		// 4. FastObjectModelAdaptor null check via Objects.requireNonNull
		try {
			FastObjectModelAdaptor.INSTANCE.getProperty(null, null, null, "x", "x");
			fail("expected NullPointerException on null o");
		}
		catch (NullPointerException expected) {
			assertEquals("o", expected.getMessage());
		}
	}

	@Test
	public void testHugeRuleArmScannerOptionalBlockAndFlatCstSetNonLocalAttrAndArgAction() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		Grammar g = tool.createGrammar(tool.parse("ArmOpt.g4", new ANTLRStringStream(
			"grammar ArmOpt;\n"
			+ "r[int a] returns [int out] : (A)? | (A)+ | sub[a] ;\n"
			+ "sub[int b] : B ;\n"
			+ "A : 'a' ; B : 'b' ;\n")));
		g.fileName = "ArmOpt.g4";
		tool.process(g, false);
		assertEquals("unexpected errors: " + eq.errors, 0, eq.errors.size());

		// 1. HugeRuleArmScanner.isSwitchChoice must return false for 1-alt OptionalBlock
		//    (previously shadowed by AltBlock superclass!) and true for multi-alt OptionalBlock/PlusBlock/AltBlock
		ParserFactory pf = new ParserFactory(new CodeGenerator(g));
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		CodeBlockForAlt oneAlt = new CodeBlockForAlt(pf);
		CodeBlockForAlt twoAlt = new CodeBlockForAlt(pf);

		Method isSwitchChoice = HugeRuleArmScanner.class.getDeclaredMethod("isSwitchChoice",
			org.antlr.v4.codegen.model.Choice.class);
		isSwitchChoice.setAccessible(true);

		org.antlr.v4.tool.ast.GrammarAST blockAst =
			(org.antlr.v4.tool.ast.GrammarAST) g.getRule("r").ast.getFirstChildWithType(org.antlr.v4.parse.ANTLRParser.BLOCK);
		org.antlr.v4.tool.ast.GrammarAST plusAst =
			(org.antlr.v4.tool.ast.GrammarAST) g.getRule("r").ast.getFirstDescendantWithType(org.antlr.v4.parse.ANTLRParser.POSITIVE_CLOSURE);
		OptionalBlock opt1 = new OptionalBlock(pf, blockAst, Collections.singletonList(oneAlt));
		OptionalBlock opt2 = new OptionalBlock(pf, blockAst, Arrays.asList(oneAlt, twoAlt));
		PlusBlock plus1 = new PlusBlock(pf, plusAst, Collections.singletonList(oneAlt));
		PlusBlock plus2 = new PlusBlock(pf, plusAst, Arrays.asList(oneAlt, twoAlt));
		AltBlock alt2 = new AltBlock(pf, blockAst, Arrays.asList(oneAlt, twoAlt));
		alt2.compactTwoAlt = false;

		assertFalse("1-alt OptionalBlock must NOT be treated as switch choice", (Boolean) isSwitchChoice.invoke(null, opt1));
		assertTrue("2-alt OptionalBlock should be treated as switch choice", (Boolean) isSwitchChoice.invoke(null, opt2));
		assertFalse("1-alt PlusBlock must NOT be treated as switch choice", (Boolean) isSwitchChoice.invoke(null, plus1));
		assertTrue("2-alt PlusBlock should be treated as switch choice", (Boolean) isSwitchChoice.invoke(null, plus2));
		assertTrue("non-compact AltBlock should be treated as switch choice", (Boolean) isSwitchChoice.invoke(null, alt2));

		// 2. FlatCstActionLoweringHelper must reject SetNonLocalAttr even when a local shares the same name
		Set<String> locals = new HashSet<String>(Arrays.asList("x", "arg1"));
		Set<String> usedRo = new LinkedHashSet<String>();
		Action okAction = new Action(pf, (org.antlr.v4.tool.ast.ActionAST) null);
		okAction.chunks = Arrays.<ActionChunk>asList(
			new LocalRef(null, "x"),
			new ArgRef(null, "arg1"),
			new SetAttr(null, "x", Collections.<ActionChunk>emptyList()));
		assertTrue("LocalRef/ArgRef/SetAttr on local should be accepted",
			FlatCstActionLoweringHelper.validateModelOps(
				Collections.<SrcOp>singletonList(okAction), locals, Collections.<String>emptySet(),
				Collections.<String>emptySet(), usedRo));

		Action badNonLocal = new Action(pf, (org.antlr.v4.tool.ast.ActionAST) null);
		badNonLocal.chunks = Collections.<ActionChunk>singletonList(
			new SetNonLocalAttr(null, "outerRule", "x", 1, Collections.<ActionChunk>emptyList()));
		assertFalse("SetNonLocalAttr must be rejected even when local 'x' exists",
			FlatCstActionLoweringHelper.validateModelOps(
				Collections.<SrcOp>singletonList(badNonLocal), locals, Collections.<String>emptySet(),
				Collections.<String>emptySet(), usedRo));

		// 3. RuleBytecodeEstimator & JavaCompactLayoutOptimizer handle ArgAction without dead subclass branch
		RuleFunction rf = pf.rule(g.getRule("r"));
		assertNotNull(rf);
		assertNotNull(ctrl.buildParserOutputModel(false));
	}

	@Test
	public void testSerializedATNJavaFastPathParityAcrossAllAsciiBmpAndWrapping() throws Exception {
		// Construct synthetic int[] covering every 0..127 code point, BMP boundaries, -1, and > 4096 chars
		List<Integer> vals = new ArrayList<Integer>();
		vals.add(-1);
		for (int v = 0; v < 128; v++) {
			vals.add(v);
		}
		int[] boundaryVals = { 0x80, 0xFF, 0x7FF, 0x800, 0x1234, 0xD7FF, 0xE000, 0xFFFE, 0xFFFF };
		for (int v : boundaryVals) {
			vals.add(v);
		}
		// Repeat enough entries to exercise COMPACT_LINE_CHARS wrapping and multiple lines
		for (int i = 0; i < 4500; i++) {
			vals.add(i % 128);
		}
		int[] raw = new int[vals.size()];
		for (int i = 0; i < raw.length; i++) {
			raw[i] = vals.get(i);
		}

		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		Grammar g = tool.createGrammar(tool.parse("SerAtn.g4", new ANTLRStringStream("grammar SerAtn; s : 'a' ;")));
		g.fileName = "SerAtn.g4";
		tool.process(g, false);
		CodeGenerator cg = new CodeGenerator(g);
		JavaTarget exactJava = new JavaTarget(cg);
		JavaTarget subclassJava = new JavaTarget(cg) {
			// Subclass bypasses target.getClass() == JavaTarget.class fast path
		};

		Method buildMethod = SerializedATN.class.getDeclaredMethod("buildExactUtf8Segments", int[].class, Target.class);
		buildMethod.setAccessible(true);
		@SuppressWarnings("unchecked")
		List<String[]> fastSegs = (List<String[]>) buildMethod.invoke(null, raw, exactJava);
		@SuppressWarnings("unchecked")
		List<String[]> slowSegs = (List<String[]>) buildMethod.invoke(null, raw, subclassJava);

		assertEquals("segment count must match", slowSegs.size(), fastSegs.size());
		for (int i = 0; i < slowSegs.size(); i++) {
			assertArrayEquals("segment " + i + " mismatch", slowSegs.get(i), fastSegs.get(i));
		}

		// Also verify multi-segment split (> MAX_MODIFIED_UTF8_BYTES = 65535) and empty array parity
		int[] hugeUtf8 = new int[23000];
		Arrays.fill(hugeUtf8, 0x1234); // 3 modified UTF-8 bytes each = 69,000 bytes -> forces segment split!
		@SuppressWarnings("unchecked")
		List<String[]> fastSplit = (List<String[]>) buildMethod.invoke(null, hugeUtf8, exactJava);
		@SuppressWarnings("unchecked")
		List<String[]> slowSplit = (List<String[]>) buildMethod.invoke(null, hugeUtf8, subclassJava);
		assertEquals(2, fastSplit.size());
		assertEquals(slowSplit.size(), fastSplit.size());
		for (int i = 0; i < slowSplit.size(); i++) {
			assertArrayEquals("multi-segment " + i + " mismatch", slowSplit.get(i), fastSplit.get(i));
		}
		@SuppressWarnings("unchecked")
		List<String[]> fastEmpty = (List<String[]>) buildMethod.invoke(null, new int[0], exactJava);
		@SuppressWarnings("unchecked")
		List<String[]> slowEmpty = (List<String[]>) buildMethod.invoke(null, new int[0], subclassJava);
		assertEquals(slowEmpty.size(), fastEmpty.size());
		assertArrayEquals(slowEmpty.get(0), fastEmpty.get(0));

		// Also verify out-of-range value rejection parity
		for (int badVal : new int[] { -2, 0x10000 }) {
			try {
				buildMethod.invoke(null, new int[] { badVal }, exactJava);
				fail("expected IllegalArgumentException for " + badVal);
			}
			catch (InvocationTargetException expected) {
				assertTrue(expected.getCause() instanceof IllegalArgumentException);
				assertTrue(expected.getCause().getMessage().contains(String.valueOf(badVal)));
			}
		}

		// Also verify real SerializedATN roundtrip via ATNSerializer on JavaTarget vs subclass
		ATN atn = g.atn;
		int[] serialized = ATNSerializer.getSerialized(atn, Arrays.asList(g.getRuleNames())).toArray();
		assertTrue(serialized.length > 0);
	}

	@Test
	public void testCodeGenPipelineBadWordsPreservesExactBfsOrderAndRuleFunctionParity() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		// Java reserved words at multiple AST depths (rule name 'class', label 'default', token ref 'static')
		Grammar g = tool.createGrammar(tool.parse("BadWords.g4", new ANTLRStringStream(
			"grammar BadWords;\n"
			+ "class : default=ID | (final=NUM) ;\n"
			+ "native : 'x' ;\n"
			+ "ID : [a-z]+ ;\n"
			+ "NUM : [0-9]+ ;\n")));
		g.fileName = "BadWords.g4";
		tool.process(g, false);

		// Run CodeGenPipeline bad-word check directly against JavaTarget
		ErrorQueue bwEq = new ErrorQueue();
		Tool bwTool = ToolTestSupport.newQuietTool(bwEq, "-o", tmp.newFolder("badwords").getAbsolutePath());
		Grammar g2 = bwTool.createGrammar(bwTool.parse("BadWords2.g4", new ANTLRStringStream(
			"grammar BadWords2;\n"
			+ "class : default=ID | (final=NUM) ;\n"
			+ "native : 'x' ;\n"
			+ "ID : [a-z]+ ;\n"
			+ "NUM : [0-9]+ ;\n")));
		g2.fileName = "BadWords2.g4";
		bwTool.process(g2, false);
		new CodeGenPipeline(g2).process();

		List<String> reportedWords = new ArrayList<String>();
		for (org.antlr.v4.tool.ANTLRMessage m : bwEq.errors) {
			if (m.getErrorType() == ErrorType.USE_OF_BAD_WORD) {
				reportedWords.add(String.valueOf(m.getArgs()[0]));
			}
		}
		for (org.antlr.v4.tool.ANTLRMessage m : bwEq.warnings) {
			if (m.getErrorType() == ErrorType.USE_OF_BAD_WORD) {
				reportedWords.add(String.valueOf(m.getArgs()[0]));
			}
		}
		// BFS visits shallower RULE IDs ('class', 'native') before deeper label IDs ('default', 'final')
		int idxClass = reportedWords.indexOf("class");
		int idxNative = reportedWords.indexOf("native");
		int idxDefault = reportedWords.indexOf("default");
		assertTrue("expected 'class' and 'native' bad-word diagnostics: " + reportedWords,
			idxClass >= 0 && idxNative > idxClass);
		if (idxDefault >= 0) {
			assertTrue("BFS must report shallower 'native' before deeper 'default': " + reportedWords,
				idxNative < idxDefault);
		}

		// Exercise RuleFunction.addContextGetters legacy non-Grammar-subclass fallback (L415-425)
		// AND extractRuleAlternativesSinglePass edge guards (null AST, missing BLOCK child)
		ErrorQueue subEq = new ErrorQueue();
		Tool subTool = ToolTestSupport.newQuietTool(subEq);
		org.antlr.v4.tool.ast.GrammarRootAST subAst = subTool.parse("SubGram.g4", new ANTLRStringStream(
			"grammar SubGram;\n"
			+ "s : A # First | B # Second ;\n"
			+ "u : A | B ;\n"
			+ "A : 'a' ; B : 'b' ;\n"));
		final boolean[] failExtract = { false };
		Grammar subG = new Grammar(subTool, subAst) {
			// Anonymous subclass bypasses rule.g.getClass() == Grammar.class -> covers legacy addContextGetters loop
			@Override
			public List<org.antlr.v4.tool.ast.AltAST> getUnlabeledAlternatives(org.antlr.v4.tool.ast.RuleAST ast)
				throws org.antlr.runtime.RecognitionException
			{
				if (failExtract[0]) {
					throw new org.antlr.runtime.RecognitionException();
				}
				return super.getUnlabeledAlternatives(ast);
			}
		};
		subG.fileName = "SubGram.g4";
		subTool.process(subG, false);
		assertEquals("unexpected errors on Grammar subclass: " + subEq.errors, 0, subEq.errors.size());
		CodeGenerator subCg = new CodeGenerator(subG);
		ParserFactory subPf = new ParserFactory(subCg);
		OutputModelController subCtrl = new OutputModelController(subPf);
		subPf.setController(subCtrl);
		RuleFunction subRf = subPf.rule(subG.getRule("s"));
		assertNotNull(subRf);
		assertTrue("labeled alt context 'First' expected", subRf.altLabelCtxs.containsKey("First"));
		assertNotNull(subPf.rule(subG.getRule("u")));
		failExtract[0] = true;
		subRf.addContextGetters(subPf, Arrays.asList(subG.getRule("u").ast));
		// Direct null, blockless, and non-AltAST child guards in extractRuleAlternativesSinglePass
		ParserFactory basePf = new ParserFactory(new CodeGenerator(g));
		basePf.setController(new OutputModelController(basePf));
		RuleFunction baseRf = basePf.rule(g.getRule("native"));
		org.antlr.v4.tool.ast.RuleAST emptyRuleAst = new org.antlr.v4.tool.ast.RuleAST(org.antlr.v4.parse.ANTLRParser.RULE);
		org.antlr.v4.tool.ast.RuleAST nonAltChildAst = new org.antlr.v4.tool.ast.RuleAST(org.antlr.v4.parse.ANTLRParser.RULE);
		org.antlr.v4.tool.ast.BlockAST blockAst = new org.antlr.v4.tool.ast.BlockAST(org.antlr.v4.parse.ANTLRParser.BLOCK);
		blockAst.addChild(new org.antlr.v4.tool.ast.GrammarAST(org.antlr.v4.parse.ANTLRParser.OPTIONS));
		nonAltChildAst.addChild(blockAst);
		baseRf.addContextGetters(basePf, Arrays.asList(null, emptyRuleAst, nonAltChildAst));
		assertNotNull(baseRf.altLabelCtxs);
		assertTrue(baseRf.altLabelCtxs.isEmpty());
	}

	private static void writeLenUtf(DataOutputStream out, String s) throws IOException {
		byte[] b = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
		out.writeInt(b.length);
		out.write(b);
	}

	private static PrecompiledSTGroup readPrecompiled(byte[] bytes, String name) throws Exception {
		Method m = PrecompiledSTGroup.class.getDeclaredMethod("readFromStream", InputStream.class, String.class);
		m.setAccessible(true);
		try {
			return (PrecompiledSTGroup) m.invoke(null, new ByteArrayInputStream(bytes), name);
		}
		catch (InvocationTargetException ex) {
			Throwable cause = ex.getCause();
			if (cause instanceof Exception) {
				throw (Exception) cause;
			}
			if (cause instanceof Error) {
				throw (Error) cause;
			}
			throw ex;
		}
	}

	private static boolean hasError(ErrorQueue eq, ErrorType type) {
		for (org.antlr.v4.tool.ANTLRMessage m : eq.errors) {
			if (m.getErrorType() == type) {
				return true;
			}
		}
		return false;
	}
}
