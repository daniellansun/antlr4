/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.analysis.LeftRecursiveRuleAltInfo;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.PrecompiledSTGroup;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.tool.ReflectConfigJsonParser.ReflectEntry;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;
import org.stringtemplate.v4.Interpreter;
import org.stringtemplate.v4.ModelAdaptor;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.misc.ObjectModelAdaptor;
import org.stringtemplate.v4.misc.STNoSuchPropertyException;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies that GraalVM Native Image {@code reflect-config.json} stays free of
 * deleted-class drift, covers every template-rendered {@link OutputModelObject},
 * {@link GrammarAST}, {@link Grammar}, {@link Rule}, and {@link ANTLRMessage}
 * subclass, registers ST4 writer constructors and runtime declared methods, and
 * covers every concrete class accessed through ST4 reflection at runtime.
 */
public class TestNativeImageReflectConfig {

	private static final String REFLECT_CONFIG_RESOURCE =
		"/META-INF/native-image/me.sunlan/antlr4/reflect-config.json";
	private static final String MODEL_PACKAGE_PREFIX = "org.antlr.v4.codegen.model.";
	private static final String MODEL_PATH_PREFIX = "org/antlr/v4/codegen/model/";
	private static final String AST_PATH_PREFIX = "org/antlr/v4/tool/ast/";
	private static final String TOOL_PATH_PREFIX = "org/antlr/v4/tool/";

	private static final String FLAG_ALL_PUBLIC_CONSTRUCTORS = "allPublicConstructors";
	private static final String FLAG_ALL_DECLARED_CONSTRUCTORS = "allDeclaredConstructors";
	private static final String FLAG_ALL_PUBLIC_FIELDS = "allPublicFields";
	private static final String FLAG_ALL_PUBLIC_METHODS = "allPublicMethods";
	private static final String FLAG_ALL_DECLARED_METHODS = "allDeclaredMethods";

	/** Non-template marker/helper OutputModelObject subclasses intentionally omitted from ST4 reflection metadata. */
	private static final Set<String> NON_TEMPLATE_EXCLUSIONS =
		Collections.singleton("org.antlr.v4.codegen.model.dbg");

	/** Runtime and interpreter types whose non-public methods must remain reflectively accessible in Native Image. */
	private static final String[] DECLARED_METHOD_RUNTIME_CLASSES = {
		"org.antlr.v4.tool.GrammarParserInterpreter",
		"org.antlr.v4.runtime.msll.MSLLParserInterpreter",
		"org.antlr.v4.runtime.ParserInterpreter",
		"org.antlr.v4.runtime.Parser",
		"org.antlr.v4.runtime.Lexer",
		"org.antlr.v4.runtime.LexerInterpreter",
		"org.antlr.v4.runtime.ParserRuleContext",
		"org.antlr.v4.runtime.RuleContext",
		"org.antlr.v4.runtime.atn.LexerATNSimulator",
		"org.antlr.v4.runtime.atn.ParserATNSimulator"
	};

	@Test
	public void everyRegisteredClassExistsAndNoDeletedClassesRemain() throws Exception {
		Map<String, ReflectEntry> entries = loadReflectConfig();
		assertTrue("Expected > 100 reflect-config.json entries, found " + entries.size(), entries.size() > 100);

		ClassLoader loader = OutputModelObject.class.getClassLoader();
		List<String> missing = new ArrayList<String>();
		for (String className : entries.keySet()) {
			try {
				Class.forName(className, false, loader);
			}
			catch (ClassNotFoundException ex) {
				missing.add(className);
			}
		}
		if (!missing.isEmpty()) {
			fail("reflect-config.json references nonexistent class(es): " + missing);
		}

		assertPublicMembers(entries, "org.antlr.v4.codegen.model.DirectLL2Switch$MaskCase");
		assertPublicMembers(entries, "org.antlr.v4.tool.LexerGrammar");
		assertPublicMembers(entries, "org.antlr.v4.tool.ast.GrammarASTWithOptions");
		assertPublicMembers(entries, "org.antlr.v4.tool.ast.RuleRefAST");

		assertFlag(entries, "org.antlr.v4.codegen.target.JavaTargetProvider", FLAG_ALL_PUBLIC_CONSTRUCTORS);
		assertFlag(entries, "org.antlr.v4.codegen.target.JavaTarget", FLAG_ALL_PUBLIC_CONSTRUCTORS);
		assertFlag(entries, "org.antlr.v4.codegen.FastAutoIndentWriter", FLAG_ALL_PUBLIC_CONSTRUCTORS);
		assertFlag(entries, "org.antlr.v4.codegen.FastAutoIndentWriter", FLAG_ALL_DECLARED_CONSTRUCTORS);
		assertFlag(entries, "org.stringtemplate.v4.AutoIndentWriter", FLAG_ALL_PUBLIC_CONSTRUCTORS);
		assertFlag(entries, "org.stringtemplate.v4.NoIndentWriter", FLAG_ALL_PUBLIC_CONSTRUCTORS);

		for (String runtimeClass : DECLARED_METHOD_RUNTIME_CLASSES) {
			assertFlag(entries, runtimeClass, FLAG_ALL_PUBLIC_METHODS);
			assertFlag(entries, runtimeClass, FLAG_ALL_DECLARED_METHODS);
		}

		assertNull("Deleted StarBlock$PrecMaskCase must not be registered",
			entries.get("org.antlr.v4.codegen.model.StarBlock$PrecMaskCase"));
		assertNull("Deleted StarBlock$PrecLl2Arm must not be registered",
			entries.get("org.antlr.v4.codegen.model.StarBlock$PrecLl2Arm"));
	}

