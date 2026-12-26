/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.DirectJavaCodeEmitter.UnsupportedModelNode;
import org.antlr.v4.codegen.DirectSourceGenTriggers.UnsupportedAstShape;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.decl.AttributeDecl;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.function.ThrowingRunnable;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STWriter;

import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Shared test utilities for {@code org.antlr.v4.codegen} and codegen
 * integration tests: grammar/tool/controller builders, configurable targets,
 * ST4 debug-flag scoping, reflection helpers, strict in-process compilation,
 * and {@link SourceGenTriggers} stubs.
 */
public final class CodegenTestSupport {

	private CodegenTestSupport() { }

	public static Grammar buildGrammar(String grammarText) throws Exception {
		return buildGrammar(grammarText, true, false, false);
	}

	public static Grammar buildGrammar(String grammarText, boolean genListener,
									   boolean genVisitor, boolean splitParser) throws Exception {
		Tool tool = new Tool();
		tool.gen_listener = genListener;
		tool.gen_visitor = genVisitor;
		tool.gen_split_parser = splitParser;
		Grammar g = parseAndProcess(tool, grammarText);
		assertEquals("Unexpected grammar errors for " + g.name, 0, tool.getNumErrors());
		return g;
	}

	public static Grammar parseAndProcess(Tool tool, String grammarText) {
		Grammar g = tool.createGrammar(tool.parseGrammarFromString(grammarText));
		g.fileName = g.name + ".g4";
		tool.process(g, false);
		return g;
	}

	public static Tool memoryTool(final Map<String, String> written,
								  final List<ANTLRMessage> errors, String... args) {
		Tool tool = new Tool(args) {
			@Override
			public Writer getOutputFileWriter(Grammar g, final String fileName) {
				return new StringWriter() {
					@Override public void close() throws IOException {
						super.close();
						if (written != null) written.put(fileName, toString());
					}
				};
			}
		};
		installQuietListener(tool, errors, null);
		return tool;
	}

