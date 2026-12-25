/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.PrecompiledSTGroup;
import org.antlr.v4.codegen.PrecompiledSTGroupGenerator;
import org.antlr.v4.codegen.target.JavaTarget;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.stringtemplate.v4.ModelAdaptor;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupFile;
import org.stringtemplate.v4.misc.Aggregate;
import org.stringtemplate.v4.misc.STNoSuchPropertyException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies Iteration 4 Tool optimizations: precompiled {@code .stg.bin}
 * template bit-identity against text {@code .stg} fallback ({@code -XdbgST}),
 * {@link PrecompiledSTGroupGenerator} round-trip serialization, reloadable
 * {@code unload()}, corrupt-stream bounds checks, lock-free
 * {@code FastObjectModelAdaptor} JDK 8/17/25 accessibility and precedence,
 * {@link JavaTarget#encodeIntAsCharEscape(int)} full-BMP parity, and
 * {@code @leftfactor} compatibility.
 */
public class TestPrecompiledTemplatesAndFastAdaptor {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private static final String SAMPLE_GRAMMAR =
		"grammar Calc;\n"
		+ "prog : stat+ EOF ;\n"
		+ "stat : expr ';' # PrintExpr\n"
		+ "     | ID '=' expr ';' # Assign\n"
		+ "     ;\n"
		+ "expr : expr op=('*'|'/') expr # MulDiv\n"
		+ "     | expr op=('+'|'-') expr # AddSub\n"
		+ "     | INT # Int\n"
		+ "     | ID # Id\n"
		+ "     | '(' expr ')' # Parens\n"
		+ "     ;\n"
		+ "ID : [a-zA-Z]+ ;\n"
		+ "INT : [0-9]+ ;\n"
		+ "WS : [ \\t\\r\\n]+ -> skip ;\n";

	@Test
	public void precompiledAndTextTemplatesProduceBitIdenticalJavaAndSplitOutputs() throws Exception {
		File gFile = writeGrammar("Calc.g4", SAMPLE_GRAMMAR);

		// 1. Default monolithic Java output: precompiled (.stg.bin) vs text (.stg via trackCreationEvents)
		File outBin = tmp.newFolder("out-bin");
		File outTxt = tmp.newFolder("out-txt");
		runTool(gFile, outBin, false, false);
		runTool(gFile, outTxt, true, false);
		assertDirsBitIdentical(outTxt, outBin);

		// 2. -split-parser output: precompiled (JavaSplitParser.stg.bin) vs text (.stg)
		File outSplitBin = tmp.newFolder("out-split-bin");
		File outSplitTxt = tmp.newFolder("out-split-txt");
		runTool(gFile, outSplitBin, false, true);
		runTool(gFile, outSplitTxt, true, true);
		assertDirsBitIdentical(outSplitTxt, outSplitBin);
	}

	@Test
	public void precompiledGroupMetadataUnloadReloadAndAdaptorDispatch() {
		assertNull(PrecompiledSTGroup.loadResource("org/antlr/v4/tool/templates/does-not-exist.stg.bin"));

		PrecompiledSTGroup g = PrecompiledSTGroup.loadResource("org/antlr/v4/tool/templates/codegen/Java/Java.stg.bin");
		assertNotNull(g);
		assertEquals("Java", g.getName());
		assertEquals("org/antlr/v4/tool/templates/codegen/Java/Java.stg", g.getFileName());
		assertTrue(g.isDefined("ParserFile"));
		assertTrue(g.isDictionary("javaTypeInitMap"));
		assertTrue(g.isDictionary("isZero"));

		// Verify unload() cleanly reloads on demand (matching STGroupFile contract)
		int originalCount = g.getTemplateNames().size();
		assertTrue(originalCount > 50);
		g.unload();
		assertTrue(g.isDefined("ParserFile"));
		assertTrue(g.isDictionary("javaTypeInitMap"));
		assertEquals(originalCount, g.getTemplateNames().size());
		// Also verify unload() -> raw getInstanceOf() reloads via load(String)
		g.unload();
		assertNotNull(g.getInstanceOf("ParserFile"));
		// Also verify unload() -> isDictionary() triggers reload first
		g.unload();
		assertTrue(g.isDictionary("isZero"));

		// Verify Map / ST / Aggregate / Object property resolution with FastObjectModelAdaptor
		SampleBean bean = new SampleBean();
		ST inner = new ST(g, "<val>");
		inner.add("val", "stAttr");
		Aggregate agg = new Aggregate();
		agg.properties.put("k", "av");
		ST st = new ST(g, "<b.getterWins>,<b.isWins>,<b.hasWins>,<b.fieldOnly>,<b.GetterWins>,<m.k>,<ag.k>,<s.val>");
		st.add("b", bean);
		st.add("m", Collections.singletonMap("k", "mv"));
		st.add("ag", agg);
		st.add("s", inner);
		assertEquals("fromGet,true,true,fieldVal,fromGet,mv,av,stAttr", st.render());

		// Missing property throws STNoSuchPropertyException matching ObjectModelAdaptor message
		ModelAdaptor<? super SampleBean> adaptor = g.getModelAdaptor(SampleBean.class);
		try {
			adaptor.getProperty(null, st, bean, "noSuchProp", "noSuchProp");
			fail("Expected STNoSuchPropertyException");
		}
		catch (STNoSuchPropertyException expected) {
			assertTrue(expected.getMessage().contains(SampleBean.class.getName() + ".noSuchProp"));
		}

		// Custom adaptor registration disables fast-path bypass cleanly
		g.registerModelAdaptor(SampleBean.class, new ModelAdaptor<SampleBean>() {
			@Override
			public Object getProperty(org.stringtemplate.v4.Interpreter interp, ST self, SampleBean o, Object property, String propertyName) {
				return "custom:" + propertyName;
			}
		});
		ST stCustom = new ST(g, "<b.fieldOnly>");
		stCustom.add("b", bean);
		assertEquals("custom:fieldOnly", stCustom.render());
	}

	@Test
	@SuppressWarnings("unchecked")
	public void fastObjectModelAdaptorHandlesJdkEncapsulatedClassesInterfacesBridgesAndErrors() {
		PrecompiledSTGroup g = PrecompiledSTGroup.loadResource("org/antlr/v4/tool/templates/codegen/Java/Java.stg.bin");
		assertNotNull(g);

		// Non-public JDK java.base classes implementing public interfaces (must work on JDK 8/17/25 without --add-opens)
		List<String> emptyList = Collections.emptyList();
		List<String> unmodList = Collections.unmodifiableList(new ArrayList<String>(Arrays.asList("a", "b")));
		Set<String> unmodSet = Collections.unmodifiableSet(Collections.singleton("x"));
		List<String> arraysList = Arrays.asList("p", "q");
		Map<String, String> hashMap = new HashMap<String, String>();
		hashMap.put("hk", "hv");
		Map.Entry<String, String> hashNode = hashMap.entrySet().iterator().next();

		ModelAdaptor<Object> emptyAd = (ModelAdaptor<Object>) g.getModelAdaptor((Class) emptyList.getClass());
		assertEquals(Boolean.TRUE, emptyAd.getProperty(null, null, emptyList, "empty", "empty"));

		ModelAdaptor<Object> unmodListAd = (ModelAdaptor<Object>) g.getModelAdaptor((Class) unmodList.getClass());
		assertEquals(Boolean.FALSE, unmodListAd.getProperty(null, null, unmodList, "empty", "empty"));

		ModelAdaptor<Object> unmodSetAd = (ModelAdaptor<Object>) g.getModelAdaptor((Class) unmodSet.getClass());
		assertEquals(Boolean.FALSE, unmodSetAd.getProperty(null, null, unmodSet, "empty", "empty"));

		ModelAdaptor<Object> arraysListAd = (ModelAdaptor<Object>) g.getModelAdaptor((Class) arraysList.getClass());
		assertEquals(Boolean.FALSE, arraysListAd.getProperty(null, null, arraysList, "empty", "empty"));

		ModelAdaptor<Object> nodeAd = (ModelAdaptor<Object>) g.getModelAdaptor((Class) hashNode.getClass());
		assertEquals("hk", nodeAd.getProperty(null, null, hashNode, "key", "key"));
		assertEquals("hv", nodeAd.getProperty(null, null, hashNode, "value", "value"));

		// Private concrete class implementing public interface (resolves via interface without setAccessible)
		PublicAccessor ifaceImpl = new PrivateInterfaceImpl();
		ModelAdaptor<Object> ifaceAd = (ModelAdaptor<Object>) g.getModelAdaptor((Class) ifaceImpl.getClass());
		assertEquals("ifaceValue", ifaceAd.getProperty(null, null, ifaceImpl, "label", "label"));
		assertEquals(Boolean.TRUE, ifaceAd.getProperty(null, null, ifaceImpl, "ready", "ready"));

		// Private concrete class with no public interface (falls back to setAccessible cleanly)
		PrivateStandaloneBean privateBean = new PrivateStandaloneBean();
		ModelAdaptor<Object> privAd = (ModelAdaptor<Object>) g.getModelAdaptor((Class) privateBean.getClass());
		assertEquals("secret", privAd.getProperty(null, null, privateBean, "token", "token"));
		assertEquals("privField", privAd.getProperty(null, null, privateBean, "raw", "raw"));

		// Covariant bridge override + subclass hidden field deterministic tie-breaking
		ChildOverride child = new ChildOverride();
		ModelAdaptor<Object> childAd = (ModelAdaptor<Object>) g.getModelAdaptor((Class) child.getClass());
		assertEquals("childCovariant", childAd.getProperty(null, null, child, "item", "item"));
		assertEquals("childField", childAd.getProperty(null, null, child, "shadowed", "shadowed"));

		// Error cases: null receiver -> NPE, null property -> STNoSuchPropertyException, throwing getter -> wrapped ITE
		try {
			childAd.getProperty(null, null, null, "item", "item");
			fail("Expected NullPointerException");
		}
		catch (NullPointerException expected) {
			// expected
		}
		try {
			childAd.getProperty(null, null, child, null, null);
			fail("Expected STNoSuchPropertyException");
		}
		catch (STNoSuchPropertyException expected) {
			// expected
		}
		try {
			childAd.getProperty(null, null, child, "boom", "boom");
			fail("Expected STNoSuchPropertyException on throwing getter");
		}
		catch (STNoSuchPropertyException expected) {
			assertTrue(expected.getCause() instanceof InvocationTargetException);
		}
	}

	@Test
	public void precompiledSTGroupGeneratorRoundTripsComplexFeaturesAndRejectsInvalidInputs() throws Exception {
		// 1. CLI usage validation
		try {
			PrecompiledSTGroupGenerator.main(new String[] { tmp.getRoot().getAbsolutePath() });
			fail("Expected IllegalArgumentException for < 2 args");
		}
		catch (IllegalArgumentException expected) {
			// expected
		}

		// 2. Rich .stg exercising aliases, regions (embedded + explicit), anonymous subtemplates,
		//    dictionaries (String, Boolean, DICT_KEY, empty list []), and formal args with
		//    compiledDefaultValue containing a nested anonymous subtemplate (codeSize > top-level template!)
		String richStg =
			"dict ::= [\n"
			+ "  \"str\": \"hello\",\n"
			+ "  \"flag\": true,\n"
			+ "  \"empty\": [],\n"
			+ "  default: key\n"
			+ "]\n"
			+ "tiny(x) ::= \"<x>\"\n"
			+ "aliasTiny ::= tiny\n"
			+ "withDefault(items, fmt={<items:{it|[<it>!<dict.(it)>]}; separator=\",\">}) ::= \"<fmt>\"\n"
			+ "outer(name) ::= \"<@hdr()>/<@box>BOX:<name><@end>\"\n"
			+ "@outer.hdr() ::= \"EXPLICIT:<name>\"\n";
		File stgFile = writeGrammar("RichFeatures.stg", richStg);
		File outDir = tmp.newFolder("gen-out");

		// PrecompiledSTGroupGenerator.main accepts filesystem path (STGroupFile loads file paths cleanly)
		PrecompiledSTGroupGenerator.main(new String[] { outDir.getAbsolutePath(), stgFile.getAbsolutePath() });
		File binFile = new File(outDir, stgFile.getAbsolutePath() + ".bin");
		assertTrue("Expected generated .stg.bin at " + binFile, binFile.isFile());

		STGroupFile textGroup = new STGroupFile(stgFile.getAbsolutePath());
		PrecompiledSTGroup binGroup = readBinaryFile(binFile);
		assertEquals(textGroup.getName(), binGroup.getName());
		assertEquals(textGroup.getFileName(), binGroup.getFileName());

		// Verify bit-identical rendering across alias, region override, dictionary, and compiledDefaultValue with anon subtemplate
		ST t1 = textGroup.getInstanceOf("aliasTiny"); t1.add("x", "abc");
		ST b1 = binGroup.getInstanceOf("aliasTiny"); b1.add("x", "abc");
		assertEquals(t1.render(), b1.render());

		ST t2 = textGroup.getInstanceOf("withDefault"); t2.add("items", Arrays.asList("str", "flag", "empty", "fallbackKey"));
		ST b2 = binGroup.getInstanceOf("withDefault"); b2.add("items", Arrays.asList("str", "flag", "empty", "fallbackKey"));
		assertEquals(t2.render(), b2.render());
		assertEquals("[str!hello],[flag!true],[empty!],[fallbackKey!fallbackKey]", b2.render());

		ST t3 = textGroup.getInstanceOf("outer"); t3.add("name", "world");
		ST b3 = binGroup.getInstanceOf("outer"); b3.add("name", "world");
		assertEquals(t3.render(), b3.render());
		assertEquals("EXPLICIT:world/BOX:world", b3.render());

		// 3. Invalid .stg syntax fails compilation fast with IOException
		File badStg = writeGrammar("Broken.stg", "broken( ::= << unclosed");
		try {
			PrecompiledSTGroupGenerator.main(new String[] { outDir.getAbsolutePath(), badStg.getAbsolutePath() });
			fail("Expected IOException for syntax-error .stg");
		}
		catch (IOException expected) {
			assertTrue(expected.getMessage().contains("Errors compiling ST4 template group"));
		}
	}

	@Test
	public void precompiledSTGroupRejectsCorruptAndOutOfBoundsStreams() throws Exception {
		// Bad magic
		assertCorruptStreamRejected(buildBytes(0xDEADBEEF, 1));
		// Bad version
		assertCorruptStreamRejected(buildBytes(0x53543442, 99));

		// Negative maxCodeSize
		ByteArrayOutputStream bos = new ByteArrayOutputStream();
		DataOutputStream dos = new DataOutputStream(bos);
		dos.writeInt(0x53543442);
		dos.writeInt(1);
		dos.writeUTF("g");
		dos.writeUTF("g.stg");
		dos.writeChar('<');
		dos.writeChar('>');
		dos.writeInt(0); // invalid: must be >= 1
		dos.flush();
		assertCorruptStreamRejected(bos.toByteArray());

		// Out-of-bounds poolSize
		bos.reset();
		dos = new DataOutputStream(bos);
		dos.writeInt(0x53543442);
		dos.writeInt(1);
		dos.writeUTF("g");
		dos.writeUTF("g.stg");
		dos.writeChar('<');
		dos.writeChar('>');
		dos.writeInt(4);
		dos.writeInt(-5); // invalid poolSize
		dos.flush();
		assertCorruptStreamRejected(bos.toByteArray());

		// Out-of-bounds regionDefType ordinal inside pool[0]
		bos.reset();
		dos = new DataOutputStream(bos);
		dos.writeInt(0x53543442);
		dos.writeInt(1);
		dos.writeUTF("g");
		dos.writeUTF("g.stg");
		dos.writeChar('<');
		dos.writeChar('>');
		dos.writeInt(4);
		dos.writeInt(1); // poolSize = 1
		dos.writeInt(-1); // name = null
		dos.writeInt(-1); // prefix = null
		dos.writeByte(0); // flags
		dos.writeByte(99); // invalid regionOrd
		dos.flush();
		assertCorruptStreamRejected(bos.toByteArray());
	}

	@Test
	public void javaTargetEncodeIntAsCharEscapeFullBmpParity() {
		Tool tool = new Tool();
		JavaTarget target = new JavaTarget(new CodeGenerator(tool, null, "Java"));
		String[] defaultEsc = new String[255];
		defaultEsc['\n'] = "\\n";
		defaultEsc['\r'] = "\\r";
		defaultEsc['\t'] = "\\t";
		defaultEsc['\b'] = "\\b";
		defaultEsc['\f'] = "\\f";
		defaultEsc['\\'] = "\\\\";
		defaultEsc['\''] = "\\'";
		defaultEsc['"'] = "\\\"";

		for (int v = 0; v <= 0xFFFF; v++) {
			String expected;
			if (v < defaultEsc.length && defaultEsc[v] != null) {
				expected = defaultEsc[v];
			}
			else if (v >= 0x20 && v < 127 && (!Character.isDigit(v) || v == '8' || v == '9')) {
				expected = String.valueOf((char) v);
			}
			else if (v <= 127) {
				expected = "\\" + Integer.toOctalString(v);
			}
			else {
				expected = "\\u" + Integer.toHexString(v | 0x10000).substring(1, 5);
			}
			assertEquals("Mismatch at code unit " + v, expected, target.encodeIntAsCharEscape(v));
		}

		try {
			target.encodeIntAsCharEscape(-1);
			fail("Expected IllegalArgumentException for -1");
		}
		catch (IllegalArgumentException expected) {
			// expected
		}
		try {
			target.encodeIntAsCharEscape(0x10000);
			fail("Expected IllegalArgumentException for 0x10000");
		}
		catch (IllegalArgumentException expected) {
			// expected
		}
	}

	@Test
	public void leftFactoringStillExecutesWhenLeftFactorActionPresent() throws Exception {
		String grammar =
			"grammar LFTest;\n"
			+ "s @leftfactor { a } : a 'x' | a 'y' ;\n"
			+ "a : 'a' ;\n";
		File gFile = writeGrammar("LFTest.g4", grammar);
		File outDir = tmp.newFolder("lf-out");
		Tool tool = new Tool(new String[] { "-o", outDir.getAbsolutePath(), gFile.getAbsolutePath() });
		tool.processGrammarsOnCommandLine();
		assertEquals(0, tool.getNumErrors());
		File parserFile = new File(outDir, "LFTestParser.java");
		assertTrue(parserFile.isFile());
		String content = new String(Files.readAllBytes(parserFile.toPath()), StandardCharsets.UTF_8);
		assertTrue(content.contains("public final SContext s()"));
	}

	public interface PublicAccessor {
		String getLabel();
		boolean isReady();
	}

	private static final class PrivateInterfaceImpl implements PublicAccessor {
		@Override
		public String getLabel() {
			return "ifaceValue";
		}

		@Override
		public boolean isReady() {
			return true;
		}
	}

	private static final class PrivateStandaloneBean {
		public final String raw = "privField";

		public String getToken() {
			return "secret";
		}
	}

	public static class ParentOverride {
		public final String shadowed = "parentField";

		public Object getItem() {
			return "parent";
		}
	}

	public static final class ChildOverride extends ParentOverride {
		public final String shadowed = "childField";

		@Override
		public String getItem() {
			return "childCovariant";
		}

		public String getBoom() {
			throw new IllegalStateException("boom");
		}
	}

	public static final class SampleBean {
		public final String getterWins = "fieldIgnored";
		public final String isWins = "fieldIgnored";
		public final String hasWins = "fieldIgnored";
		public final String fieldOnly = "fieldVal";

		public String getGetterWins() { return "fromGet"; }
		public boolean isGetterWins() { return false; }
		public boolean isIsWins() { return true; }
		public boolean hasIsWins() { return false; }
		public boolean hasHasWins() { return true; }
	}

	private static byte[] buildBytes(int a, int b) throws IOException {
		ByteArrayOutputStream bos = new ByteArrayOutputStream();
		DataOutputStream dos = new DataOutputStream(bos);
		dos.writeInt(a);
		dos.writeInt(b);
		dos.flush();
		return bos.toByteArray();
	}

	private static PrecompiledSTGroup readBinaryFile(File f) throws Exception {
		Method m = PrecompiledSTGroup.class.getDeclaredMethod("readFromStream", java.io.InputStream.class);
		m.setAccessible(true);
		FileInputStream fis = new FileInputStream(f);
		try {
			return (PrecompiledSTGroup) m.invoke(null, fis);
		}
		finally {
			fis.close();
		}
	}

	private static void assertCorruptStreamRejected(byte[] data) throws Exception {
		Method m = PrecompiledSTGroup.class.getDeclaredMethod("readFromStream", java.io.InputStream.class);
		m.setAccessible(true);
		try {
			m.invoke(null, new ByteArrayInputStream(data));
			fail("Expected IOException for corrupt ST4 binary stream");
		}
		catch (InvocationTargetException ex) {
			assertTrue("Expected IOException, got " + ex.getCause(), ex.getCause() instanceof IOException);
		}
	}

	private File writeGrammar(String name, String content) throws IOException {
		File f = new File(tmp.getRoot(), name);
		FileOutputStream fos = new FileOutputStream(f);
		try {
			fos.write(content.getBytes(StandardCharsets.UTF_8));
		}
		finally {
			fos.close();
		}
		return f;
	}

	private static void runTool(File grammarFile, File outDir, boolean trackCreationEvents, boolean splitParser) {
		boolean prev = STGroup.trackCreationEvents;
		STGroup.trackCreationEvents = trackCreationEvents;
		try {
			String[] args = splitParser
				? new String[] { "-o", outDir.getAbsolutePath(), "-visitor", "-listener", "-split-parser", grammarFile.getAbsolutePath() }
				: new String[] { "-o", outDir.getAbsolutePath(), "-visitor", "-listener", grammarFile.getAbsolutePath() };
			Tool tool = new Tool(args);
			tool.processGrammarsOnCommandLine();
			assertEquals("Unexpected tool errors (track=" + trackCreationEvents + ", split=" + splitParser + ")",
				0, tool.getNumErrors());
		}
		finally {
			STGroup.trackCreationEvents = prev;
		}
	}

	private static void assertDirsBitIdentical(File dirA, File dirB) throws IOException {
		String[] filesA = dirA.list();
		String[] filesB = dirB.list();
		assertNotNull(filesA);
		assertNotNull(filesB);
		Arrays.sort(filesA);
		Arrays.sort(filesB);
		assertArrayEquals(filesA, filesB);
		assertTrue(filesA.length > 0);
		for (String name : filesA) {
			byte[] a = Files.readAllBytes(new File(dirA, name).toPath());
			byte[] b = Files.readAllBytes(new File(dirB, name).toPath());
			assertArrayEquals("Byte mismatch in generated file " + name, a, b);
		}
	}
}