	@Test
	public void allTemplateRenderedModelClassesAndInnerTypesAreRegistered() throws Exception {
		Map<String, ReflectEntry> entries = loadReflectConfig();
		ClassLoader loader = OutputModelObject.class.getClassLoader();
		Set<String> discoveredNames = discoverClassesUnder(OutputModelObject.class, MODEL_PATH_PREFIX, true);
		assertTrue("Expected >= 100 classes under org.antlr.v4.codegen.model, found " + discoveredNames.size(),
			discoveredNames.size() >= 100);

		Set<Class<?>> required = new HashSet<Class<?>>();
		Queue<Class<?>> worklist = new ArrayDeque<Class<?>>();

		for (String className : discoveredNames) {
			Class<?> cls = Class.forName(className, false, loader);
			if (!isEligibleTemplateModelClass(cls)) {
				continue;
			}
			if (OutputModelObject.class.isAssignableFrom(cls) && !NON_TEMPLATE_EXCLUSIONS.contains(className)) {
				if (required.add(cls)) {
					worklist.add(cls);
				}
			}
		}

		// Transitively collect public static non-enum inner classes declared on or referenced by
		// public fields/methods of template-rendered model classes within org.antlr.v4.codegen.model.
		while (!worklist.isEmpty()) {
			Class<?> current = worklist.poll();
			for (Class<?> nested : current.getDeclaredClasses()) {
				if (Modifier.isStatic(nested.getModifiers())
					&& isEligibleTemplateModelClass(nested)
					&& nested.getName().startsWith(MODEL_PACKAGE_PREFIX)
					&& !NON_TEMPLATE_EXCLUSIONS.contains(nested.getName()))
				{
					if (required.add(nested)) {
						worklist.add(nested);
					}
				}
			}
			for (Field field : current.getFields()) {
				collectReferencedModelTypes(field.getGenericType(), required, worklist);
			}
			for (Method method : current.getMethods()) {
				if (method.getDeclaringClass() != Object.class) {
					collectReferencedModelTypes(method.getGenericReturnType(), required, worklist);
				}
			}
		}

		assertTrue("Expected >= 100 required template model classes, found " + required.size(),
			required.size() >= 100);

		Set<String> missing = new TreeSet<String>();
		Set<String> incompleteFlags = new TreeSet<String>();
		for (Class<?> cls : required) {
			String name = cls.getName();
			ReflectEntry entry = entries.get(name);
			if (entry == null) {
				missing.add(name);
			}
			else if (!entry.hasFlag(FLAG_ALL_PUBLIC_FIELDS) || !entry.hasFlag(FLAG_ALL_PUBLIC_METHODS)) {
				incompleteFlags.add(name);
			}
		}

		if (!missing.isEmpty() || !incompleteFlags.isEmpty()) {
			fail("reflect-config.json model coverage gap — missing: " + missing
				+ ", missing allPublicFields/allPublicMethods: " + incompleteFlags);
		}
	}

