/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.tool.Grammar;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.stringtemplate.v4.ModelAdaptor;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupFile;
import org.stringtemplate.v4.STGroupString;
import org.stringtemplate.v4.compiler.CompiledST;
import org.stringtemplate.v4.misc.Aggregate;
import org.stringtemplate.v4.misc.STNoSuchPropertyException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.antlr.v4.codegen.CodegenTestSupport.buildGrammar;
import static org.antlr.v4.codegen.CodegenTestSupport.createController;
import static org.antlr.v4.codegen.CodegenTestSupport.invokeStatic;
import static org.antlr.v4.codegen.CodegenTestSupport.withSt4DebugFlags;
import static org.antlr.v4.codegen.CodegenTestSupport.writeUtf8;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated tests for {@link PrecompiledSTGroup},
 * {@link PrecompiledSTGroupGenerator}, and {@link FastObjectModelAdaptor}:
 * monolithic and split-parser {@code .stg.bin} vs text {@code .stg}
 * bit-identity, round-trip compilation, reloadable {@code unload()},
 * corrupt/out-of-bounds stream rejection, and JDK 8/17/25 reflection/bridge
 * property dispatch.
 */
public class TestPrecompiledSTGroupAndFastAdaptor {

	@Rule public final TemporaryFolder tmp = new TemporaryFolder();

	private static final String JAVA_BIN = CodeGenerator.TEMPLATE_ROOT + "/Java/Java" + STGroup.GROUP_FILE_EXTENSION + ".bin";

	@Test
	public void testPrecompiledAndTextTemplatesBitIdenticalMonolithicAndSplit() throws Throwable {
		String grammar =
			"grammar Calc;\nprog : stat+ EOF ;\n" +
			"stat : expr ';' # PrintExpr | ID '=' expr ';' # Assign ;\n" +
			"expr : expr op=('*'|'/') expr # MulDiv | expr op=('+'|'-') expr # AddSub | INT # Int | ID # Id | '(' expr ')' # Parens ;\n" +
			"ID : [a-zA-Z]+ ; INT : [0-9]+ ; WS : [ \\t\\r\\n]+ -> skip ;";
		File gFile = writeUtf8(new File(tmp.getRoot(), "Calc.g4"), grammar);

		for (boolean split : new boolean[]{false, true}) {
			File outBin = tmp.newFolder(split ? "out-split-bin" : "out-bin");
			File outTxt = tmp.newFolder(split ? "out-split-txt" : "out-txt");
			runTool(gFile, outBin, false, split);
			runTool(gFile, outTxt, true, split);
			assertDirsBitIdentical(outTxt, outBin);
		}

		// Direct PrecompiledSTGroup vs STGroupFile render parity (bypassing DirectJavaCodeEmitter)
		Grammar g = buildGrammar(grammar, true, true, false);
		CodeGenerator gen = new CodeGenerator(g);
		final STGroup[] loaded = new STGroup[4];
		withSt4DebugFlags(false, false, () -> {
			loaded[0] = gen.getTarget().getTemplates();
			loaded[2] = gen.getTarget().getSplitTemplates();
		});
		withSt4DebugFlags(true, false, () -> {
			loaded[1] = new CodeGenerator(g).getTarget().getTemplates();
			loaded[3] = new CodeGenerator(g).getTarget().getSplitTemplates();
		});
		assertTrue(loaded[0] instanceof PrecompiledSTGroup && loaded[1] instanceof STGroupFile);
		assertTrue(loaded[2] instanceof PrecompiledSTGroup && loaded[3] instanceof STGroupFile);

		OutputModelController ctrl = createController(gen, false);
		for (OutputModelObject model : Arrays.asList(
			ctrl.buildParserOutputModel(false), ctrl.buildListenerOutputModel(false), ctrl.buildVisitorOutputModel(false))) {
			assertEquals(renderWithGroup(g.tool, loaded[1], model, null), renderWithGroup(g.tool, loaded[0], model, null));
		}
		LexerFactory lexFac = new LexerFactory(new CodeGenerator(g.getImplicitLexer()));
		OutputModelController lexCtrl = new OutputModelController(lexFac);
		lexFac.setController(lexCtrl);
		OutputModelObject lexModel = lexCtrl.buildLexerOutputModel(false);
		assertEquals(renderWithGroup(g.tool, loaded[1], lexModel, null), renderWithGroup(g.tool, loaded[0], lexModel, null));

		Grammar splitG = buildGrammar(grammar, true, true, true);
		OutputModelController splitCtrl = createController(new CodeGenerator(splitG), false);
		for (SourceType st : new SourceType[]{SourceType.SOURCE_LEAN, SourceType.SOURCE_CONTEXTS, SourceType.SOURCE_DFA}) {
			OutputModelObject splitModel = splitCtrl.buildParserOutputModel(st);
			assertEquals(st.name(),
				renderWithGroup(splitG.tool, loaded[3], splitModel, st),
				renderWithGroup(splitG.tool, loaded[2], splitModel, st));
		}
	}

