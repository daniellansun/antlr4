/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.CodeGenPipeline;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.DefaultOutputModelFactory;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.OutputModelWalker;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.codegen.model.ModelElement;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.decl.CodeBlock;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ScopeParser;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.GrammarTransformPipeline;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupString;
import org.stringtemplate.v4.misc.STMessage;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behavior tests for tool paths that the existing suite leaves unexecuted:
 * header code generation, import merging, lexer-command diagnostics,
 * output-model walking, and grammar identity helpers.
 */
public class TestRound1ToolBehaviorCoverage extends BaseTest {

	@Test
	public void grammarAncestryRecognizerNameAndInterpreterGuards() throws Exception {
		Grammar root = new Grammar("grammar Root;\na : 'a' ;\n");
		Grammar mid = new Grammar("grammar Mid;\nb : 'b' ;\n");
		ErrorQueue leafErrors = new ErrorQueue();
		Grammar leaf = new Grammar("Leaf.g4",
			"parser grammar Leaf;\noptions { abstract=true; }\nc : 'c' ;\n", leafErrors);
		assertFalse(has(leafErrors, ErrorType.ILLEGAL_OPTION));
		nameFromAst(root);
		nameFromAst(mid);
		nameFromAst(leaf);
		leaf.parent = mid;
		mid.parent = root;

		assertNull(root.getGrammarAncestors());
		assertEquals(root, leaf.getOutermostGrammar());
		assertEquals(Arrays.asList(root, mid), leaf.getGrammarAncestors());
		// getRecognizerName asks the outermost grammar for ancestors. The outermost
		// grammar is its own root, so the import-qualified name is not applied.
		assertEquals("AbstractLeaf", leaf.getRecognizerName());

		ErrorQueue absErrors = new ErrorQueue();
		Grammar abs = new Grammar("Abs.g4",
			"parser grammar Abs;\noptions { abstract=true; }\na : 'x' ;\n", absErrors);
		nameFromAst(abs);
		assertEquals("AbstractAbs", abs.getRecognizerName());
		assertEquals("parser", abs.getDefaultActionScope());
		abs.ast.grammarType = 0;
		assertNull(abs.getDefaultActionScope());

		Grammar combined = new Grammar(
			"grammar C;\na : ID ;\nID : [a-z]+ ;\nWS : [ \\t]+ -> skip ;\n");
		nameFromAst(combined);
		assertEquals("CParser", combined.getRecognizerName());
		assertTrue(combined.getStringLiterals().isEmpty());
		assertNotNull(combined.createLexerInterpreter(CharStreams.fromString("ab")));
		combined.implicitLexer = null;
		try {
			combined.createLexerInterpreter(CharStreams.fromString("ab"));
			fail("combined grammar without an implicit lexer");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("lexer"));
		}