	public static void installQuietListener(Tool tool, final List<ANTLRMessage> errors,
											final List<ANTLRMessage> warnings) {
		tool.removeListeners();
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { if (errors != null) errors.add(msg); }
			@Override public void warning(ANTLRMessage msg) { if (warnings != null) warnings.add(msg); }
		});
	}

	public static void withSt4DebugFlags(boolean track, boolean verbose, ThrowingRunnable action) throws Throwable {
		boolean prevTrack = STGroup.trackCreationEvents;
		boolean prevVerbose = STGroup.verbose;
		STGroup.trackCreationEvents = track;
		STGroup.verbose = verbose;
		try {
			action.run();
		}
		finally {
			STGroup.trackCreationEvents = prevTrack;
			STGroup.verbose = prevVerbose;
		}
	}

	public static String renderSt4(CodeGenerator gen, OutputModelObject model,
								   SourceType sourceType, int lineWidth) throws IOException {
		Target target = gen.getTarget();
		STGroup group = sourceType.isSplitParserType() ? target.getSplitTemplates() : target.getTemplates();
		OutputModelWalker walker = new OutputModelWalker(gen.tool, group);
		ST st = sourceType.isSplitParserType() ? walker.walk(model, sourceType) : walker.walk(model, false);
		StringWriter sw = new StringWriter(4096);
		STWriter wr = new FastAutoIndentWriter(sw);
		wr.setLineWidth(lineWidth);
		st.write(wr);
		return sw.toString();
	}

	public static OutputModelController createController(CodeGenerator gen, boolean directJavaMode) {
		OutputModelFactory factory = new ParserFactory(gen);
		OutputModelController c = new OutputModelController(factory);
		c.directJavaMode = directJavaMode;
		factory.setController(c);
		return c;
	}

	public static AttributeDecl attrDecl(OutputModelFactory factory, String type, String name, String init) {
		Attribute a = new Attribute(name, type + " " + name);
		a.type = type;
		a.initValue = init;
		return new AttributeDecl(factory, a);
	}

	public static GrammarAST ast(int type, String text, GrammarAST... children) {
		GrammarAST node = new GrammarAST(new CommonToken(type, text));
		for (GrammarAST c : children) node.addChild(c);
		return node;
	}

	public static File writeUtf8(File file, String content) throws IOException {
		File parent = file.getParentFile();
		if (parent != null && !parent.exists()) assertTrue(parent.mkdirs());
		Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
		return file;
	}

	public static String readUtf8(File file) throws IOException {
		return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
	}

	public static Object invoke(Object target, String name, Class<?>[] types, Object... args) throws Exception {
		return findMethod(target.getClass(), name, types).invoke(target, args);
	}

	public static Object invokeStatic(Class<?> cls, String name, Class<?>[] types, Object... args) throws Exception {
		return findMethod(cls, name, types).invoke(null, args);
	}

	public static <T> T newInstance(Class<T> cls, Class<?>[] types, Object... args) throws Exception {
		Constructor<T> c = cls.getDeclaredConstructor(types);
		c.setAccessible(true);
		return c.newInstance(args);
	}

	public static Object getField(Object target, String name) throws Exception {
		return findField(target.getClass(), name).get(target);
	}

	public static void setField(Object target, String name, Object value) throws Exception {
		findField(target.getClass(), name).set(target, value);
	}

	private static Field findField(Class<?> cls, String name) throws NoSuchFieldException {
		for (Class<?> cur = cls; cur != null; cur = cur.getSuperclass()) {
			try {
				Field f = cur.getDeclaredField(name);
				f.setAccessible(true);
				return f;
			}
			catch (NoSuchFieldException ignored) { }
		}
		throw new NoSuchFieldException(name);
	}

	private static Method findMethod(Class<?> cls, String name, Class<?>[] types) throws NoSuchMethodException {
		for (Class<?> cur = cls; cur != null; cur = cur.getSuperclass()) {
			try {
				Method m = cur.getDeclaredMethod(name, types);
				m.setAccessible(true);
				return m;
			}
			catch (NoSuchMethodException ignored) { }
		}
		throw new NoSuchMethodException(cls.getName() + "." + name);
	}

	interface DirectWriterAction { void run(DirectJavaWriter w) throws IOException; }

	static DirectJavaWriter writer() { return new DirectJavaWriter(new StringWriter(), "\n", 72); }

	static String emitDirect(DirectWriterAction action) throws IOException {
		StringWriter sw = new StringWriter();
		action.run(new DirectJavaWriter(sw, "\n", 72));
		return sw.toString();
	}

	static void assertThrowsUnsupportedModel(ThrowingRunnable action) throws Throwable {
		try {
			action.run();
			fail("Expected UnsupportedModelNode");
		}
		catch (UnsupportedModelNode expected) {
			assertSame(UnsupportedModelNode.INSTANCE, expected);
		}
	}

	static void assertThrowsUnsupportedAst(ThrowingRunnable action) throws Throwable {
		try {
			action.run();
			fail("Expected UnsupportedAstShape");
		}
		catch (UnsupportedAstShape expected) {
			assertSame(UnsupportedAstShape.INSTANCE, expected);
		}
	}

	/** Feature flags toggleable on {@link ConfigurableJavaTarget}. */
	public enum TargetFlag {
		OVERLOADED_METHODS, COMPACT_SINGLE_TOKEN_STAR_LOOP, COMPACT_LL1_ALT_TESTS,
		FLAT_ACTION_AND_SEMPRED_DISPATCH, COMPACT_METADATA_TABLES, COMPACT_CONTEXT_CLASSES,
		DEFERRED_ALT_BLOCK_CONTEXT, FUSED_STATE_MATCH, COMPACT_SINGLE_TOKEN_OPT,
		EXACT_UTF8_ATN_SEGMENTS, COMPACT_ALT_BLOCKS, COMPACT_RULE_ENTRY,
		VERIFIED_LL1_CONSUME, COMPACT_SYNC_LA, COMPACT_BITMASK_TESTS, COMPACT_TWO_ALT_SWITCH,
		FUSED_DEFERRED_ALT_ENTRY, DEFERRED_CHOICE_SYNC, DIRECT_PRECEDENCE_CHECK,
		COMPACT_LISTENER_AND_VISITOR, COMPACT_CONTROL_FLOW, FAST_LEFT_RECURSIVE_RULE,
		DIRECT_PRECEDENCE_SWITCH, SPLIT_PARSER
	}

	/** Configurable {@link JavaTarget} allowing per-flag, set-based, or all-legacy overrides. */
	public static final class ConfigurableJavaTarget extends JavaTarget {
		private final boolean defaultAllFalse;
		private final int customSegmentLimit;
		private final EnumMap<TargetFlag, Boolean> overrides = new EnumMap<TargetFlag, Boolean>(TargetFlag.class);

		public ConfigurableJavaTarget(CodeGenerator gen) { this(gen, false, -1); }
		public ConfigurableJavaTarget(CodeGenerator gen, boolean defaultAllFalse, int segmentLimit) {
			super(gen);
			this.defaultAllFalse = defaultAllFalse;
			this.customSegmentLimit = segmentLimit;
		}
		public static ConfigurableJavaTarget fromSet(CodeGenerator gen, Set<TargetFlag> enabled, int segmentLimit) {
			ConfigurableJavaTarget t = new ConfigurableJavaTarget(gen, true, segmentLimit);
			for (TargetFlag f : enabled) t.set(f, true);
			return t;
		}
		public ConfigurableJavaTarget set(TargetFlag flag, boolean value) {
			overrides.put(flag, value);
			return this;
		}
		private boolean flag(TargetFlag f, boolean superVal) {
			Boolean v = overrides.get(f);
			return v != null ? v : (!defaultAllFalse && superVal);
		}
		@Override public int getSerializedATNSegmentLimit() {
			return customSegmentLimit > 0 ? customSegmentLimit : super.getSerializedATNSegmentLimit();
		}
		@Override public boolean supportsOverloadedMethods() { return flag(TargetFlag.OVERLOADED_METHODS, super.supportsOverloadedMethods()); }
		@Override public boolean supportsCompactSingleTokenStarLoop() {
			return flag(TargetFlag.COMPACT_SINGLE_TOKEN_STAR_LOOP, super.supportsCompactSingleTokenStarLoop());
		}
		@Override public boolean supportsCompactLL1AltTests() { return flag(TargetFlag.COMPACT_LL1_ALT_TESTS, super.supportsCompactLL1AltTests()); }
		@Override public boolean supportsFlatActionAndSempredDispatch() {
			return flag(TargetFlag.FLAT_ACTION_AND_SEMPRED_DISPATCH, super.supportsFlatActionAndSempredDispatch());
		}
		@Override public boolean supportsCompactMetadataTables() { return flag(TargetFlag.COMPACT_METADATA_TABLES, super.supportsCompactMetadataTables()); }
		@Override public boolean supportsCompactContextClasses() { return flag(TargetFlag.COMPACT_CONTEXT_CLASSES, super.supportsCompactContextClasses()); }
		@Override public boolean supportsDeferredAltBlockContext() { return flag(TargetFlag.DEFERRED_ALT_BLOCK_CONTEXT, super.supportsDeferredAltBlockContext()); }
		@Override public boolean supportsFusedStateMatch() { return flag(TargetFlag.FUSED_STATE_MATCH, super.supportsFusedStateMatch()); }
		@Override public boolean supportsCompactSingleTokenOpt() { return flag(TargetFlag.COMPACT_SINGLE_TOKEN_OPT, super.supportsCompactSingleTokenOpt()); }
		@Override public boolean supportsExactUtf8ATNSegments() { return flag(TargetFlag.EXACT_UTF8_ATN_SEGMENTS, super.supportsExactUtf8ATNSegments()); }
		@Override public boolean supportsCompactAltBlocks() { return flag(TargetFlag.COMPACT_ALT_BLOCKS, super.supportsCompactAltBlocks()); }
		@Override public boolean supportsCompactRuleEntry() { return flag(TargetFlag.COMPACT_RULE_ENTRY, super.supportsCompactRuleEntry()); }
		@Override public boolean supportsVerifiedLL1Consume() { return flag(TargetFlag.VERIFIED_LL1_CONSUME, super.supportsVerifiedLL1Consume()); }
		@Override public boolean supportsCompactSyncLa() { return flag(TargetFlag.COMPACT_SYNC_LA, super.supportsCompactSyncLa()); }
		@Override public boolean supportsCompactBitmaskTests() { return flag(TargetFlag.COMPACT_BITMASK_TESTS, super.supportsCompactBitmaskTests()); }
		@Override public boolean supportsCompactTwoAltSwitch() { return flag(TargetFlag.COMPACT_TWO_ALT_SWITCH, super.supportsCompactTwoAltSwitch()); }
		@Override public boolean supportsFusedDeferredAltEntry() { return flag(TargetFlag.FUSED_DEFERRED_ALT_ENTRY, super.supportsFusedDeferredAltEntry()); }
		@Override public boolean supportsDeferredChoiceSync() { return flag(TargetFlag.DEFERRED_CHOICE_SYNC, super.supportsDeferredChoiceSync()); }
		@Override public boolean supportsDirectPrecedenceCheck() { return flag(TargetFlag.DIRECT_PRECEDENCE_CHECK, super.supportsDirectPrecedenceCheck()); }
		@Override public boolean supportsCompactListenerAndVisitor() {
			return flag(TargetFlag.COMPACT_LISTENER_AND_VISITOR, super.supportsCompactListenerAndVisitor());
		}
		@Override public boolean supportsCompactControlFlow() { return flag(TargetFlag.COMPACT_CONTROL_FLOW, super.supportsCompactControlFlow()); }
		@Override public boolean supportsFastLeftRecursiveRule() { return flag(TargetFlag.FAST_LEFT_RECURSIVE_RULE, super.supportsFastLeftRecursiveRule()); }
		@Override public boolean supportsDirectPrecedenceSwitch() { return flag(TargetFlag.DIRECT_PRECEDENCE_SWITCH, super.supportsDirectPrecedenceSwitch()); }
		@Override public boolean supportsSplitParser() { return flag(TargetFlag.SPLIT_PARSER, super.supportsSplitParser()); }
	}

	/** Bare {@link Target} stub for testing base {@link Target} defaults. */
	public static class MinimalTarget extends Target {
		public MinimalTarget(CodeGenerator gen, String language) { super(gen, language); }
		@Override protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode) { return false; }
		@Override public String encodeIntAsCharEscape(int v) { return String.valueOf((char) v); }
		@Override public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator gen, String lit, boolean addQuotes) { return lit; }
		@Override protected void appendUnicodeEscapedCodePoint(int cp, StringBuilder sb) { UnicodeEscapes.appendJavaStyleEscapedCodePoint(cp, sb); }
	}
}