	@Test
	public void testPrecompiledGroupMetadataUnloadReloadRoundTripAndCorruptStreams() throws Exception {
		assertNull(PrecompiledSTGroup.loadResource("org/antlr/v4/tool/templates/does-not-exist.stg.bin"));
		PrecompiledSTGroup g = PrecompiledSTGroup.loadResource(JAVA_BIN);
		assertNotNull(g);
		assertEquals("Java", g.getName());
		assertEquals("org/antlr/v4/tool/templates/codegen/Java/Java.stg", g.getFileName());
		int origCount = g.getTemplateNames().size();
		assertTrue(origCount > 50 && g.isDefined("ParserFile") && g.isDictionary("javaTypeInitMap") && g.isDictionary("isZero"));

		// unload() reloads via isDefined, getInstanceOf (protected load(name)), isDictionary, and load() no-op
		g.unload();
		assertTrue(g.isDefined("ParserFile"));
		assertEquals(origCount, g.getTemplateNames().size());
		g.unload();
		assertNotNull(g.getInstanceOf("ParserFile"));
		g.unload();
		assertTrue(g.isDictionary("isZero"));
		g.load();

		// Map / ST / Aggregate / Object property resolution + custom adaptor override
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

		g.registerModelAdaptor(SampleBean.class, (interp, self, o, p, n) -> "custom:" + n);
		ST stCustom = new ST(g, "<b.fieldOnly>");
		stCustom.add("b", bean);
		assertEquals("custom:fieldOnly", stCustom.render());

		// PrecompiledSTGroupGenerator round-trip (aliases, regions, dicts, default values w/ anon subtemplates) + errors
		assertThrows(IllegalArgumentException.class, () -> PrecompiledSTGroupGenerator.main(new String[]{"onlyOneArg"}));
		String richStg =
			"dict ::= [\"str\": \"hello\", \"flag\": true, \"empty\": [], default: key]\n" +
			"tiny(x) ::= \"<x>\"\naliasTiny ::= tiny\n" +
			"withDefault(items, fmt={<items:{it|[<it>!<dict.(it)>]}; separator=\",\">}) ::= \"<fmt>\"\n" +
			"outer(name) ::= \"<@hdr()>/<@box>BOX:<name><@end>\"\n@outer.hdr() ::= \"EXPLICIT:<name>\"\n";
		File relBase = new File("target").isDirectory() ? new File("target") : new File(".");
		java.nio.file.Path stgTempDir = Files.createTempDirectory(relBase.toPath(), "stgen-test-");
		final File outDir = tmp.newFolder("gen-out");
		try {
			File stgFile = writeUtf8(stgTempDir.resolve("RichFeatures.stg").toFile(), richStg);
			String relStgPath = stgFile.getPath().replace('\\', '/');
			PrecompiledSTGroupGenerator.main(new String[]{outDir.getAbsolutePath(), relStgPath});
			File binFile = new File(outDir, relStgPath + ".bin");
			assertTrue(binFile.isFile());

			STGroupFile textGroup = new STGroupFile(relStgPath);
			PrecompiledSTGroup binGroup;
			try (FileInputStream fis = new FileInputStream(binFile)) { binGroup = PrecompiledSTGroup.readFromStream(fis); }
			assertEquals(textGroup.getName(), binGroup.getName());
			assertEquals(textGroup.getFileName(), binGroup.getFileName());

			ST t1 = textGroup.getInstanceOf("aliasTiny"), b1 = binGroup.getInstanceOf("aliasTiny");
			t1.add("x", "abc");
			b1.add("x", "abc");
			assertEquals(t1.render(), b1.render());
			ST t2 = textGroup.getInstanceOf("withDefault"), b2 = binGroup.getInstanceOf("withDefault");
			List<String> items = Arrays.asList("str", "flag", "empty", "fallbackKey");
			t2.add("items", items);
			b2.add("items", items);
			assertEquals("[str!hello],[flag!true],[empty!],[fallbackKey!fallbackKey]", b2.render());
			assertEquals(t2.render(), b2.render());
			ST t3 = textGroup.getInstanceOf("outer"), b3 = binGroup.getInstanceOf("outer");
			t3.add("name", "world");
			b3.add("name", "world");
			assertEquals("EXPLICIT:world/BOX:world", b3.render());
			assertEquals(t3.render(), b3.render());
		}
		finally {
			Files.deleteIfExists(stgTempDir.resolve("RichFeatures.stg"));
			Files.deleteIfExists(stgTempDir);
		}

		final File badStg = writeUtf8(new File(tmp.getRoot(), "Broken.stg"), "broken( ::= << unclosed");
		assertThrows(IOException.class, () -> PrecompiledSTGroupGenerator.main(new String[]{outDir.getAbsolutePath(), badStg.getAbsolutePath()}));
		final File blocker = tmp.newFile("stgen-blocker.tmp");
		assertThrows(IOException.class, () -> PrecompiledSTGroupGenerator.compileOne(blocker, CodeGenerator.TEMPLATE_ROOT + "/Java/Java.stg"));

		// Direct writeGroup edge cases: null name, null entry, NOT_FOUND_ST, empty string, null dicts, imports
		STGroupString srcG = new STGroupString("t(a=[]) ::= \"<a>\"\n");
		srcG.load();
		CompiledST t = srcG.rawGetTemplate("/t");
		t.name = null;
		CompiledST notFound = new STGroup() {
			CompiledST s() { return NOT_FOUND_ST; }
		}.s();
		Map<String, CompiledST> tpls = new LinkedHashMap<String, CompiledST>();
		tpls.put("t", t);
		tpls.put("nullEntry", null);
		tpls.put("notFound", notFound);
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		PrecompiledSTGroup.writeGroup("g", "g.stg", '<', '>', tpls, Collections.<String, Map<String, Object>>emptyMap(), new DataOutputStream(baos));
		PrecompiledSTGroup rt = PrecompiledSTGroup.readFromStream(new ByteArrayInputStream(baos.toByteArray()));
		rt.unload();
		rt.load(); // resourcePath == null -> no-op

		STGroupString emptyStrG = new STGroupString("e() ::= \"\"\n");
		emptyStrG.load();
		CompiledST emptySt = emptyStrG.rawGetTemplate("/e");
		emptySt.strings = new String[]{""};
		baos.reset();
		PrecompiledSTGroup.writeGroup("eg", "eg.stg", '<', '>', Collections.singletonMap("/e", emptySt), null, new DataOutputStream(baos));
		assertEquals("eg", PrecompiledSTGroup.readFromStream(new ByteArrayInputStream(baos.toByteArray())).getName());

		STGroupString parentG = new STGroupString("p() ::= \"hi\"\n"), childG = new STGroupString("c() ::= \"<p()>\"\n");
		childG.importTemplates(parentG);
		childG.load();
		baos.reset();
		PrecompiledSTGroup.writeGroup("cg", "cg.stg", '<', '>', Collections.singletonMap("/c", childG.rawGetTemplate("/c")), null, new DataOutputStream(baos));
		assertTrue(baos.size() > 0);

		// Unsupported dictionary values (Integer, non-empty List) + unknown binary value tag + corrupt headers
		for (final Object badVal : Arrays.<Object>asList(Integer.valueOf(42), Collections.singletonList("x"))) {
			assertThrows(IOException.class, () -> PrecompiledSTGroup.writeGroup("g", "g.stg", '<', '>',
				Collections.<String, CompiledST>emptyMap(), Collections.singletonMap("d", Collections.singletonMap("k", badVal)),
				new DataOutputStream(new ByteArrayOutputStream())));
		}
		ByteArrayOutputStream validDict = new ByteArrayOutputStream();
		PrecompiledSTGroup.writeGroup("g", "g.stg", '<', '>', Collections.<String, CompiledST>emptyMap(),
			Collections.singletonMap("d", Collections.<String, Object>singletonMap("k", Boolean.TRUE)), new DataOutputStream(validDict));
		byte[] badTag = validDict.toByteArray();
		badTag[badTag.length - 2] = 99;
		assertCorruptStreamRejected(badTag);
		assertCorruptStreamRejected(headerBytes(0xDEADBEEF, 1, null));
		assertCorruptStreamRejected(headerBytes(0x53543442, 99, null));
		assertCorruptStreamRejected(headerBytes(0x53543442, 1, new int[]{0}));
		assertCorruptStreamRejected(headerBytes(0x53543442, 1, new int[]{4, -5}));
		assertCorruptStreamRejected(badRegionBytes());
	}