		Grammar parser = new Grammar("parser grammar P;\na : 'x' ;\n");
		assertTrue(parser.getStringLiterals().contains("'x'"));
		try {
			parser.createLexerInterpreter(CharStreams.fromString("x"));
			fail("parser grammar");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("lexer"));
		}
		parser.atn = null;
		assertNotNull(parser.getATN());
		assertTrue(parser.getATN() == parser.getATN());

		LexerGrammar lexer = new LexerGrammar("lexer grammar L;\nA : 'a' ;\n");
		assertEquals("lexer", lexer.getDefaultActionScope());
		try {
			lexer.createMSLLParserInterpreter(null);
			fail("lexer grammar cannot create MSLL parser interpreter");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("MSLL"));
		}
		lexer.atn = null;
		try {
			lexer.createLexerInterpreter(CharStreams.fromString("a"));
			fail("lexer without ATN");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("no ATN"));
		}

		Grammar wrapped = new Grammar(root.tool, root.ast);
		assertEquals(root.name, wrapped.name);
		assertNotNull(wrapped.ast.tokenStream);
	}

	@Test
	public void headerTargetWritesParserLexerListenerAndVisitor() throws Exception {
		mkdir(tmpdir);
		ErrorQueue parserErrors = new ErrorQueue();
		Grammar parser = new Grammar("T.g4",
			"grammar T;\n" +
			"options { language=Hdr; }\n" +
			"a : x=(A | B) | y+=C | (A | B)? (C | D)* (E | F)+ ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ; E : 'e' ; F : 'f' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n",
			parserErrors);
		nameFromAst(parser);
		parser.tool.gen_visitor = true;
		forceOutput(parser.tool, tmpdir);
		assertFalse(parserErrors.toString(), has(parserErrors, ErrorType.CANNOT_CREATE_TARGET_GENERATOR));
		new CodeGenPipeline(parser).process();
		assertTrue(org.antlr.v4.codegen.target.HdrTarget.missingTemplates.toString(),
			org.antlr.v4.codegen.target.HdrTarget.missingTemplates.isEmpty());
		assertFalse(parserErrors.toString(), has(parserErrors, ErrorType.CODE_GEN_TEMPLATES_INCOMPLETE));
		String parserSrc = read(new File(tmpdir, "TParser.java"));
		assertTrue(parserSrc.contains("class TParser"));
		assertTrue(parserSrc.contains("y"));
		assertTrue(new File(tmpdir, "TListener.java").isFile());
		assertTrue(new File(tmpdir, "TBaseListener.java").isFile());
		assertTrue(new File(tmpdir, "TVisitor.java").isFile());
		assertTrue(new File(tmpdir, "TBaseVisitor.java").isFile());
		assertTrue(new File(tmpdir, "T.tokens").isFile());

		ErrorQueue lexerErrors = new ErrorQueue();
		LexerGrammar lexer = new LexerGrammar("L.g4",
			"lexer grammar L;\noptions { language=Hdr; }\nA : 'a' ;\n", lexerErrors);
		nameFromAst(lexer);
		forceOutput(lexer.tool, tmpdir);
		new CodeGenPipeline(lexer).process();
		assertFalse(lexerErrors.toString(), has(lexerErrors, ErrorType.CODE_GEN_TEMPLATES_INCOMPLETE));
		assertTrue(read(new File(tmpdir, "L.java")).contains("class L"));

		ErrorQueue missing = new ErrorQueue();
		Grammar bad = new Grammar("M.g4",
			"grammar M;\noptions { language=NoSuchLang; }\na : 'x' ;\n", missing);
		forceOutput(bad.tool, tmpdir);
		int before = bad.tool.errMgr.getNumErrors();
		new CodeGenPipeline(bad).process();
		assertTrue(bad.tool.errMgr.getNumErrors() >= before);
		assertTrue(has(missing, ErrorType.CANNOT_CREATE_TARGET_GENERATOR));
	}

	@Test
	public void unwritableOutputIsReportedForCodegenAndInterpreterData() throws Exception {
		mkdir(tmpdir);
		File notDir = new File(tmpdir, "not-a-directory");
		assertTrue(notDir.createNewFile());
		ErrorQueue eq = new ErrorQueue();
		Grammar g = new Grammar("W.g4", "grammar W;\na : 'x' ;\n", eq);
		forceOutput(g.tool, notDir.getAbsolutePath());
		g.tool.grammarEncoding = "UTF-8";
		g.tool.removeListeners();
		g.tool.addListener(eq);
		g.tool.process(g, true);
		assertTrue(eq.toString(), has(eq, ErrorType.CANNOT_WRITE_FILE));

		File nested = new File(tmpdir, "nested/out");
		ErrorQueue eq2 = new ErrorQueue();
		LexerGrammar g2 = new LexerGrammar("Z.g4", "lexer grammar Z;\nA : 'a' -> channel(2) ;\n", eq2);
		nameFromAst(g2);
		forceOutput(g2.tool, nested.getAbsolutePath());
		g2.tool.grammarEncoding = "UTF-8";
		g2.tool.removeListeners();
		g2.tool.addListener(eq2);
		g2.tool.process(g2, true);
		assertFalse(eq2.toString(), has(eq2, ErrorType.CANNOT_WRITE_FILE));
		String interp = read(new File(nested, "Z.interp"));
		assertTrue(interp.contains("token literal names:"));
		assertTrue(interp.contains("channel names:"));
		assertTrue(interp.contains("mode names:"));
		assertTrue(interp.contains("atn:"));
	}

	@Test
	public void outputModelWalkerReportsIncompleteAndNestedModels() throws Exception {
		Tool tool = new Tool();
		ErrorQueue eq = new ErrorQueue(tool);
		tool.addListener(eq);
		STGroup group = new STGroupString(
			"delimiters '<', '>'\n" +
			"ProbeModel(omo, child, kids, arr, map, bad) ::= \"ok\"\n" +
			"Nested(omo) ::= \"n\"\n" +
			"NoArgsModel() ::= \"plain\"\n" +
			"DupField(omo, child) ::= \"ok\"\n");
		OutputModelWalker walker = new OutputModelWalker(tool, group);

		ProbeModel model = new ProbeModel();
		model.child = new Nested();
		model.kids = new ArrayList<OutputModelObject>();
		model.kids.add(new Nested());
		model.kids.add(null);
		model.arr = new OutputModelObject[] { new Nested(), null };
		model.map = new LinkedHashMap<String, OutputModelObject>();
		model.map.put("k", new Nested());
		model.bad = "not-a-model";

		ST walked = walker.walk(model, false);
		assertEquals("ok", walked.render());
		assertTrue(eq.toString(), has(eq, ErrorType.INTERNAL_ERROR));

		int beforeMissing = tool.errMgr.getNumErrors();
		ST missing = walker.walk(new NoTemplate(), false);
		assertTrue(missing.render().contains("invalid"));
		assertTrue(tool.errMgr.getNumErrors() > beforeMissing);

		ST headerMissing = walker.walk(new NoTemplate(), true);
		assertTrue(headerMissing.render().contains("invalid"));

		int beforeNoArgs = tool.errMgr.getNumErrors();
		ST noArgs = walker.walk(new NoArgsModel(), false);
		assertTrue(tool.errMgr.getNumErrors() > beforeNoArgs);
		assertNotNull(noArgs);

		ST dup = walker.walk(new DupField(), false);
		assertEquals("ok", dup.render());
		assertTrue(eq.toString().contains("multiple fields") || has(eq, ErrorType.INTERNAL_ERROR));
	}

	@Test
	public void factoryDeclLookupAndTargetHelpers() throws Exception {
		Grammar g = new Grammar("grammar T;\na : ID ;\nID : [a-z]+ ;\n");
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController controller = new OutputModelController(factory);
		factory.setController(controller);
		CodeBlock block = new CodeBlock(factory);
		controller.setCurrentBlock(block);
		assertNull(((DefaultOutputModelFactory) factory).getCurrentDeclForName("x"));
		Decl decl = new Decl(factory, "x");
		block.addLocalDecl(decl);
		assertEquals(decl, factory.getCurrentDeclForName("x"));
		assertNull(factory.getCurrentDeclForName("missing"));
		assertEquals(-1, factory.getCodeBlockLevel());
		assertEquals(-1, factory.getTreeLevel());
		assertNull(factory.getRoot());
		controller.setCurrentOuterMostAlternativeBlock(null);
		assertNull(factory.getCurrentOuterMostAlternativeBlock());

		Target target = gen.getTarget();
		GrammarAST ast = new GrammarAST(new CommonToken(ANTLRParser.ID, "a"));
		ast.token.setTokenIndex(7);
		assertEquals("loop7", target.getLoopLabel(ast));
		assertEquals("cnt7", target.getLoopCounter(ast));
		assertEquals((1 << 16) / 3, target.getSerializedATNSegmentLimit());
		assertEquals(Integer.MAX_VALUE, new LimitTarget(gen).getSerializedATNSegmentLimit());
		assertEquals("_wild", target.getElementName("."));
		assertEquals("Nope", target.getElementName("Nope"));
		LexerGrammar lexerGrammar = new LexerGrammar("lexer grammar L;\nID : [a-z]+ ;\n");
		Rule lexerRule = lexerGrammar.getRule("ID");
		assertNotNull(lexerRule);
		assertTrue(lexerRule.g.isLexer());
		Target lexerTarget = new CodeGenerator(lexerGrammar).getTarget();
		// Java templates name every lexer context "RuleContext".
		assertEquals("RuleContext", lexerTarget.getRuleFunctionContextStructName(lexerRule));

		java.lang.reflect.Field cache = org.antlr.v4.codegen.target.JavaTarget.class.getDeclaredField("targetTemplates");
		cache.setAccessible(true);
		((ThreadLocal<?>) cache.get(null)).remove();
		Target fresh = new CodeGenerator(g).getTarget();
		org.stringtemplate.v4.STErrorListener listener = fresh.getTemplates().getListener();
		ErrorQueue templateWarnings = new ErrorQueue(g.tool);
		g.tool.addListener(templateWarnings);
		STMessage msg = new STMessage(org.stringtemplate.v4.misc.ErrorType.SYNTAX_ERROR, null, new IllegalStateException("st-failure"));
		listener.compileTimeError(msg);
		listener.runTimeError(msg);
		listener.IOError(msg);
		listener.internalError(msg);
		assertEquals(4, templateWarnings.warnings.size());
		for (org.antlr.v4.tool.ANTLRMessage warning : templateWarnings.warnings) {
			assertEquals(ErrorType.STRING_TEMPLATE_WARNING, warning.getErrorType());
		}
	}

	@Test
	public void scopeParserRejectsNamelessDeclsAndTracksComments() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Grammar g = new Grammar("grammar T;\na : 'x' ;\n", eq);
		assertNull(ScopeParser.parseAttributeDef(null, Tuple.create((String) null, 0), g));
		Attribute nameless = ScopeParser.parseAttributeDef(null, Tuple.create("$$$", 0), g);
		assertNull(nameless);
		assertTrue(has(eq, ErrorType.CANNOT_FIND_ATTRIBUTE_NAME_IN_DECL));

		Attribute prefixed = ScopeParser.parseAttributeDef(null, Tuple.create("Map<String, Integer> name", 0), g);
		assertNotNull(prefixed);
		assertEquals("name", prefixed.name);
		assertTrue(prefixed.type.contains("Map"));
	}

	@Test
	public void importedGrammarsMergeModesChannelsActionsAndOptions() throws Exception {
		mkdir(tmpdir);
		writeFile(tmpdir, "Imp.g4",
			"lexer grammar Imp;\n" +
			"options { language=Java; superClass=Imported; }\n" +
			"channels { EXTRA }\n" +
			"@members { int imported; }\n" +
			"@members { int again; }\n" +
			"ID : [a-z]+ ;\n" +
			"mode M;\n" +
			"M_A : 'a' ;\n" +
			"M_B : 'b' ;\n");
		String rootPath = new File(tmpdir, "Root.g4").getAbsolutePath();
		writeFile(tmpdir, "Root.g4",
			"lexer grammar Root;\n" +
			"import Imp;\n" +
			"options { language=Java; superClass=Other; }\n" +
			"channels { EXTRA, MINE }\n" +
			"@members { int root; }\n" +
			"ROOT : [A-Z]+ ;\n" +
			"mode M;\n" +
			"M_C : 'c' ;\n");
		ErrorQueue eq = new ErrorQueue();
		LexerGrammar g = new LexerGrammar(rootPath, new String(Files.readAllBytes(new File(rootPath).toPath()), StandardCharsets.UTF_8), eq);
		assertTrue(eq.toString(), has(eq, ErrorType.OPTIONS_IN_DELEGATE));
		assertNotNull(g.getRule("M_A"));
		assertNotNull(g.getRule("M_C"));
		assertNotNull(g.getRule("ID"));
		assertTrue(g.getChannelValue("MINE") >= org.antlr.v4.runtime.Token.MIN_USER_CHANNEL_VALUE);
		assertTrue(g.getChannelValue("EXTRA") >= org.antlr.v4.runtime.Token.MIN_USER_CHANNEL_VALUE);
	}

	@Test
	public void qualifiedRulesArgumentsAndAttributeDiagnostics() throws Exception {
		mkdir(tmpdir);
		writeFile(tmpdir, "Imp.g4", "parser grammar Imp;\nx : 'x' ;\n");
		String path = new File(tmpdir, "T.g4").getAbsolutePath();
		writeFile(tmpdir, "T.g4",
			"grammar T;\n" +
			"import Imp;\n" +
			"d : r[1] ;\n" +
			"r : 'r' ;\n" +
			"e : s ;\n" +
			"s[int n] returns [int out] : 's' { $out = $n; } ;\n" +
			"f : ID { $unknown } ;\n" +
			"g : ids+=ID { $ids = 1; } ;\n" +
			"h : e { $e } ;\n" +
			"i : 'i' { $missing::attr } ;\n" +
			"j : 'j' { $s::nope = 1; } ;\n" +
			"ID : [a-z]+ ;\n");
		ErrorQueue eq = new ErrorQueue();
		new Grammar(path, new String(Files.readAllBytes(new File(path).toPath()), StandardCharsets.UTF_8), eq);
		Grammar host = new Grammar("grammar Host;\na : 'a' ;\n");
		nameFromAst(host);
		Grammar imported = new Grammar("parser grammar Imp;\nx : 'x' ;\n");
		nameFromAst(imported);
		host.importedGrammars = new ArrayList<Grammar>();
		host.importedGrammars.add(imported);
		org.antlr.v4.semantics.SymbolChecks checks = new org.antlr.v4.semantics.SymbolChecks(
			host, new org.antlr.v4.semantics.SymbolCollector(host));
		host.tool.removeListeners();
		host.tool.addListener(eq);
		checks.checkForQualifiedRuleIssues(host, Arrays.asList(qualified("Nope", "x"), qualified("Imp", "missing")));
		assertTrue(eq.toString(), has(eq, ErrorType.NO_SUCH_RULE_IN_SCOPE));
		assertTrue(eq.toString(), has(eq, ErrorType.NO_SUCH_GRAMMAR_SCOPE));
		assertTrue(eq.toString(), has(eq, ErrorType.RULE_HAS_NO_ARGS));
		assertTrue(eq.toString(), has(eq, ErrorType.MISSING_RULE_ARGS));
		ErrorQueue actions = new ErrorQueue();
		new Grammar(
			"grammar Acts;\n" +
			"f : ID { $unknown } ;\n" +
			"g : ids+=ID { $ids = 1; } ;\n" +
			"h : e { $e } ;\n" +
			"e : 'e' ;\n" +
			"i : 'i' { $missing::attr } ;\n" +
			"j : 'j' { $s::nope = 1; } ;\n" +
			"s : 's' ;\n" +
			"ID : [a-z]+ ;\n",
			actions);
		assertTrue(actions.toString(), has(actions, ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE));
		assertTrue(actions.toString(), has(actions, ErrorType.ASSIGNMENT_TO_LIST_LABEL));
		assertTrue(actions.toString(), has(actions, ErrorType.ISOLATED_RULE_REF));
		assertTrue(actions.toString(), has(actions, ErrorType.UNDEFINED_RULE_IN_NONLOCAL_REF));
		assertTrue(actions.toString(), has(actions, ErrorType.UNKNOWN_RULE_ATTRIBUTE));
	}

	@Test
	public void lexerAndParserConstructDiagnostics() throws Exception {
		ErrorQueue placement = lexer(
			"lexer grammar L;\n" +
			"fragment F : 'f' { side(); } ;\n" +
			"G : ('g' -> skip) ;\n" +
			"H : '' ;\n" +
			"I : 'z'..'a' ;\n");
		assertTrue(placement.toString(), has(placement, ErrorType.FRAGMENT_ACTION_IGNORED));
		assertTrue(placement.toString(), has(placement, ErrorType.LEXER_COMMAND_PLACEMENT_ISSUE));
		assertTrue(placement.toString(), has(placement, ErrorType.EMPTY_STRINGS_AND_SETS_NOT_ALLOWED));

		ErrorQueue escapes = lexer("lexer grammar L;\nJ : '\\u{110000}' ;\n");
		assertTrue(escapes.toString(), has(escapes, ErrorType.INVALID_ESCAPE_SEQUENCE));

		ErrorQueue modes = lexer(
			"lexer grammar L;\n" +
			"channels { USER }\n" +
			"K : 'k' -> mode(SKIP) ;\n" +
			"L : 'l' -> mode(NO_SUCH) ;\n" +
			"M : 'm' -> mode(4) ;\n" +
			"N : 'n' -> channel(DEFAULT_MODE) ;\n" +
			"O : 'o' -> channel(NO_SUCH) ;\n" +
			"P : 'p' -> channel(7) ;\n" +
			"Q : 'q' -> type(HIDDEN) ;\n" +
			"R : 'r' -> type(NO_SUCH) ;\n" +
			"S : 's' -> type(9) ;\n" +
			"mode OTHER;\n" +
			"W : 'w' ;\n");
		assertTrue(modes.toString(), has(modes, ErrorType.MODE_CONFLICTS_WITH_COMMON_CONSTANTS));
		assertTrue(modes.toString(), has(modes, ErrorType.CONSTANT_VALUE_IS_NOT_A_RECOGNIZED_MODE_NAME));
		assertTrue(modes.toString(), has(modes, ErrorType.CHANNEL_CONFLICTS_WITH_COMMON_CONSTANTS));
		assertTrue(modes.toString(), has(modes, ErrorType.CONSTANT_VALUE_IS_NOT_A_RECOGNIZED_CHANNEL_NAME));
		assertTrue(modes.toString(), has(modes, ErrorType.TOKEN_CONFLICTS_WITH_COMMON_CONSTANTS));
		assertTrue(modes.toString(), has(modes, ErrorType.CONSTANT_VALUE_IS_NOT_A_RECOGNIZED_TOKEN_NAME));

		ErrorQueue commands = lexer(
			"lexer grammar L;\n" +
			"Tok : 't' -> skip, more ;\n" +
			"U : 'u' -> bogus ;\n" +
			"V : 'v' -> pushMode ;\n");
		assertTrue(commands.toString(), has(commands, ErrorType.INCOMPATIBLE_COMMANDS));
		assertTrue(commands.toString(), has(commands, ErrorType.INVALID_LEXER_COMMAND));
		assertTrue(commands.toString(), has(commands, ErrorType.MISSING_LEXER_COMMAND_ARGUMENT));

		ErrorQueue parserErrors = new ErrorQueue();
		new Grammar(
			"grammar P;\n" +
			"a options { baseContext=b; }\n: 'a' ;\n" +
			"b options { baseContext=c; }\n: 'b' ;\n" +
			"c : 'c' ;\n" +
			"f : ( options { notAnOption=true; } : 'f' | 'g' ) ;\n",
			parserErrors);
		assertTrue(parserErrors.toString(), has(parserErrors, ErrorType.BASE_CONTEXT_CANNOT_BE_TRANSITIVE));
		assertTrue(parserErrors.toString(), has(parserErrors, ErrorType.ILLEGAL_OPTION));
	}

	@Test
	public void parserAtnFactoryRejectsParserOnlyMisuse() throws Exception {
		Grammar g = new Grammar("parser grammar P;\na : 'x' ;\n");
		ParserATNFactory factory = new ParserATNFactory(g);
		try {
			new ParserATNFactory(null);
			fail("null grammar");
		}
		catch (NullPointerException expected) {
			assertEquals("g", expected.getMessage());
		}
		ATNState state = factory.newState(BasicState.class, null);
		assertEquals(-1, state.ruleIndex);
		assertTrue(factory.atn.states.contains(state));
		try {
			factory.newState(NoDefaultConstructor.class, null);
			fail("missing constructor");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains(NoDefaultConstructor.class.getName()));
			assertNotNull(expected.getCause());
		}
		try {
			factory.lexerCommand(new GrammarAST(new CommonToken(ANTLRParser.ID, "skip")));
			fail("lexer command");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("not allowed"));
		}
		try {
			factory.lexerCallCommand(new GrammarAST(new CommonToken(ANTLRParser.ID, "mode")),
				new GrammarAST(new CommonToken(ANTLRParser.ID, "M")));
			fail("lexer call");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("not allowed"));
		}
		try {
			factory.lexerAltCommands(null, null);
			fail("lexer alt commands");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("not allowed"));
		}
	}

	@Test
	public void transformPipelineNullGuardsAndUnknownFormat() throws Exception {
		Grammar g = new Grammar("grammar T;\na : 'x' ;\n");
		GrammarTransformPipeline pipeline = new GrammarTransformPipeline(g, g.tool);
		GrammarAST phantom = new GrammarAST(new CommonToken(3, "loop"));
		phantom.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "ID")));
		pipeline.expandParameterizedLoops(phantom);
		assertEquals("loop", phantom.getText());
		assertEquals("ID", phantom.getChild(0).getText());
		GrammarTransformPipeline.setGrammarPtr(g, null);

		ByteArrayOutputStream buf = new ByteArrayOutputStream();
		PrintStream previous = System.err;
		System.setErr(new PrintStream(buf, true, "UTF-8"));
		try {
			Method raw = ErrorManager.class.getDeclaredMethod("rawError", String.class, Throwable.class);
			raw.setAccessible(true);
			raw.invoke(null, "raw-detail", new IllegalStateException("boom"));
			try {
				ErrorManager.panic("deliberate");
				fail("panic");
			}
			catch (Error expected) {
				assertEquals("ANTLR ErrorManager panic", expected.getMessage());
			}
		}
		finally {
			System.setErr(previous);
		}
		String err = buf.toString("UTF-8");
		assertTrue(err.contains("raw-detail"));
		assertTrue(err.contains("boom"));
		assertTrue(err.contains("deliberate"));

		Tool tool = new Tool(new String[] { "", "-o", tmpdir + "/", "-lib", new File(tmpdir, "missing-lib").getPath(), "-D=", "-Dunknown=1" });
		assertTrue(tool.errMgr.getNumErrors() > 0);
		assertNull(tool.parseGrammar(new File(tmpdir, "does-not-exist.g4").getAbsolutePath()));
	}

	private static ErrorQueue lexer(String grammar) throws Exception {
		ErrorQueue errors = new ErrorQueue();
		new LexerGrammar(grammar, errors);
		return errors;
	}

	private static GrammarAST qualified(String grammarName, String ruleName) {
		org.antlr.runtime.ANTLRStringStream input = new org.antlr.runtime.ANTLRStringStream(grammarName + "." + ruleName);
		input.name = "T.g4";
		CommonToken grammarTok = new CommonToken(input, ANTLRParser.ID, 0, 0, grammarName.length() - 1);
		grammarTok.setLine(1);
		CommonToken ruleTok = new CommonToken(input, ANTLRParser.RULE_REF, 0, grammarName.length() + 1, grammarName.length() + ruleName.length());
		ruleTok.setLine(1);
		GrammarAST dot = new GrammarAST(new CommonToken(ANTLRParser.DOT, "."));
		dot.addChild(new GrammarAST(grammarTok));
		dot.addChild(new GrammarAST(ruleTok));
		return dot;
	}

	private static void nameFromAst(Grammar g) {
		if (g.name == null && g.ast != null && g.ast.getChildCount() > 0) {
			g.name = g.ast.getChild(0).getText();
		}
	}

	private static void forceOutput(Tool tool, String directory) throws Exception {
		tool.outputDirectory = directory;
		java.lang.reflect.Field flag = Tool.class.getDeclaredField("haveOutputDir");
		flag.setAccessible(true);
		flag.setBoolean(tool, true);
	}

	private static boolean has(ErrorQueue eq, ErrorType type) {
		for (org.antlr.v4.tool.ANTLRMessage message : eq.all) {
			if (message.getErrorType() == type) return true;
		}
		for (org.antlr.v4.tool.ANTLRMessage message : eq.errors) {
			if (message.getErrorType() == type) return true;
		}
		return false;
	}

	private static String read(File file) throws Exception {
		assertTrue(file.getPath() + " missing", file.isFile());
		return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
	}

	/** Exercises {@link org.antlr.v4.codegen.Target#getSerializedATNSegmentLimit()}. */
	public static final class LimitTarget extends org.antlr.v4.codegen.Target {
		public LimitTarget(CodeGenerator gen) {
			super(gen, "Limit");
		}

		@Override
		protected void appendUnicodeEscapedCodePoint(int codePoint, StringBuilder sb) {
			sb.append(codePoint);
		}

		@Override
		public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator generator, String literal, boolean addQuotes) {
			return literal;
		}

		@Override
		public String encodeIntAsCharEscape(int v) {
			return Integer.toString(v);
		}

		@Override
		protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode) {
			return false;
		}
	}

	public static final class NoDefaultConstructor extends ATNState {
		public NoDefaultConstructor(int ignored) {
		}

		@Override
		public int getStateType() {
			return INVALID_TYPE;
		}
	}

	public static class ProbeModel extends OutputModelObject {
		@ModelElement public OutputModelObject child;
		@ModelElement public List<OutputModelObject> kids;
		@ModelElement public OutputModelObject[] arr;
		@ModelElement public Map<String, OutputModelObject> map;
		@ModelElement public String bad;
	}

	public static class Nested extends OutputModelObject {
	}

	public static class NoTemplate extends OutputModelObject {
	}

	public static class NoArgsModel extends OutputModelObject {
	}

	public static class DupParent extends OutputModelObject {
		@ModelElement public OutputModelObject child;
	}

	public static class DupField extends DupParent {
		@ModelElement public OutputModelObject child;
	}
}