	@Test
	public void allAstAndDiagnosticSubclassesAreRegistered() throws Exception {
		Map<String, ReflectEntry> entries = loadReflectConfig();
		ClassLoader loader = GrammarAST.class.getClassLoader();

		Set<Class<?>> required = new HashSet<Class<?>>();
		Set<String> astNames = discoverClassesUnder(GrammarAST.class, AST_PATH_PREFIX, false);
		for (String className : astNames) {
			Class<?> cls = Class.forName(className, false, loader);
			if (isEligibleTemplateModelClass(cls) && GrammarAST.class.isAssignableFrom(cls)) {
				required.add(cls);
			}
		}
		assertTrue("Expected >= 17 GrammarAST classes under org.antlr.v4.tool.ast, found " + required.size(),
			required.size() >= 17);

		int toolHierarchyCount = 0;
		Set<String> toolNames = discoverClassesUnder(Grammar.class, TOOL_PATH_PREFIX, false);
		for (String className : toolNames) {
			Class<?> cls = Class.forName(className, false, loader);
			if (isEligibleTemplateModelClass(cls)
				&& (Grammar.class.isAssignableFrom(cls)
					|| Rule.class.isAssignableFrom(cls)
					|| ANTLRMessage.class.isAssignableFrom(cls)))
			{
				if (required.add(cls)) {
					toolHierarchyCount++;
				}
			}
		}
		assertTrue("Expected >= 9 Grammar/Rule/ANTLRMessage classes under org.antlr.v4.tool, found "
			+ toolHierarchyCount, toolHierarchyCount >= 9);

		Set<String> missing = new TreeSet<String>();
		Set<String> incompleteFlags = new TreeSet<String>();
		for (Class<?> cls : required) {
			String name = cls.getName();
			ReflectEntry entry = entries.get(name);
			if (entry == null) {
				missing.add(name);
			}
			else if (!entry.hasFlag(FLAG_ALL_PUBLIC_FIELDS) || !entry.hasFlag(FLAG_ALL_PUBLIC_METHODS)) {
				incompleteFlags.add(name);
			}
		}

		if (!missing.isEmpty() || !incompleteFlags.isEmpty()) {
			fail("reflect-config.json AST/diagnostic coverage gap — missing: " + missing
				+ ", missing allPublicFields/allPublicMethods: " + incompleteFlags);
		}
	}