	@Test
	@SuppressWarnings("unchecked")
	public void testFastObjectModelAdaptorJdkEncapsulationInheritanceBridgesPriorityAndErrors() throws Exception {
		final FastObjectModelAdaptor ad = FastObjectModelAdaptor.INSTANCE;
		PrecompiledSTGroup g = PrecompiledSTGroup.loadResource(JAVA_BIN);

		// Non-public JDK java.base classes (works on JDK 8/17/25 with 0 --add-opens)
		Map<String, String> hm = new HashMap<String, String>();
		hm.put("hk", "hv");
		Map.Entry<String, String> node = hm.entrySet().iterator().next();
		Object[][] jdkCases = {
			{Collections.emptyList(), "empty", Boolean.TRUE},
			{Collections.unmodifiableList(new ArrayList<String>(Arrays.asList("a"))), "empty", Boolean.FALSE},
			{Collections.unmodifiableSet(Collections.singleton("x")), "empty", Boolean.FALSE},
			{Arrays.asList("p", "q"), "empty", Boolean.FALSE},
			{node, "key", "hk"}, {node, "value", "hv"}
		};
		for (Object[] c : jdkCases) {
			ModelAdaptor<Object> ma = (ModelAdaptor<Object>) g.getModelAdaptor((Class) c[0].getClass());
			assertEquals(c[2], ma.getProperty(null, null, c[0], c[1], (String) c[1]));
		}

		// SubBean single-char/is/has/underscore/shadowed, private iface & standalone, bridges, static super
		final SubBean sb = new SubBean();
		assertEquals("X-val", ad.getProperty(null, null, sb, "x", "x"));
		assertEquals("X-val", ad.getProperty(null, null, sb, "X", "X"));
		assertEquals(Boolean.TRUE, ad.getProperty(null, null, sb, "flag", "flag"));
		assertEquals(Boolean.TRUE, ad.getProperty(null, null, sb, "items", "items"));
		assertEquals("sub-shadow", ad.getProperty(null, null, sb, "shadowed", "shadowed"));
		assertEquals("underscore", ad.getProperty(null, null, sb, "_u", "_u"));

		PublicBaseBean pkgSub = new PkgSubBean();
		assertEquals("iface-ok", ad.getProperty(null, null, pkgSub, "fromSuperIface", "fromSuperIface"));
		assertEquals("super-ok", ad.getProperty(null, null, pkgSub, "fromPublicBase", "fromPublicBase"));
		assertEquals("covariant", ad.getProperty(null, null, pkgSub, "genericVal", "genericVal"));
		assertEquals("pkg-only", ad.getProperty(null, null, pkgSub, "pkgOnly", "pkgOnly"));
		assertEquals("pkg-field", ad.getProperty(null, null, pkgSub, "pkgField", "pkgField"));

		PublicParent over = new PkgOverridingSub();
		assertEquals("overridden-in-pkg", ad.getProperty(null, null, over, "parentProp", "parentProp"));
		assertEquals("from-pub-iface", ad.getProperty(null, null, over, "ifaceProp", "ifaceProp"));
		assertEquals("bridge-target", ad.getProperty(null, null, new PkgBridgeSub(), "covariant", "covariant"));
		assertEquals("static-method", ad.getProperty(null, null, new PkgSubWithStaticSuper(), "staticProp", "staticProp"));

		PrivateStandaloneBean priv = new PrivateStandaloneBean();
		assertEquals("secret", ad.getProperty(null, null, priv, "token", "token"));
		assertEquals("privField", ad.getProperty(null, null, priv, "raw", "raw"));

		// putFieldIfBetter, putMethodIfBetter (all 4 branches deterministically), & findDeclaredPublicZeroArg
		Class<?>[] putArgs = {Map.class, Map.class, String.class, Field.class};
		Field baseF = BaseBean.class.getField("shadowed"), subF = SubBean.class.getField("shadowed");
		Map<String, Member> mmap = new HashMap<String, Member>();
		Map<String, Integer> pmap = new HashMap<String, Integer>();
		invokeStatic(FastObjectModelAdaptor.class, "putFieldIfBetter", putArgs, mmap, pmap, "shadowed", baseF);
		invokeStatic(FastObjectModelAdaptor.class, "putFieldIfBetter", putArgs, mmap, pmap, "shadowed", subF);
		assertSame(subF, mmap.get("shadowed"));
		invokeStatic(FastObjectModelAdaptor.class, "putFieldIfBetter", putArgs, mmap, pmap, "shadowed", subF);
		assertSame(subF, mmap.get("shadowed"));
		pmap.put("methodKey", Integer.valueOf(8));
		invokeStatic(FastObjectModelAdaptor.class, "putFieldIfBetter", putArgs, mmap, pmap, "methodKey", subF);
		assertNull(mmap.get("methodKey"));
		Method sm = StaticAndFieldBean.class.getMethod("getStaticProp");
		mmap.put("staticProp", sm);
		pmap.put("staticProp", Integer.valueOf(1));
		invokeStatic(FastObjectModelAdaptor.class, "putFieldIfBetter", putArgs, mmap, pmap, "staticProp", StaticAndFieldBean.class.getField("staticProp"));
		assertSame(sm, mmap.get("staticProp"));

		Class<?>[] putMArgs = {Map.class, Map.class, String.class, Method.class, int.class, boolean.class};
		Method mGet = SampleBean.class.getMethod("getGetterWins");
		Method mIs = SampleBean.class.getMethod("isGetterWins");
		invokeStatic(FastObjectModelAdaptor.class, "putMethodIfBetter", putMArgs, mmap, pmap, "rankProp", mIs, Integer.valueOf(3), Boolean.FALSE);
		assertSame(mIs, mmap.get("rankProp"));
		invokeStatic(FastObjectModelAdaptor.class, "putMethodIfBetter", putMArgs, mmap, pmap, "rankProp", mGet, Integer.valueOf(3), Boolean.TRUE);
		assertSame(mGet, mmap.get("rankProp"));
		invokeStatic(FastObjectModelAdaptor.class, "putMethodIfBetter", putMArgs, mmap, pmap, "rankProp", mIs, Integer.valueOf(2), Boolean.TRUE);
		assertSame(mGet, mmap.get("rankProp"));

		Class<?>[] fdArgs = {Class.class, String.class, boolean.class};
		assertNull(invokeStatic(FastObjectModelAdaptor.class, "findDeclaredPublicZeroArg", fdArgs, StaticAndFieldBean.class, "getStaticProp", Boolean.FALSE));
		assertNotNull(invokeStatic(FastObjectModelAdaptor.class, "findDeclaredPublicZeroArg", fdArgs, StaticAndFieldBean.class, "getStaticProp", Boolean.TRUE));
		Method bridgeM = (Method) invokeStatic(FastObjectModelAdaptor.class,
			"findDeclaredPublicZeroArg", fdArgs, BridgeOnlyPub.class, "getBridgeProp", Boolean.TRUE);
		assertTrue(bridgeM.isBridge());

		// Error cases: null receiver -> NPE, null/missing property & throwing getter -> STNoSuchPropertyException
		assertThrows(NullPointerException.class, () -> ad.getProperty(null, null, null, "x", "x"));
		assertThrows(STNoSuchPropertyException.class, () -> ad.getProperty(null, null, sb, null, "x"));
		assertThrows(STNoSuchPropertyException.class, () -> ad.getProperty(null, null, sb, "missing", "missing"));
		STNoSuchPropertyException boomEx = assertThrows(STNoSuchPropertyException.class, () -> ad.getProperty(null, null, sb, "boom", "boom"));
		assertTrue(boomEx.getCause() instanceof InvocationTargetException);
	}