	@Test(timeout = 30000)
	public void allRuntimeSt4ReflectedClassesAreRegistered() throws Exception {
		final Map<String, ReflectEntry> entries = loadReflectConfig();
		final Map<String, Set<String>> accessed = new TreeMap<String, Set<String>>();
		final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();

		// Run on an isolated worker thread so JavaTarget's ThreadLocal STGroup cache
		// never retains the recording ModelAdaptor on the JUnit test thread.
		Thread worker = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					runLiveSt4ReflectionAudit(accessed);
				}
				catch (Throwable t) {
					failure.set(t);
				}
			}
		}, "native-image-st4-reflect-audit");
		worker.setDaemon(true);
		worker.start();

		boolean workerFinished = false;
		try {
			worker.join(25000L);
			workerFinished = !worker.isAlive();
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			fail("Interrupted waiting for ST4 reflection audit worker");
		}
		if (!workerFinished) {
			worker.interrupt();
			fail("ST4 reflection audit worker did not complete within 25 seconds");
		}
		Throwable thrown = failure.get();
		if (thrown != null) {
			if (thrown instanceof AssertionError) {
				throw (AssertionError) thrown;
			}
			if (thrown instanceof Exception) {
				throw (Exception) thrown;
			}
			throw new AssertionError("ST4 reflection audit worker failed", thrown);
		}

		assertTrue("Audit must exercise RuleRefAST.options (InvokeRule)",
			accessed.containsKey("org.antlr.v4.tool.ast.RuleRefAST")
				&& accessed.get("org.antlr.v4.tool.ast.RuleRefAST").contains("options"));
		assertTrue("Audit must exercise LexerGrammar diagnostic properties",
			accessed.containsKey("org.antlr.v4.tool.LexerGrammar"));
		assertTrue("Audit must exercise LeftRecursiveRuleAltInfo",
			accessed.containsKey("org.antlr.v4.analysis.LeftRecursiveRuleAltInfo"));

		List<String> unregistered = new ArrayList<String>();
		for (Map.Entry<String, Set<String>> entry : accessed.entrySet()) {
			String className = entry.getKey();
			ReflectEntry reg = entries.get(className);
			if (reg == null) {
				unregistered.add(className + " (properties=" + entry.getValue() + ")");
			}
			else if (!reg.hasFlag(FLAG_ALL_PUBLIC_METHODS)
				|| (!"java.io.File".equals(className) && !reg.hasFlag(FLAG_ALL_PUBLIC_FIELDS)))
			{
				unregistered.add(className + " (incomplete flags, properties=" + entry.getValue() + ")");
			}
		}
		if (!unregistered.isEmpty()) {
			fail("Runtime ST4 reflection accessed class(es) not fully registered in reflect-config.json: "
				+ unregistered);
		}
	}

	private static void runLiveSt4ReflectionAudit(final Map<String, Set<String>> accessed) throws Exception {
		final ModelAdaptor<Object> recorder = new ModelAdaptor<Object>() {
			private final ObjectModelAdaptor<Object> delegate = new ObjectModelAdaptor<Object>();

			@Override
			public Object getProperty(Interpreter interp, ST self, Object o, Object property, String propertyName)
				throws STNoSuchPropertyException
			{
				if (o != null) {
					String name = o.getClass().getName();
					Set<String> props = accessed.get(name);
					if (props == null) {
						props = new TreeSet<String>();
						accessed.put(name, props);
					}
					props.add(propertyName);
				}
				return delegate.getProperty(interp, self, o, property, propertyName);
			}
		};

		Path dir = Files.createTempDirectory("antlr4-ni-reflect-audit-");
		final ModelAdaptor<? super Object> prevDefaultAdaptor = STGroup.defaultGroup.getModelAdaptor(Object.class);
		STGroup.defaultGroup.registerModelAdaptor(Object.class, recorder);
		try {
			String actionGrammar =
				"grammar AuditActions;\n"
				+ "@header { package org.example.audit; }\n"
				+ "@members { boolean ok() { return true; } }\n"
				+ "prog returns [int out]\n"
				+ "locals [int loc = 0]\n"
				+ "@init { $loc = 1; }\n"
				+ "@after { $out = $loc; }\n"
				+ "  : stmts+=stmt+ EOF { String s = $text; }\n"
				+ "  ;\n"
				+ "  catch [RuntimeException re] { throw re; }\n"
				+ "  finally { $loc++; }\n"
				+ "stmt : ID<text='let'> name=ID '=' e=expr ';' { String a = $name.text; int b = $name.line; "
				+ "int c = $name.pos; int d = $name.type; int ch = $name.channel; int idx = $name.index; "
				+ "int iv = $name.int; String rs = $e.text; Object st = $e.start; Object sp = $e.stop; "
				+ "Object rc = $e.ctx; int rv = $e.v; }\n"
				+ "     | {ok()}? 'print' a=argRule[1] (~ID | .) ';'\n"
				+ "     ;\n"
				+ "argRule[int p] returns [int v] : INT { $v = $p; } ;\n"
				+ "expr returns [int v]\n"
				+ "  : a=expr op=('*' | '/') b=expr # MulDiv\n"
				+ "  | <assoc=right> a=expr '^' b=expr # Pow\n"
				+ "  | a=expr op=('+' | '-') b=expr # AddSub\n"
				+ "  | INT # Lit\n"
				+ "  | ID # Var\n"
				+ "  | '(' expr ')' # Parens\n"
				+ "  ;\n"
				+ "ID : [a-zA-Z_][a-zA-Z0-9_]* ;\n"
				+ "INT : [0-9]+ ;\n"
				+ "WS : [ \\t\\r\\n]+ -> channel(HIDDEN) ;\n";

			String pureGrammar =
				"grammar AuditPure;\n"
				+ "prog : stmt+ EOF ;\n"
				+ "stmt : ID<text='let'> name=ID '=' expr ';' | 'if' expr 'then' stmt ('else' stmt)? ;\n"
				+ "expr : expr op=('*' | '/') expr | expr op=('+' | '-') expr | INT | ID | '(' expr ')' ;\n"
				+ "ID : [a-zA-Z_][a-zA-Z0-9_]* ;\n"
				+ "INT : [0-9]+ ;\n"
				+ "WS : [ \\t\\r\\n]+ -> channel(HIDDEN) ;\n";

			String lexerGrammar =
				"lexer grammar AuditLex;\n"
				+ "channels { CH1 }\n"
				+ "A : 'a' { int x = 1; } -> channel(CH1), pushMode(M1) ;\n"
				+ "B : {true}? 'b' ;\n"
				+ "mode M1;\n"
				+ "C : 'c' -> popMode ;\n";

			Path actionFile = dir.resolve("AuditActions.g4");
			Path pureFile = dir.resolve("AuditPure.g4");
			Path lexerFile = dir.resolve("AuditLex.g4");
			Files.write(actionFile, actionGrammar.getBytes(StandardCharsets.UTF_8));
			Files.write(pureFile, pureGrammar.getBytes(StandardCharsets.UTF_8));
			Files.write(lexerFile, lexerGrammar.getBytes(StandardCharsets.UTF_8));

			// Install recorder onto this worker thread's cached Java & split ST4 template groups.
			Tool bootstrap = new Tool();
			CodeGenerator bootstrapGen = new CodeGenerator(bootstrap, null, "Java");
			bootstrapGen.getTemplates().registerModelAdaptor(Object.class, recorder);
			((JavaTarget) bootstrapGen.getTarget()).getSplitTemplates().registerModelAdaptor(Object.class, recorder);

			// Exercise LeftRecursiveRules.stg.bin directly with recorder.
			PrecompiledSTGroup lrGroup =
				PrecompiledSTGroup.loadResource("org/antlr/v4/tool/templates/LeftRecursiveRules.stg.bin");
			assertNotNull("Expected precompiled LeftRecursiveRules.stg.bin", lrGroup);
			lrGroup.registerModelAdaptor(Object.class, recorder);
			ST lrAlt = lrGroup.getInstanceOf("recRuleAlt");
			lrAlt.add("alt", new LeftRecursiveRuleAltInfo(1, "INT"));
			lrAlt.add("precOption", "p");
			lrAlt.add("opPrec", 1);
			lrAlt.add("pred", "precpred(_ctx, 1)");
			assertTrue(lrAlt.render().contains("INT"));

			// 1. Monolithic ST4 codegen with actions, labels, options, left recursion, visitor, listener.
			runToolWithAssertions(new String[] {
				"-XdbgSTWait", "-Werror", "-visitor", "-listener", "-bounded-ll2",
				"-Xexact-output-dir", "-o", dir.resolve("out-actions").toString(), actionFile.toString()
			});

			// 2. Opt-in split-parser + static DFA + FlatCst + GreenCst ST4 codegen.
			runToolWithAssertions(new String[] {
				"-XdbgSTWait", "-Werror", "-visitor", "-listener",
				"-split-parser", "-static-lexer-dfa", "-static-parser-dfa",
				"-flat-cst", "-green-cst", "-bounded-ll2",
				"-Xexact-output-dir", "-o", dir.resolve("out-pure").toString(), pureFile.toString()
			});

			// 3. Separate lexer grammar ST4 codegen.
			runToolWithAssertions(new String[] {
				"-XdbgSTWait", "-Werror", "-static-lexer-dfa",
				"-Xexact-output-dir", "-o", dir.resolve("out-lex").toString(), lexerFile.toString()
			});

			// 4. BuildDependencyGenerator (depend.stg) + DOTGenerator (graphs.stg).
			Tool depTool = new Tool(new String[] {
				"-Xexact-output-dir", "-o", dir.resolve("out-dep").toString(), pureFile.toString()
			});
			Grammar pureG = depTool.loadGrammar(pureFile.toString());
			BuildDependencyGenerator depGen = new BuildDependencyGenerator(depTool, pureG);
			depGen.loadDependencyTemplates();
			ST depSt = depGen.getDependencies();
			depSt.groupThatCreatedThisInstance.registerModelAdaptor(Object.class, recorder);
			assertTrue(depSt.render().contains("AuditPureParser.java"));
			assertNotNull(new DOTGenerator(pureG).getDOT(pureG.atn.ruleToStartState[0]));

			// 5. ErrorManager diagnostics exercising LexerGrammar, Grammar, Rule, Throwable across all 3 formats.
			Tool lexLoadTool = new Tool();
			Grammar lg = lexLoadTool.loadGrammar(lexerFile.toString());
			assertTrue("Expected LexerGrammar instance", lg instanceof LexerGrammar);

			Tool errTool = new Tool();
			errTool.longMessages = true;
			Rule sampleRule = new Rule(lg, "r1", null, 0);
			for (String fmt : new String[] { "antlr", "gnu", "vs2005" }) {
				errTool.errMgr.setFormat(fmt);
				assertNotNull(errTool.errMgr.getMessageTemplate(
					new GrammarSemanticsMessage(ErrorType.NO_RULES, "AuditLex.g4", null, "AuditLex", lg)).render());
				assertNotNull(errTool.errMgr.getMessageTemplate(
					new GrammarSemanticsMessage(ErrorType.INVALID_IMPORT, "AuditLex.g4", null, lg, pureG)).render());
				assertNotNull(errTool.errMgr.getMessageTemplate(
					new GrammarSemanticsMessage(ErrorType.IMPORT_NAME_CLASH, "AuditLex.g4", null, pureG, lg)).render());
				assertNotNull(errTool.errMgr.getMessageTemplate(
					new LeftRecursionCyclesMessage(
						"AuditPure.g4",
						Collections.singletonList(Collections.singletonList(sampleRule)))).render());
				assertNotNull(errTool.errMgr.getMessageTemplate(
					new ToolMessage(ErrorType.INTERNAL_ERROR, new RuntimeException("audit"), "a", "b")).render());
			}
		}
		finally {
			STGroup.defaultGroup.registerModelAdaptor(Object.class, prevDefaultAdaptor);
			deleteRecursively(dir.toFile());
		}
	}

	private static void runToolWithAssertions(String[] args) {
		Tool tool = new Tool(args);
		tool.processGrammarsOnCommandLine();
		assertEquals("Unexpected tool errors for args " + java.util.Arrays.toString(args),
			0, tool.errMgr.getNumErrors());
	}

	private static void deleteRecursively(File target) {
		if (target == null || !target.exists()) {
			return;
		}
		File[] children = target.listFiles();
		if (children != null) {
			for (File child : children) {
				deleteRecursively(child);
			}
		}
		target.delete();
	}

	@Test
	public void reflectConfigParserCapturesAllBooleanFlagsAndRejectsMalformedJson() {
		assertTrue("Empty JSON array must parse to empty map",
			ReflectConfigJsonParser.parse(" [ \n\t ] ").isEmpty());

		String valid =
			"[\n"
			+ "  { \"name\": \"com.example.Writer$Inner\\u0024\\u004A\\u006a\", "
			+ "\"allPublicConstructors\": true, \"allDeclaredConstructors\": true, \"allPublicFields\": false },\n"
			+ "  { \"allDeclaredMethods\": true, \"allDeclaredFields\": true, "
			+ "\"name\": \"com.example.Runtime\", \"allPublicMethods\": true },\n"
			+ "  { \"name\": \"com.example.Escaped\\\"\\\\\\/\\b\\f\\n\\r\\t\" }\n"
			+ "]";
		Map<String, ReflectEntry> parsed = ReflectConfigJsonParser.parse(valid);
		assertEquals(3, parsed.size());

		ReflectEntry writer = parsed.get("com.example.Writer$Inner$Jj");
		assertNotNull(writer);
		assertTrue(writer.hasFlag(FLAG_ALL_PUBLIC_CONSTRUCTORS));
		assertTrue(writer.hasFlag(FLAG_ALL_DECLARED_CONSTRUCTORS));
		assertFalse(writer.hasFlag(FLAG_ALL_PUBLIC_FIELDS));
		assertEquals(Boolean.FALSE, writer.flags.get(FLAG_ALL_PUBLIC_FIELDS));
		assertFalse(writer.hasFlag(FLAG_ALL_DECLARED_METHODS));

		ReflectEntry rt = parsed.get("com.example.Runtime");
		assertNotNull(rt);
		assertTrue(rt.hasFlag(FLAG_ALL_DECLARED_METHODS));
		assertTrue(rt.hasFlag("allDeclaredFields"));
		assertTrue(rt.hasFlag(FLAG_ALL_PUBLIC_METHODS));

		ReflectEntry escaped = parsed.get("com.example.Escaped\"\\/\b\f\n\r\t");
		assertNotNull(escaped);
		assertTrue(escaped.flags.isEmpty());

		assertParserRejects(null, "null");
		assertParserRejects("", "array");
		assertParserRejects("{}", "array");
		assertParserRejects("\"not-array\"", "array");
		assertParserRejects("[123]", "object");
		assertParserRejects("[\"Foo\"]", "object");
		assertParserRejects("[{\"name\":\"A\"}] trailing", "trailing");
		assertParserRejects("[{\"name\":\"A\"}][]", "trailing");
		assertParserRejects("[{\"name\":\"A\"},]", "object");
		assertParserRejects("[{\"name\":\"A\",}]", "string");
		assertParserRejects("[{\"name\":\"A\" \"allPublicMethods\":true}]", "Expected ',' or '}'");
		assertParserRejects("[{\"name\" \"A\"}]", "Expected ':'");
		assertParserRejects("[{\"name\":\"A\",\"condition\":{\"typeReachable\":\"B\"}}]", "nested JSON object");
		assertParserRejects("[{\"name\":\"A\",\"methods\":[{\"name\":\"m\"}]}]", "nested JSON array");
		assertParserRejects("[{\"name\":{}}]", "nested JSON object");
		assertParserRejects("[{\"name\":[]}]", "nested JSON array");
		assertParserRejects("[{\"name\":\"A\",\"allPublicMethods\":true,\"allPublicMethods\":false}]", "Duplicate key");
		assertParserRejects("[{\"name\":\"A\",\"name\":\"B\"}]", "Duplicate key");
		assertParserRejects("[{\"name\":\"A\"},{\"name\":\"A\"}]", "Duplicate reflect-config.json entry");
		assertParserRejects("[{\"name\":\"A\",\"allPublicMethods\":\"true\"}]", "boolean");
		assertParserRejects("[{\"name\":\"A\",\"allPublicMethods\":1}]", "boolean");
		assertParserRejects("[{\"name\":\"A\",\"allPublicMethods\":null}]", "boolean");
		assertParserRejects("[{\"name\":\"A\",\"allPublicMethods\":true1}]", "boolean");
		assertParserRejects("[{\"name\":\"A\",\"allPublicMethods\":tru}]", "boolean");
		assertParserRejects("[{\"name\":true}]", "string value for \"name\"");
		assertParserRejects("[{\"name\":null}]", "string value for \"name\"");
		assertParserRejects("[{\"allPublicMethods\":true}]", "missing \"name\"");
		assertParserRejects("[{}]", "missing \"name\"");
		assertParserRejects("[{\"name\":\"   \"}]", "empty \"name\"");
		assertParserRejects("[{\"name\":\"unterminated", "Unterminated JSON string");
		assertParserRejects("[{\"name\":\"bad\\", "Unterminated escape");
		assertParserRejects("[{\"name\":\"bad\\x\"}]", "Invalid escape");
		assertParserRejects("[{\"name\":\"bad\\u123g\"}]", "Invalid hex");
		assertParserRejects("[{\"name\":\"bad\\u12\"}]", "Invalid hex");
		assertParserRejects("[{\"name\":\"bad\\u\uFF10041\"}]", "Invalid hex");
		assertParserRejects("[{\"name\":\"bad\\u\u0660041\"}]", "Invalid hex");
		assertParserRejects("[{\"name\":\"bad\\u12", "Incomplete \\uXXXX");
		assertParserRejects("[{\"name\":\"line\nbreak\"}]", "Unescaped control");
		assertParserRejects("[{\"name\":\"A\"}", "Expected ',' or ']'");
	}

	private static void assertParserRejects(String json, String expectedMessageFragment) {
		try {
			ReflectConfigJsonParser.parse(json);
			fail("Expected ReflectConfigJsonParser to reject invalid JSON: " + json);
		}
		catch (IllegalArgumentException ex) {
			assertTrue("Expected failure message containing <" + expectedMessageFragment + "> but got: "
				+ ex.getMessage(), ex.getMessage() != null && ex.getMessage().contains(expectedMessageFragment));
		}
	}

	private static void assertPublicMembers(Map<String, ReflectEntry> entries, String className) {
		assertFlag(entries, className, FLAG_ALL_PUBLIC_FIELDS);
		assertFlag(entries, className, FLAG_ALL_PUBLIC_METHODS);
	}

	private static void assertFlag(Map<String, ReflectEntry> entries, String className, String flagName) {
		ReflectEntry entry = entries.get(className);
		assertNotNull(className + " must be registered in reflect-config.json", entry);
		assertTrue(className + " must enable " + flagName, entry.hasFlag(flagName));
	}

	private static boolean isEligibleTemplateModelClass(Class<?> cls) {
		return Modifier.isPublic(cls.getModifiers())
			&& !cls.isInterface()
			&& !cls.isEnum()
			&& !cls.isAnnotation()
			&& !cls.isAnonymousClass()
			&& !cls.isLocalClass()
			&& !cls.isSynthetic();
	}

	private static void collectReferencedModelTypes(Type type, Set<Class<?>> required, Queue<Class<?>> worklist) {
		if (type instanceof Class<?>) {
			Class<?> cls = (Class<?>) type;
			while (cls.isArray()) {
				cls = cls.getComponentType();
			}
			if (cls.getName().startsWith(MODEL_PACKAGE_PREFIX)
				&& isEligibleTemplateModelClass(cls)
				&& !NON_TEMPLATE_EXCLUSIONS.contains(cls.getName()))
			{
				if (required.add(cls)) {
					worklist.add(cls);
				}
			}
		}
		else if (type instanceof ParameterizedType) {
			ParameterizedType pt = (ParameterizedType) type;
			collectReferencedModelTypes(pt.getRawType(), required, worklist);
			for (Type arg : pt.getActualTypeArguments()) {
				collectReferencedModelTypes(arg, required, worklist);
			}
		}
		else if (type instanceof GenericArrayType) {
			collectReferencedModelTypes(((GenericArrayType) type).getGenericComponentType(), required, worklist);
		}
		else if (type instanceof WildcardType) {
			WildcardType wt = (WildcardType) type;
			for (Type bound : wt.getUpperBounds()) {
				collectReferencedModelTypes(bound, required, worklist);
			}
			for (Type bound : wt.getLowerBounds()) {
				collectReferencedModelTypes(bound, required, worklist);
			}
		}
	}

	private static Set<String> discoverClassesUnder(Class<?> anchor, String pathPrefix, boolean recursive)
		throws Exception
	{
		URL codeSource = anchor.getProtectionDomain().getCodeSource().getLocation();
		assertNotNull("Unable to locate code source for " + anchor.getName(), codeSource);
		File location = new File(codeSource.toURI());
		Set<String> classNames = new TreeSet<String>();
		if (location.isDirectory()) {
			File pkgDir = new File(location, pathPrefix);
			assertTrue("Expected compiled directory: " + pkgDir.getAbsolutePath(), pkgDir.isDirectory());
			collectClassesFromDirectory(location, pkgDir, recursive, classNames);
		}
		else {
			assertTrue("Expected compiled JAR: " + location.getAbsolutePath(), location.isFile());
			try (JarFile jar = new JarFile(location)) {
				Enumeration<JarEntry> entries = jar.entries();
				while (entries.hasMoreElements()) {
					String name = entries.nextElement().getName();
					if (name.startsWith(pathPrefix) && name.endsWith(".class")) {
						String suffix = name.substring(pathPrefix.length());
						if (recursive || suffix.indexOf('/') < 0) {
							classNames.add(name.substring(0, name.length() - 6).replace('/', '.'));
						}
					}
				}
			}
		}
		return classNames;
	}

	private static void collectClassesFromDirectory(File root, File dir, boolean recursive, Set<String> out) {
		File[] children = dir.listFiles();
		if (children == null) {
			return;
		}
		for (File child : children) {
			if (child.isDirectory()) {
				if (recursive) {
					collectClassesFromDirectory(root, child, true, out);
				}
			}
			else if (child.getName().endsWith(".class")) {
				String rel = root.toPath().relativize(child.toPath()).toString().replace('\\', '/');
				out.add(rel.substring(0, rel.length() - 6).replace('/', '.'));
			}
		}
	}

	private static Map<String, ReflectEntry> loadReflectConfig() throws IOException {
		String json;
		try (InputStream is = TestNativeImageReflectConfig.class.getResourceAsStream(REFLECT_CONFIG_RESOURCE)) {
			assertNotNull("Missing classpath resource: " + REFLECT_CONFIG_RESOURCE, is);
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			byte[] buf = new byte[4096];
			int n;
			while ((n = is.read(buf)) != -1) {
				out.write(buf, 0, n);
			}
			json = new String(out.toByteArray(), StandardCharsets.UTF_8);
		}
		return ReflectConfigJsonParser.parse(json);
	}
}