	private static byte[] headerBytes(int magic, int ver, int[] ints) throws IOException {
		ByteArrayOutputStream bos = new ByteArrayOutputStream();
		DataOutputStream dos = new DataOutputStream(bos);
		dos.writeInt(magic);
		dos.writeInt(ver);
		if (ints != null) {
			dos.writeUTF("g");
			dos.writeUTF("g.stg");
			dos.writeChar('<');
			dos.writeChar('>');
			for (int v : ints) dos.writeInt(v);
		}
		dos.flush();
		return bos.toByteArray();
	}

	private static byte[] badRegionBytes() throws IOException {
		ByteArrayOutputStream bos = new ByteArrayOutputStream();
		DataOutputStream dos = new DataOutputStream(bos);
		dos.writeInt(0x53543442);
		dos.writeInt(1);
		dos.writeUTF("g");
		dos.writeUTF("g.stg");
		dos.writeChar('<');
		dos.writeChar('>');
		dos.writeInt(4);
		dos.writeInt(1);
		dos.writeInt(-1);
		dos.writeInt(-1);
		dos.writeByte(0);
		dos.writeByte(99);
		dos.flush();
		return bos.toByteArray();
	}

	private static void assertCorruptStreamRejected(final byte[] data) {
		assertThrows(IOException.class, () -> PrecompiledSTGroup.readFromStream(new ByteArrayInputStream(data)));
	}

	private static void runTool(final File gFile, final File outDir, boolean track, final boolean split) throws Throwable {
		withSt4DebugFlags(track, false, () -> {
			String[] args = split
				? new String[]{"-o", outDir.getAbsolutePath(), "-visitor", "-listener", "-split-parser", gFile.getAbsolutePath()}
				: new String[]{"-o", outDir.getAbsolutePath(), "-visitor", "-listener", gFile.getAbsolutePath()};
			Tool tool = new Tool(args);
			tool.processGrammarsOnCommandLine();
			assertEquals(0, tool.getNumErrors());
		});
	}

	private static String renderWithGroup(Tool tool, STGroup group, OutputModelObject model, SourceType st) throws IOException {
		OutputModelWalker walker = new OutputModelWalker(tool, group);
		ST rendered = st != null ? walker.walk(model, st) : walker.walk(model, false);
		StringWriter sw = new StringWriter(4096);
		FastAutoIndentWriter wr = new FastAutoIndentWriter(sw);
		wr.setLineWidth(72);
		rendered.write(wr);
		return sw.toString();
	}

	private static void assertDirsBitIdentical(File dirA, File dirB) throws IOException {
		String[] a = dirA.list(), b = dirB.list();
		assertNotNull(a);
		assertNotNull(b);
		Arrays.sort(a);
		Arrays.sort(b);
		assertArrayEquals(a, b);
		for (String name : a) {
			assertArrayEquals(name, Files.readAllBytes(new File(dirA, name).toPath()), Files.readAllBytes(new File(dirB, name).toPath()));
		}
	}

	public interface SuperPubIface { String getFromSuperIface(); }
	public interface SubPubIface extends SuperPubIface { }
	public interface PubIface { String getIfaceProp(); }
	interface PkgSubIface extends PubIface { }
	public static class BaseBean { public String shadowed = "base-shadow"; }
	public static class SubBean extends BaseBean {
		public String shadowed = "sub-shadow";
		public String getX() { return "X-val"; }
		public boolean isFlag() { return true; }
		public boolean hasItems() { return true; }
		public String get_u() { return "underscore"; }
		public String getWithArg(int x) { return String.valueOf(x); }
		public String get() { return "short"; }
		public boolean is() { return false; }
		public boolean has() { return false; }
		public String getlower() { return "lower"; }
		public String getBoom() { throw new IllegalStateException("boom"); }
	}
	public static class GenericPublicBase<T> {
		public T getGenericVal() { return null; }
		public String getFromPublicBase() { return "super-ok"; }
	}
	public static class PublicBaseBean extends GenericPublicBase<String> {
		@Override public String getGenericVal() { return "covariant"; }
	}
	static class PkgSubBean extends PublicBaseBean implements SubPubIface {
		public String pkgField = "pkg-field";
		@Override public String getFromSuperIface() { return "iface-ok"; }
		public String getPkgOnly() { return "pkg-only"; }
	}
	public static class PublicParent { public String getParentProp() { return "parent"; } }
	static class PkgOverridingSub extends PublicParent implements PkgSubIface {
		@Override public String getParentProp() { return "overridden-in-pkg"; }
		@Override public String getIfaceProp() { return "from-pub-iface"; }
	}
	public static class GenericHolder<T> { public T getCovariant() { return null; } }
	public static class StringHolder extends GenericHolder<String> { @Override public String getCovariant() { return "bridge-target"; } }
	static class PkgBridgeSub extends StringHolder { @Override public String getCovariant() { return "bridge-target"; } }
	private static final class PrivateStandaloneBean {
		public final String raw = "privField";
		public String getToken() { return "secret"; }
	}
	public static class StaticAndFieldBean {
		public String staticProp = "field";
		public static String getStaticProp() { return "static-method"; }
	}
	static class PkgSubWithStaticSuper extends StaticAndFieldBean { }
	static class PkgBridgeBase { public String getBridgeProp() { return "bridged"; } }
	public static class BridgeOnlyPub extends PkgBridgeBase { }
	public static final class SampleBean {
		public final String getterWins = "ignored", isWins = "ignored", hasWins = "ignored", fieldOnly = "fieldVal";
		public String getGetterWins() { return "fromGet"; }
		public boolean isGetterWins() { return false; }
		public boolean isIsWins() { return true; }
		public boolean hasIsWins() { return false; }
		public boolean hasHasWins() { return true; }
	}
}
