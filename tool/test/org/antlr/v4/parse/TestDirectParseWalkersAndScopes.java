/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.runtime.tree.Tree;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.model.ElementFrequenciesVisitor;
import org.antlr.v4.codegen.model.Sync;
import org.antlr.v4.codegen.model.dbg;
import org.antlr.v4.misc.CharSupport;
import org.antlr.v4.misc.FrequencySet;
import org.antlr.v4.misc.Graph;
import org.antlr.v4.misc.Utils;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.semantics.BasicSemanticChecks;
import org.antlr.v4.semantics.RuleCollector;
import org.antlr.v4.semantics.SemanticPipeline;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.AttributeDict;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.ErrorSeverity;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LabelType;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT;
import static org.junit.Assert.*;

/**
 * Consolidated tests for direct AST walkers ({@link DirectGrammarAstWalker},
 * {@link DirectGrammarBodyWalker}, {@link DirectBlockSetTransformer},
 * {@link DirectAltLabelExtractor}, {@link GrammarTreeVisitorSupport}),
 * {@link ScopeParser}, {@link TokenVocabParser}, {@link GrammarASTAdaptor},
 * {@link GrammarToken}, and parse-package helper types.
 */
public class TestDirectParseWalkersAndScopes {

	@org.junit.Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private static final CommonTokenStream EMPTY_STREAM = new CommonTokenStream();
	private static final DirectGrammarAstHandler NOOP = new DirectGrammarAstHandler() { };

	private static final class RecordingHandler extends DirectGrammarAstHandler {
		final List<String> log = new ArrayList<String>();
		@Override public void discoverGrammar(GrammarRootAST r, GrammarAST id) { log.add("grammar:" + id.getText()); }
		@Override public void grammarOption(GrammarAST id, GrammarAST v) { log.add("gopt:" + id.getText()); }
		@Override public void ruleOption(GrammarAST id, GrammarAST v) { log.add("ropt:" + id.getText()); }
		@Override public void blockOption(GrammarAST id, GrammarAST v) { log.add("bopt:" + id.getText()); }
		@Override public void importGrammar(GrammarAST l, GrammarAST id) { log.add("imp:" + (l != null ? l.getText() + "=" : "") + id.getText()); }
		@Override public void defineToken(GrammarAST id) { log.add("tok:" + id.getText()); }
		@Override public void defineChannel(GrammarAST id) { log.add("ch:" + id.getText()); }
		@Override public void globalNamedAction(GrammarAST sc, GrammarAST id,
			ActionAST a) { log.add("gact:" + (sc != null ? sc.getText() + "::" : "") + id.getText()); }
		@Override public void modeDef(GrammarAST m, GrammarAST id) { log.add("mode:" + id.getText()); }
		@Override public void ruleCatch(GrammarAST arg, ActionAST a) { log.add("catch"); }
		@Override public void finallyAction(ActionAST a) { log.add("finally"); }
		@Override public void ruleRef(GrammarAST ref, ActionAST arg) { log.add("rr:" + ref.getText()); }
		@Override public void tokenRef(TerminalAST ref) { log.add("tr:" + ref.getText()); }
		@Override public void stringRef(TerminalAST ref) { log.add("sr:" + ref.getText()); }
		@Override public void wildcardRef(GrammarAST ref) { log.add("wild"); }
		@Override public void actionInAlt(ActionAST a) { log.add("act"); }
		@Override public void sempredInAlt(PredAST p) { log.add("pred"); }
		@Override public void label(GrammarAST op, GrammarAST id, GrammarAST el) { log.add("lbl:" + id.getText()); }
		@Override public void elementOption(GrammarASTWithOptions t, GrammarAST id, GrammarAST v) { log.add("eopt:" + id.getText()); }
		@Override public void lexerCallCommand(int alt, GrammarAST id, GrammarAST arg) { log.add("lcall:" + id.getText()); }
		@Override public void lexerCommand(int alt, GrammarAST id) { log.add("lcmd:" + id.getText()); }
	}

	private static final class FixedAST extends GrammarAST {
		private final Tree[] fixed;
		FixedAST(int type, Tree... c) {
			super(new CommonToken(type, "SYN"));
			this.fixed = c;
		}
		@Override public int getChildCount() { return fixed.length; }
		@Override public Tree getChild(int i) { return fixed[i]; }
		@Override public void setChild(int i, Tree t) { fixed[i] = t; }
	}

	private static final class FixedAltAST extends AltAST {
		private final Tree[] fixed;
		FixedAltAST(int type, Tree... c) {
			super(new CommonToken(type, "ALT"));
			this.fixed = c;
		}
		@Override public int getChildCount() { return fixed.length; }
		@Override public Tree getChild(int i) { return fixed[i]; }
	}

	private static final class FixedBlockAST extends BlockAST {
		private final Tree[] fixed;
		FixedBlockAST(Tree... c) {
			super(ANTLRParser.BLOCK);
			this.fixed = c;
		}
		@Override public int getChildCount() { return fixed.length; }
		@Override public Tree getChild(int i) { return fixed[i]; }
	}

	private static final class FixedRootAST extends GrammarRootAST {
		private final Tree[] fixed;
		FixedRootAST(Tree... c) {
			super(new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), EMPTY_STREAM);
			this.fixed = c;
		}
		@Override public int getChildCount() { return fixed.length; }
		@Override public Tree getChild(int i) { return fixed[i]; }
	}

	private static GrammarAST node(int type, String text) { return new GrammarAST(new CommonToken(type, text)); }
	private static TerminalAST term(int type, String text) { return new TerminalAST(new CommonToken(type, text)); }
	private static ActionAST act(int type, String text) { return new ActionAST(new CommonToken(type, text)); }

	private static GrammarAST tree(int type, String text, GrammarAST... kids) {
		GrammarAST t = node(type, text);
		for (GrammarAST k : kids) t.addChild(k);
		return t;
	}

	private static BlockAST blockOf(GrammarAST... alts) {
		BlockAST b = new BlockAST(ANTLRParser.BLOCK);
		for (GrammarAST a : alts) b.addChild(a);
		return b;
	}

	private static AltAST altOf(GrammarAST... elems) {
		AltAST a = new AltAST(ANTLRParser.ALT);
		for (GrammarAST e : elems) a.addChild(e);
		return a;
	}

	private static GrammarRootAST rootOf(GrammarAST... kids) {
		GrammarRootAST r = new GrammarRootAST(new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), EMPTY_STREAM);
		r.addChild(node(ANTLRParser.ID, "G"));
		for (GrammarAST k : kids) r.addChild(k);
		return r;
	}

	private static RuleAST ruleOf(int idType, String name, GrammarAST... kids) {
		RuleAST r = new RuleAST(ANTLRParser.RULE);
		r.addChild(node(idType, name));
		for (GrammarAST k : kids) r.addChild(k);
		return r;
	}

	private static RuleAST parserRuleBody(GrammarAST... elems) {
		return ruleOf(ANTLRParser.RULE_REF, "r", blockOf(altOf(elems)));
	}

	private static RuleAST lexerRuleAlt(GrammarAST altNode) {
		return ruleOf(ANTLRParser.TOKEN_REF, "T", blockOf(altNode));
	}

	private static void expectBadGrammar(GrammarAST root) {
		try {
			DirectGrammarAstWalker.visitGrammar(root, NOOP);
			fail("Expected UnsupportedAstShape: " + root.toStringTree());
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape expected) { assertSame(DirectGrammarAstWalker.UnsupportedAstShape.INSTANCE, expected); }
	}

	private static void expectBadRule(GrammarAST rule) {
		try {
			DirectGrammarAstWalker.visitRule(rule, NOOP);
			fail("Expected UnsupportedAstShape: " + rule.toStringTree());
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape expected) { assertSame(DirectGrammarAstWalker.UnsupportedAstShape.INSTANCE, expected); }
	}

	private static void expectBadAlt(AltAST alt) {
		try {
			DirectGrammarAstWalker.visitOuterAlternative(alt, NOOP);
			fail("Expected UnsupportedAstShape: " + alt);
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape expected) { assertSame(DirectGrammarAstWalker.UnsupportedAstShape.INSTANCE, expected); }
	}

	@Test
	public void testDirectGrammarAstAndBodyWalkerValidShapesAndParity() throws Exception {
		Tool tool = ToolTestSupport.newQuietTool(null);
		String complex =
			"grammar ComplexDirect;\noptions { k = 1; s = 'x'; a = {y}; n = 2; }\nimport A, lbl = B;\ntokens { T1 }\n" +
			"@header { /* h */ }\n@parser::members { /* m */ }\n" +
			"p[int x] returns [int y] throws E1 locals [int z]\noptions { k = 1; }\n@init { z = x; }\n@after { y = z; }\n" +
			"  : <assoc=right> a=ID b+=NUM 's'<flag, k=v, s='q', a={1}, i=2> p[1]<k=v> A.ID A.'s' A.p . .<k=v>\n" +
			"  | 'a'..'z' ~('a' | 'b') ~(ID | NUM) #labeledAlt\n" +
			"  | (options { k = 1; } : ID | )? (ID)*? (ID)+ (ID)\n" +
			"  | { z++; } { true }?<fail='err'>\n  ;\ncatch [Exception e] { z = 0; }\nfinally { y = z; }\n" +
			"ID : x='a' y+=('b'|'c') (options { k = 1; } : 'd' | 'e')? ('f')* ('g')+? ('h') ~('x'|'y') . [a-z] '0'..'9' { } { true }? ;\n" +
			"NUM : '1' -> channel(2), skip ;\n";
		GrammarRootAST complexRoot = tool.parseGrammarFromString(complex);
		RecordingHandler h = new RecordingHandler();
		DirectGrammarAstWalker.visitGrammar(complexRoot, h);
		DirectGrammarAstWalker.visitGrammar(complexRoot, NOOP);
		String[] expectedEvents = {
			"grammar:ComplexDirect", "imp:A", "imp:lbl=B", "gact:header", "gact:parser::members",
			"catch", "finally", "wild", "lcall:channel", "lcmd:skip"
		};
		for (String ev : expectedEvents) {
			assertTrue(ev, h.log.contains(ev));
		}

		GrammarRootAST lexRoot = tool.parseGrammarFromString(
			"lexer grammar LexDirect; channels { CH1 } fragment F options { caseInsensitive = true; } : 'a' | ; M0 : 'b' -> mode(M1) ; mode M1; M1R : 'c' -> popMode ;");
		RecordingHandler lh = new RecordingHandler();
		DirectGrammarAstWalker.visitGrammar(lexRoot, lh);
		DirectGrammarAstWalker.visitGrammar(lexRoot, NOOP);
		assertTrue(lh.log.contains("ch:CH1") && lh.log.contains("mode:M1") && lh.log.contains("ropt:caseInsensitive"));

		// Synthetic valid shapes: all 4 rule modifiers, NOT(BLOCK with AT/ACTION), 4-form SET, DOT(TOKEN_REF/STRING_LITERAL/RULE_REF), lexer SET + RULE_REF
		GrammarAST allMods = tree(ANTLRParser.RULEMODIFIERS, "RM",
			node(ANTLRParser.PUBLIC, "public"), node(ANTLRParser.PRIVATE, "private"),
			node(ANTLRParser.PROTECTED, "protected"), node(ANTLRParser.FRAGMENT, "fragment"));
		BlockAST innerBlk = blockOf(tree(ANTLRParser.AT, "@", node(ANTLRParser.ID, "init"), act(ANTLRParser.ACTION, "{}")),
			act(ANTLRParser.ACTION, "{}"), altOf(term(ANTLRParser.STRING_LITERAL, "'z'")));
		GrammarAST richSet = tree(ANTLRParser.SET, "SET", term(ANTLRParser.STRING_LITERAL, "'a'"), term(ANTLRParser.TOKEN_REF, "ID"),
			tree(ANTLRParser.RANGE, "..", term(ANTLRParser.STRING_LITERAL, "'a'"), term(ANTLRParser.STRING_LITERAL, "'z'")),
			node(ANTLRParser.LEXER_CHAR_SET, "[0-9]"));
		RuleAST customRule = ruleOf(ANTLRParser.RULE_REF, "custom", allMods, blockOf(altOf(
			tree(ANTLRParser.NOT, "~", innerBlk), richSet,
			tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "Imp"), term(ANTLRParser.TOKEN_REF, "ID")),
			tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "Imp"), term(ANTLRParser.STRING_LITERAL, "'lit'")),
			tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "Imp"), new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "otherRule"))))));
		RecordingHandler ch = new RecordingHandler();
		DirectGrammarAstWalker.visitRule(customRule, ch);
		assertTrue(ch.log.contains("sr:'z'") && ch.log.contains("tr:ID") && ch.log.contains("sr:'lit'") && ch.log.contains("rr:otherRule"));

		AltAST lexAlt = altOf(tree(ANTLRParser.SET, "SET", term(ANTLRParser.STRING_LITERAL, "'a'")), new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "badRef")));
		RecordingHandler lch = new RecordingHandler();
		DirectGrammarAstWalker.visitGrammar(rootOf(tree(ANTLRParser.RULES, "RULES", lexerRuleAlt(lexAlt))), lch);
		assertTrue(lch.log.contains("sr:'a'") && lch.log.contains("rr:badRef"));

		// Semantic pipeline direct vs legacy parity across 19 diagnostic grammars
		String[] errGrammars = {
			"grammar E1; tokens { lower } s : 'a' ;", "grammar E2; channels { CH } s : 'a' ;",
			"parser grammar E3; channels { CH } s : 'a' ;", "lexer grammar E4; A : 'a' ; mode EMPTY; fragment F : 'f' ;",
			"grammar E5; s : 'a' ; mode BAD; X : 'x' ;", "lexer grammar E6; fragment F : 'a' {int x=1;} ;",
			"lexer grammar E7; A : ('a' -> skip) | 'b' ;", "grammar E8; s : x=('a' 'b') ;",
			"lexer grammar E9; A : x='a' ;", "grammar E10; s : '' ;",
			"grammar E11; options { bogusOpt = true; } s : 'a' ;", "grammar E12; s : 'a' # L1 | 'b' ;",
			"grammar E13; s : 'a' # other ; other : 'b' ;", "grammar E14; s : 'a' # Dup ; t : 'b' # Dup ;",
			"grammar E15; s : a=ID<assoc=right> ; ID : [a-z]+ ;", "grammar E16; s : missingRule ;",
			"lexer grammar E17; A : badLower ;", "lexer grammar E18; options { caseInsensitive = true; } A options { caseInsensitive = true; } : 'a' ;",
			"grammar E19; s options { baseContext = nonexistent; } : 'a' ;"
		};
		for (String text : errGrammars) {
			ErrorQueue directEq = new ErrorQueue();
			Tool dt = ToolTestSupport.newQuietTool(directEq);
			Grammar dg = dt.createGrammar(dt.parseGrammarFromString(text));
			dt.process(dg, false);

			ErrorQueue legacyEq = new ErrorQueue();
			Tool lt = ToolTestSupport.newQuietTool(legacyEq);
			GrammarRootAST last = lt.parseGrammarFromString(text);
			Grammar lg = lt.createGrammar(last);
			RuleCollector rc = new RuleCollector(lg);
			rc.process(last);
			new BasicSemanticChecks(lg, rc).process();
			assertFalse("Expected diagnostic on: " + text, directEq.errors.isEmpty() && directEq.warnings.isEmpty());
			List<ErrorType> dtTypes = msgTypes(directEq);
			for (ErrorType t : msgTypes(legacyEq)) {
				assertTrue("Missing " + t + " on: " + text, dtTypes.contains(t));
			}
		}

		// DirectElementFrequencies vs ElementFrequenciesVisitor + full features + SemanticPipeline.checkTransformedRule
		Grammar fg = new Grammar(
			"grammar FreqParity;\ns : ID (',' ID)* (';' | '.')? ('+' INT | '-' INT)+ EOF | ('a'|'b'|'c') x=sub y+=sub* | sub sub | ;\n" +
			"sub : ID | INT ;\nID : [a-z]+ ;\nINT : [0-9]+ ;\n", SILENT);
		assertEquals(0, fg.tool.getNumErrors());
		assertNotNull(new CodeGenerator(fg).generateParser().render());
		Method computeDirect = Class.forName("org.antlr.v4.codegen.model.DirectElementFrequencies").getDeclaredMethod("computeForAlt", Grammar.class, AltAST.class);
		computeDirect.setAccessible(true);
		Method getMin = ElementFrequenciesVisitor.class.getDeclaredMethod("getMinFrequencies");
		Method peekMax = ElementFrequenciesVisitor.class.getDeclaredMethod("peekFrequencies");
		getMin.setAccessible(true);
		peekMax.setAccessible(true);
		Rule sRule = fg.getRule("s");
		for (int i = 1; i <= sRule.numberOfAlts; i++) {
			AltAST alt = sRule.alt[i].ast;
			@SuppressWarnings("unchecked")
			Tuple2<FrequencySet<String>, FrequencySet<String>> direct = (Tuple2<FrequencySet<String>, FrequencySet<String>>) computeDirect.invoke(null, fg, alt);
			ElementFrequenciesVisitor legacy = new ElementFrequenciesVisitor(fg, new CommonTreeNodeStream(new GrammarASTAdaptor(), alt));
			legacy.outerAlternative();
			assertEquals(getMin.invoke(legacy), direct.getItem1());
			assertEquals(peekMax.invoke(legacy), direct.getItem2());
		}

		Grammar fullG = new Grammar(
			"grammar FullFeatures;\noptions { superClass = org.antlr.v4.runtime.Parser; }\ntokens { EXTRA }\n@header {}\n@members { int f; }\n" +
			"start[int a] returns [int r] locals [int loc] @init { $loc = a; } @after { $r = $loc; } : e EOF ;\n" +
			"catch[RuntimeException ex] { throw ex; }\nfinally { f++; }\n" +
			"e : e ('*'|'/') e # MulDiv | e ('+'|'-') e # AddSub | '(' e ')' # Parens | ~(';'|',') # NotSet | ID # Id ;\n" +
			"ID : [a-zA-Z_][a-zA-Z0-9_]* ;\nWS : [ \\t\\r\\n]+ -> channel(HIDDEN) ;\n", SILENT);
		assertEquals(0, fullG.tool.getNumErrors());
		assertNotNull(new CodeGenerator(fullG).generateParser().render());
		assertNotNull(new CodeGenerator(fullG.getImplicitLexer()).generateLexer().render());
		SemanticPipeline.checkTransformedRule(fullG, fullG.getRule("e").ast);
		assertEquals(0, fullG.tool.getNumErrors());
	}

	private static List<ErrorType> msgTypes(ErrorQueue eq) {
		List<ErrorType> out = new ArrayList<ErrorType>();
		for (ANTLRMessage m : eq.errors) out.add(m.getErrorType());
		for (ANTLRMessage m : eq.warnings) out.add(m.getErrorType());
		return out;
	}

	@Test
	public void testDirectGrammarAstAndBodyWalkerAllUnsupportedGuardsAndVisitorSupport() throws Exception {
		// walkOptionsSpec invalid shapes
		GrammarAST[] badOpts = {
			node(ANTLRParser.ID, "x"),
			new FixedAST(ANTLRParser.OPTIONS, (Tree) null),
			tree(ANTLRParser.OPTIONS, "O", node(ANTLRParser.ID, "notAssign")),
			tree(ANTLRParser.OPTIONS, "O", tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "onlyOne"))),
			tree(ANTLRParser.OPTIONS, "O", new FixedAST(ANTLRParser.ASSIGN, null, node(ANTLRParser.ID, "v"))),
			tree(ANTLRParser.OPTIONS, "O", tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.INT, "1"), node(ANTLRParser.ID, "v"))),
			tree(ANTLRParser.OPTIONS, "O", new FixedAST(ANTLRParser.ASSIGN, node(ANTLRParser.ID, "k"), null)),
			tree(ANTLRParser.OPTIONS, "O", tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k"), node(ANTLRParser.COLON, ":")))
		};
		for (GrammarAST bo : badOpts) {
			try {
				DirectGrammarAstWalker.walkOptionsSpec(NOOP, bo, DirectGrammarAstWalker.SCOPE_GRAMMAR);
				fail();
			}
			catch (DirectGrammarAstWalker.UnsupportedAstShape expected) { }
		}

		// grammarSpec / import / tokens / channels / globalAction / rules / mode guards
		GrammarAST idWithKid = tree(ANTLRParser.ID, "A", node(ANTLRParser.ID, "extra"));
		GrammarAST[] badGrammars = {
			node(ANTLRParser.GRAMMAR, "G"),
			new GrammarRootAST(new CommonToken(ANTLRParser.ID, "ID"), EMPTY_STREAM),
			rootOf(),
			new FixedRootAST((Tree) null, node(ANTLRParser.RULES, "R")),
			new FixedRootAST(node(ANTLRParser.INT, "1"), node(ANTLRParser.RULES, "R")),
			new FixedRootAST(node(ANTLRParser.ID, "G"), node(ANTLRParser.RULES, "R"), null),
			rootOf(node(ANTLRParser.OPTIONS, "O")),
			rootOf(node(ANTLRParser.ID, "notRules")),
			rootOf(node(ANTLRParser.RULES, "R"), node(ANTLRParser.ID, "notMode")),
			// IMPORT
			rootOf(node(ANTLRParser.IMPORT, "I"), node(ANTLRParser.RULES, "R")),
			rootOf(new FixedAST(ANTLRParser.IMPORT, (Tree) null), node(ANTLRParser.RULES, "R")),
			rootOf(tree(ANTLRParser.IMPORT, "I", tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "a"))), node(ANTLRParser.RULES, "R")),
			rootOf(tree(ANTLRParser.IMPORT, "I", tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.INT, "1"), node(ANTLRParser.ID, "B"))), node(ANTLRParser.RULES, "R")),
			rootOf(tree(ANTLRParser.IMPORT, "I", new FixedAST(ANTLRParser.ASSIGN, null, node(ANTLRParser.ID, "B"))), node(ANTLRParser.RULES, "R")),
			rootOf(tree(ANTLRParser.IMPORT, "I", new FixedAST(ANTLRParser.ASSIGN, node(ANTLRParser.ID, "A"), null)), node(ANTLRParser.RULES, "R")),
			rootOf(tree(ANTLRParser.IMPORT, "I", tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "A"), node(ANTLRParser.INT, "2"))), node(ANTLRParser.RULES, "R")),
			rootOf(tree(ANTLRParser.IMPORT, "I", idWithKid.dupTree()), node(ANTLRParser.RULES, "R")),
			rootOf(tree(ANTLRParser.IMPORT, "I", node(ANTLRParser.INT, "9")), node(ANTLRParser.RULES, "R")),
			// TOKENS_SPEC & CHANNELS
			rootOf(node(ANTLRParser.TOKENS_SPEC, "T"), node(ANTLRParser.RULES, "R")),
			rootOf(new FixedAST(ANTLRParser.TOKENS_SPEC, (Tree) null), node(ANTLRParser.RULES, "R")),
			rootOf(tree(ANTLRParser.TOKENS_SPEC, "T", node(ANTLRParser.INT, "1")), node(ANTLRParser.RULES, "R")),
			rootOf(tree(ANTLRParser.TOKENS_SPEC, "T", idWithKid.dupTree()), node(ANTLRParser.RULES, "R")),
			rootOf(new FixedAST(ANTLRParser.CHANNELS, (Tree) null), node(ANTLRParser.RULES, "R")),
			rootOf(tree(ANTLRParser.CHANNELS, "C", node(ANTLRParser.INT, "1")), node(ANTLRParser.RULES, "R")),
			rootOf(tree(ANTLRParser.CHANNELS, "C", idWithKid.dupTree()), node(ANTLRParser.RULES, "R")),
			// globalAction
			rootOf(tree(ANTLRParser.AT, "@", node(ANTLRParser.ID, "m")), node(ANTLRParser.RULES, "R")),
			rootOf(tree(ANTLRParser.AT, "@", node(ANTLRParser.INT, "1"), act(ANTLRParser.ACTION, "{}")), node(ANTLRParser.RULES, "R")),
			rootOf(tree(ANTLRParser.AT, "@", node(ANTLRParser.ID, "m"), node(ANTLRParser.ACTION, "{}")), node(ANTLRParser.RULES, "R")),
			rootOf(new FixedAST(ANTLRParser.AT, null, act(ANTLRParser.ACTION, "{}")), node(ANTLRParser.RULES, "R")),
			rootOf(new FixedAST(ANTLRParser.AT, null, node(ANTLRParser.ID, "m"), act(ANTLRParser.ACTION, "{}")), node(ANTLRParser.RULES, "R")),
			rootOf(new FixedAST(ANTLRParser.AT, node(ANTLRParser.ID, "s"), null, act(ANTLRParser.ACTION, "{}")), node(ANTLRParser.RULES, "R")),
			rootOf(tree(ANTLRParser.AT, "@", node(ANTLRParser.INT, "1"), node(ANTLRParser.ID, "m"), act(ANTLRParser.ACTION, "{}")), node(ANTLRParser.RULES, "R")),
			rootOf(tree(ANTLRParser.AT, "@", node(ANTLRParser.ID, "s"), node(ANTLRParser.INT, "1"), act(ANTLRParser.ACTION, "{}")), node(ANTLRParser.RULES, "R")),
			rootOf(tree(ANTLRParser.AT, "@", node(ANTLRParser.ID, "s"), node(ANTLRParser.ID, "m"), node(ANTLRParser.ACTION, "{}")), node(ANTLRParser.RULES, "R")),
			// RULES & MODE & lexerRule
			rootOf(new FixedAST(ANTLRParser.RULES, (Tree) null)),
			rootOf(tree(ANTLRParser.RULES, "R", node(ANTLRParser.ID, "notRule"))),
			rootOf(tree(ANTLRParser.RULES, "R", ruleOf(ANTLRParser.RULE_REF, "r"))),
			rootOf(tree(ANTLRParser.RULES, "R", ruleOf(ANTLRParser.INT, "1", blockOf()))),
			rootOf(tree(ANTLRParser.RULES, "R", tree(ANTLRParser.RULE, "R", node(ANTLRParser.TOKEN_REF, "A"), blockOf()))),
			rootOf(tree(ANTLRParser.RULES, "R", ruleOf(ANTLRParser.TOKEN_REF, "A"))),
			rootOf(node(ANTLRParser.RULES, "R"), node(ANTLRParser.MODE, "M")),
			rootOf(node(ANTLRParser.RULES, "R"), tree(ANTLRParser.MODE, "M", node(ANTLRParser.INT, "1"))),
			rootOf(node(ANTLRParser.RULES, "R"),
				tree(ANTLRParser.MODE, "M", node(ANTLRParser.ID, "M"), tree(ANTLRParser.RULE, "R", node(ANTLRParser.TOKEN_REF, "T"), blockOf()))),
			rootOf(node(ANTLRParser.RULES, "R"), tree(ANTLRParser.MODE, "M", node(ANTLRParser.ID, "M"), ruleOf(ANTLRParser.RULE_REF, "notTok", blockOf()))),
			rootOf(node(ANTLRParser.RULES, "R"),
				tree(ANTLRParser.MODE, "M", node(ANTLRParser.ID, "M"),
					ruleOf(ANTLRParser.TOKEN_REF, "T", tree(ANTLRParser.RULEMODIFIERS, "RM", node(ANTLRParser.PUBLIC, "public")), blockOf()))),
			rootOf(node(ANTLRParser.RULES, "R"),
				tree(ANTLRParser.MODE, "M", node(ANTLRParser.ID, "M"), ruleOf(ANTLRParser.TOKEN_REF, "T", node(ANTLRParser.ID, "notBlk")))),
			// Lexer body guards
			rootOf(tree(ANTLRParser.RULES, "R", ruleOf(ANTLRParser.TOKEN_REF, "T", blockOf()))),
			rootOf(tree(ANTLRParser.RULES, "R", ruleOf(ANTLRParser.TOKEN_REF, "T", blockOf(node(ANTLRParser.ALT, "A"))))),
			rootOf(tree(ANTLRParser.RULES, "R", lexerRuleAlt(new FixedAltAST(ANTLRParser.LEXER_ALT_ACTION, altOf())))),
			rootOf(tree(ANTLRParser.RULES, "R", lexerRuleAlt(new AltAST(ANTLRParser.ID)))),
			rootOf(tree(ANTLRParser.RULES, "R", lexerRuleAlt(altOf()))),
			rootOf(tree(ANTLRParser.RULES, "R", lexerRuleAlt(new FixedAltAST(ANTLRParser.LEXER_ALT_ACTION, altOf(term(ANTLRParser.STRING_LITERAL, "'a'")), null)))),
			rootOf(tree(ANTLRParser.RULES, "R", lexerRuleAlt(
				new FixedAltAST(ANTLRParser.LEXER_ALT_ACTION, altOf(term(ANTLRParser.STRING_LITERAL, "'a'")),
					tree(ANTLRParser.LEXER_ACTION_CALL, "C", node(ANTLRParser.ID, "ch"), node(ANTLRParser.COLON, ":")))))),
			rootOf(tree(ANTLRParser.RULES, "R", lexerRuleAlt(
				new FixedAltAST(ANTLRParser.LEXER_ALT_ACTION, altOf(term(ANTLRParser.STRING_LITERAL, "'a'")), node(ANTLRParser.INT, "9"))))),
			rootOf(tree(ANTLRParser.RULES, "R", lexerRuleAlt(new FixedAltAST(ANTLRParser.ALT, (Tree) null)))),
			rootOf(tree(ANTLRParser.RULES, "R", lexerRuleAlt(altOf(tree(ANTLRParser.OPTIONAL, "?", node(ANTLRParser.ID, "x")))))),
			rootOf(tree(ANTLRParser.RULES, "R", lexerRuleAlt(new FixedAltAST(ANTLRParser.LEXER_ALT_ACTION, (Tree) null, node(ANTLRParser.ID, "skip"))))),
			rootOf(tree(ANTLRParser.RULES, "R", lexerRuleAlt(new FixedAltAST(ANTLRParser.LEXER_ALT_ACTION, altOf(), node(ANTLRParser.ID, "skip"))))),
		};
		for (GrammarAST bg : badGrammars) expectBadGrammar(bg);
		for (GrammarAST badLexEl : new GrammarAST[] {
			node(ANTLRParser.ASSIGN, "="), tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.INT, "1"), term(ANTLRParser.STRING_LITERAL, "'a'")),
			node(ANTLRParser.ACTION, "{}"), node(ANTLRParser.SEMPRED, "{p}?"), node(ANTLRParser.OPTIONAL, "?"),
			new FixedAST(ANTLRParser.OPTIONAL, (Tree) null), blockOf(), node(ANTLRParser.NOT, "~"), node(ANTLRParser.INT, "1")
		}) {
			expectBadGrammar(rootOf(tree(ANTLRParser.RULES, "R", lexerRuleAlt(altOf(badLexEl)))));
		}
		for (GrammarAST badCmd : new GrammarAST[] {
			tree(ANTLRParser.LEXER_ACTION_CALL, "C", node(ANTLRParser.ID, "mode")),
			new FixedAST(ANTLRParser.LEXER_ACTION_CALL, null, node(ANTLRParser.ID, "M")),
			new FixedAST(ANTLRParser.LEXER_ACTION_CALL, node(ANTLRParser.ID, "mode"), null),
			tree(ANTLRParser.LEXER_ACTION_CALL, "C", node(ANTLRParser.INT, "1"), node(ANTLRParser.ID, "M")),
			tree(ANTLRParser.ID, "skip", node(ANTLRParser.ID, "extra"))
		}) {
			expectBadGrammar(rootOf(tree(ANTLRParser.RULES, "R",
				lexerRuleAlt(new FixedAltAST(ANTLRParser.LEXER_ALT_ACTION, altOf(term(ANTLRParser.STRING_LITERAL, "'a'")), badCmd)))));
		}

		// Parser & lexer rule() + outerAlternative() + parser body guards
		BlockAST okBlk = blockOf(altOf(term(ANTLRParser.STRING_LITERAL, "'a'")));
		GrammarAST[] badRules = {
			node(ANTLRParser.RULE, "R"), new RuleAST(ANTLRParser.ID), ruleOf(ANTLRParser.RULE_REF, "r"),
			ruleOf(ANTLRParser.TOKEN_REF, "T", blockOf()),
			ruleOf(ANTLRParser.TOKEN_REF, "A", tree(ANTLRParser.RULEMODIFIERS, "RM", node(ANTLRParser.FRAGMENT, "fragment"))),
			ruleOf(ANTLRParser.TOKEN_REF, "A", tree(ANTLRParser.RULEMODIFIERS, "RM", node(ANTLRParser.FRAGMENT, "f"), node(ANTLRParser.FRAGMENT, "f")), blockOf()),
			ruleOf(ANTLRParser.TOKEN_REF, "A", node(ANTLRParser.OPTIONS, "O")),
			ruleOf(ANTLRParser.TOKEN_REF, "A", blockOf(), node(ANTLRParser.ID, "extra")),
			ruleOf(ANTLRParser.RULE_REF, "r", tree(ANTLRParser.RULEMODIFIERS, "RM", node(ANTLRParser.PUBLIC, "p"))),
			ruleOf(ANTLRParser.RULE_REF, "r", act(ANTLRParser.ARG_ACTION, "int a")),
			ruleOf(ANTLRParser.RULE_REF, "r", tree(ANTLRParser.RETURNS, "R", act(ANTLRParser.ARG_ACTION, "int x"))),
			ruleOf(ANTLRParser.RULE_REF, "r", tree(ANTLRParser.THROWS, "T", node(ANTLRParser.ID, "Ex"))),
			ruleOf(ANTLRParser.RULE_REF, "r", tree(ANTLRParser.LOCALS, "L", act(ANTLRParser.ARG_ACTION, "int y"))),
			ruleOf(ANTLRParser.RULE_REF, "r", node(ANTLRParser.RULEMODIFIERS, "RM"), blockOf()),
			ruleOf(ANTLRParser.RULE_REF, "r", tree(ANTLRParser.RULEMODIFIERS, "RM", node(ANTLRParser.INT, "1")), blockOf()),
			ruleOf(ANTLRParser.RULE_REF, "r", node(ANTLRParser.ARG_ACTION, "[x]"), blockOf()),
			ruleOf(ANTLRParser.RULE_REF, "r", node(ANTLRParser.RETURNS, "R"), blockOf()),
			ruleOf(ANTLRParser.RULE_REF, "r", tree(ANTLRParser.RETURNS, "R", node(ANTLRParser.ARG_ACTION, "[x]")), blockOf()),
			ruleOf(ANTLRParser.RULE_REF, "r", node(ANTLRParser.THROWS, "T"), blockOf()),
			ruleOf(ANTLRParser.RULE_REF, "r", tree(ANTLRParser.LOCALS, "L", node(ANTLRParser.ARG_ACTION, "[x]")), blockOf()),
			ruleOf(ANTLRParser.RULE_REF, "r", tree(ANTLRParser.LOCALS, "L", act(ANTLRParser.ARG_ACTION, "a"), act(ANTLRParser.ARG_ACTION, "b")), okBlk.dupTree()),
			ruleOf(ANTLRParser.RULE_REF, "r", tree(ANTLRParser.AT, "@", node(ANTLRParser.ID, "init")), okBlk.dupTree()),
			ruleOf(ANTLRParser.RULE_REF, "r", tree(ANTLRParser.AT, "@", node(ANTLRParser.INT, "1"), act(ANTLRParser.ACTION, "{}")), okBlk.dupTree()),
			ruleOf(ANTLRParser.RULE_REF, "r", tree(ANTLRParser.AT, "@", node(ANTLRParser.ID, "init"), node(ANTLRParser.INT, "1")), blockOf()),
			ruleOf(ANTLRParser.RULE_REF, "r", node(ANTLRParser.OPTIONS, "O")),
			ruleOf(ANTLRParser.RULE_REF, "r", okBlk.dupTree(), tree(ANTLRParser.CATCH, "C", act(ANTLRParser.ARG_ACTION, "e"))),
			ruleOf(ANTLRParser.RULE_REF, "r", okBlk.dupTree(), tree(ANTLRParser.CATCH, "C", node(ANTLRParser.ID, "x"), act(ANTLRParser.ACTION, "{}"))),
			ruleOf(ANTLRParser.RULE_REF, "r", okBlk.dupTree(), tree(ANTLRParser.CATCH, "C", node(ANTLRParser.ARG_ACTION, "[e]"), node(ANTLRParser.ACTION, "{}"))),
			ruleOf(ANTLRParser.RULE_REF, "r", okBlk.dupTree(), tree(ANTLRParser.FINALLY, "F", node(ANTLRParser.ACTION, "{}"))),
			ruleOf(ANTLRParser.RULE_REF, "r", okBlk.dupTree(), tree(ANTLRParser.FINALLY, "F", act(ANTLRParser.ACTION, "{}"), act(ANTLRParser.ACTION, "{}"))),
			ruleOf(ANTLRParser.RULE_REF, "r", okBlk.dupTree(), node(ANTLRParser.ID, "junk")),
			ruleOf(ANTLRParser.RULE_REF, "r", blockOf()),
			ruleOf(ANTLRParser.RULE_REF, "r", blockOf(node(ANTLRParser.ALT, "A"))),
		};
		for (GrammarAST br : badRules) expectBadRule(br);
		expectBadAlt(null);
		expectBadAlt(new AltAST(ANTLRParser.ID));
		expectBadAlt(altOf());
		expectBadAlt(new FixedAltAST(ANTLRParser.ALT, term(ANTLRParser.TOKEN_REF, "ID"), null));

		RuleRefAST rrBadArg = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r"));
		rrBadArg.addChild(node(ANTLRParser.ARG_ACTION, "[x]"));
		RuleRefAST rrExtra = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r"));
		rrExtra.addChild(node(ANTLRParser.INT, "1"));
		TerminalAST tokBadKid = term(ANTLRParser.TOKEN_REF, "ID");
		tokBadKid.addChild(node(ANTLRParser.INT, "1"));
		TerminalAST tokBadOpt = term(ANTLRParser.TOKEN_REF, "ID");
		tokBadOpt.addChild(node(ANTLRParser.ID, "notEo"));
		TerminalAST tokNullOpt = term(ANTLRParser.TOKEN_REF, "ID");
		tokNullOpt.addChild(new FixedAST(ANTLRParser.ELEMENT_OPTIONS, (Tree) null));
		TerminalAST tokEoIdKid = term(ANTLRParser.TOKEN_REF, "ID");
		tokEoIdKid.addChild(tree(ANTLRParser.ELEMENT_OPTIONS, "E", idWithKid.dupTree()));
		TerminalAST tokEoA1 = term(ANTLRParser.TOKEN_REF, "ID");
		tokEoA1.addChild(tree(ANTLRParser.ELEMENT_OPTIONS, "E", tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k"))));
		TerminalAST tokEoNullId = term(ANTLRParser.TOKEN_REF, "ID");
		tokEoNullId.addChild(tree(ANTLRParser.ELEMENT_OPTIONS, "E", new FixedAST(ANTLRParser.ASSIGN, null, node(ANTLRParser.ID, "v"))));
		TerminalAST tokEoNullVal = term(ANTLRParser.TOKEN_REF, "ID");
		tokEoNullVal.addChild(tree(ANTLRParser.ELEMENT_OPTIONS, "E", new FixedAST(ANTLRParser.ASSIGN, node(ANTLRParser.ID, "k"), null)));
		TerminalAST tokEoNonId = term(ANTLRParser.TOKEN_REF, "ID");
		tokEoNonId.addChild(tree(ANTLRParser.ELEMENT_OPTIONS, "E", tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.INT, "1"), node(ANTLRParser.ID, "v"))));
		TerminalAST tokEoBadVal = term(ANTLRParser.TOKEN_REF, "ID");
		tokEoBadVal.addChild(tree(ANTLRParser.ELEMENT_OPTIONS, "E", tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k"), node(ANTLRParser.COLON, ":"))));
		TerminalAST tokEoBadKind = term(ANTLRParser.TOKEN_REF, "ID");
		tokEoBadKind.addChild(tree(ANTLRParser.ELEMENT_OPTIONS, "E", node(ANTLRParser.INT, "1")));

		GrammarAST[] badParserElems = {
			node(ANTLRParser.ASSIGN, "="), tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.INT, "1"), term(ANTLRParser.TOKEN_REF, "ID")),
			node(ANTLRParser.ACTION, "{}"), node(ANTLRParser.SEMPRED, "{p}?"), node(ANTLRParser.NOT, "~"),
			tree(ANTLRParser.NOT, "~", node(ANTLRParser.ID, "x")), tree(ANTLRParser.NOT, "~", node(ANTLRParser.SET, "S")),
			node(ANTLRParser.OPTIONAL, "?"), new FixedAST(ANTLRParser.OPTIONAL, (Tree) null),
			tree(ANTLRParser.OPTIONAL, "?", node(ANTLRParser.ID, "x")), node(ANTLRParser.INT, "1"),
			tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "A")), tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "A"), node(ANTLRParser.INT, "1")),
			tree(ANTLRParser.DOT, ".", node(ANTLRParser.INT, "1"), term(ANTLRParser.TOKEN_REF, "ID")),
			node(ANTLRParser.SET, "S"), new FixedAST(ANTLRParser.SET, (Tree) null), tree(ANTLRParser.SET, "S", node(ANTLRParser.INT, "1")),
			tree(ANTLRParser.SET, "S", node(ANTLRParser.STRING_LITERAL, "'a'")), tree(ANTLRParser.SET, "S", node(ANTLRParser.TOKEN_REF, "ID")),
			blockOf(), blockOf(node(ANTLRParser.ALT, "A")), rrBadArg, rrExtra,
			node(ANTLRParser.TOKEN_REF, "ID"), tokBadKid, tokBadOpt, tree(ANTLRParser.WILDCARD, ".", node(ANTLRParser.ELEMENT_OPTIONS, "E")),
			tokNullOpt, tokEoIdKid, tokEoA1, tokEoNullId, tokEoNullVal, tokEoNonId, tokEoBadVal, tokEoBadKind,
			tree(ANTLRParser.RANGE, "..", term(ANTLRParser.STRING_LITERAL, "'a'")),
			tree(ANTLRParser.RANGE, "..", node(ANTLRParser.STRING_LITERAL, "'a'"), term(ANTLRParser.STRING_LITERAL, "'z'")),
			tree(ANTLRParser.RANGE, "..", term(ANTLRParser.STRING_LITERAL, "'a'"), node(ANTLRParser.STRING_LITERAL, "'z'")),
			tree(ANTLRParser.RANGE, "..", term(ANTLRParser.TOKEN_REF, "A"), term(ANTLRParser.STRING_LITERAL, "'z'")),
			tree(ANTLRParser.RANGE, "..", term(ANTLRParser.STRING_LITERAL, "'a'"), term(ANTLRParser.TOKEN_REF, "Z"))
		};
		for (GrammarAST el : badParserElems) expectBadRule(parserRuleBody(el));

		// GrammarTreeVisitorSupport InvocationTargetException unwrapping (with & without ErrorManager)
		ErrorQueue eq = new ErrorQueue();
		final Tool tool = ToolTestSupport.newQuietTool(eq);
		GrammarRootAST valid = tool.parseGrammarFromString("grammar T; r : 'a';");
		GrammarTreeVisitorSupport.visit(new GrammarTreeVisitor() {
			@Override public ErrorManager getErrorManager() { return tool.errMgr; }
			@Override public void discoverGrammar(GrammarRootAST r, GrammarAST id) { throw new IllegalStateException("boom"); }
		}, valid, "grammarSpec");
		assertEquals(1, eq.errors.size());

		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			GrammarTreeVisitorSupport.visit(new GrammarTreeVisitor() {
				@Override public void discoverGrammar(GrammarRootAST r, GrammarAST id) { throw new IllegalStateException("boom2"); }
			}, valid, "grammarSpec");
			assertTrue(std.err().contains("boom2"));
		}
	}

	private static void dbsTransform(Grammar g, GrammarAST root) throws Exception {
		Method m = Class.forName("org.antlr.v4.tool.DirectBlockSetTransformer")
			.getDeclaredMethod("transform", Grammar.class, GrammarAST.class);
		m.setAccessible(true);
		m.invoke(null, g, root);
	}

	@SuppressWarnings("unchecked")
	private static <T> T daleCall(String name, Class<?>[] types, Object... args) throws Exception {
		Method m = Class.forName("org.antlr.v4.tool.DirectAltLabelExtractor").getDeclaredMethod(name, types);
		m.setAccessible(true);
		return (T) m.invoke(null, args);
	}

	@Test
	public void testDirectBlockSetTransformerAndDirectAltLabelExtractor() throws Exception {
		Tool tool = ToolTestSupport.newQuietTool(null);
		GrammarRootAST parsed = tool.parseGrammarFromString("grammar Dbs; r : 'a' | 'b'; ID : 'x';");
		Grammar g = new Grammar(tool, parsed);

		dbsTransform(g, null);
		GrammarAST nullKid = new FixedAST(ANTLRParser.RULES, (Tree) null);
		dbsTransform(g, nullKid);
		assertNull(nullKid.getChild(0));

		// Guarded no-op transforms on malformed rules/blocks/alts/elements
		GrammarAST[] unchanged = {
			new FixedAST(ANTLRParser.RULE, null, blockOf()),
			ruleOf(ANTLRParser.RULE_REF, "r"),
			ruleOf(ANTLRParser.INT, "1", blockOf(altOf(term(ANTLRParser.STRING_LITERAL, "'a'")), altOf(term(ANTLRParser.STRING_LITERAL, "'b'")))),
			ruleOf(ANTLRParser.RULE_REF, "r", blockOf(altOf(node(ANTLRParser.OPTIONAL, "?"), tree(ANTLRParser.OPTIONAL, "?", node(ANTLRParser.ID, "x"))))),
			ruleOf(ANTLRParser.RULE_REF, "r", new FixedBlockAST(altOf(term(ANTLRParser.STRING_LITERAL, "'a'")), null)),
			ruleOf(ANTLRParser.RULE_REF, "r", blockOf(altOf(term(ANTLRParser.STRING_LITERAL, "'a'")), node(ANTLRParser.ID, "notAlt"))),
			ruleOf(ANTLRParser.RULE_REF, "r", blockOf(new FixedAST(ANTLRParser.ALT, (Tree) null), altOf(term(ANTLRParser.STRING_LITERAL, "'a'")))),
			ruleOf(ANTLRParser.RULE_REF, "r",
				blockOf(altOf(node(ANTLRParser.ID, "notOpts"), term(ANTLRParser.STRING_LITERAL, "'a'")), altOf(term(ANTLRParser.STRING_LITERAL, "'b'")))),
			ruleOf(ANTLRParser.RULE_REF, "r",
				blockOf(altOf(tree(ANTLRParser.RANGE, "..",
					term(ANTLRParser.STRING_LITERAL, "'a'"), term(ANTLRParser.STRING_LITERAL, "'z'"))),
					altOf(term(ANTLRParser.STRING_LITERAL, "'x'"))))
		};
		for (GrammarAST u : unchanged) dbsTransform(g, u);

		// Non-AltAST plain ALT nodes DO collapse into SET
		GrammarAST rPlain = ruleOf(ANTLRParser.RULE_REF, "r", blockOf(
			tree(ANTLRParser.ALT, "A", term(ANTLRParser.STRING_LITERAL, "'a'")),
			tree(ANTLRParser.ALT, "A", term(ANTLRParser.STRING_LITERAL, "'b'"))));
		dbsTransform(g, rPlain);
		assertEquals(ANTLRParser.SET, rPlain.getChild(1).getChild(0).getChild(0).getType());

		// Bad STRING_LITERAL / TOKEN_REF children
		for (int tokType : new int[] { ANTLRParser.STRING_LITERAL, ANTLRParser.TOKEN_REF }) {
			String txt = tokType == ANTLRParser.STRING_LITERAL ? "'a'" : "ID";
			TerminalAST twoK = term(tokType, txt);
			twoK.addChild(node(ANTLRParser.ELEMENT_OPTIONS, "E"));
			twoK.addChild(node(ANTLRParser.ELEMENT_OPTIONS, "E"));
			TerminalAST badK = term(tokType, txt);
			badK.addChild(node(ANTLRParser.ID, "bad"));
			for (TerminalAST t : new TerminalAST[] { twoK, badK }) {
				GrammarAST pr = ruleOf(ANTLRParser.RULE_REF, "r", blockOf(altOf(t), altOf(term(tokType, txt))));
				dbsTransform(g, pr);
				assertEquals(2, pr.getChild(1).getChildCount());
			}
		}

		// Bad lexer RANGE shapes
		GrammarAST[] badRanges = {
			node(ANTLRParser.RANGE, ".."),
			new FixedAST(ANTLRParser.RANGE, null, term(ANTLRParser.STRING_LITERAL, "'z'")),
			new FixedAST(ANTLRParser.RANGE, term(ANTLRParser.STRING_LITERAL, "'a'"), null),
			new FixedAST(ANTLRParser.RANGE, node(ANTLRParser.ID, "a"), term(ANTLRParser.STRING_LITERAL, "'z'")),
			new FixedAST(ANTLRParser.RANGE, term(ANTLRParser.STRING_LITERAL, "'a'"), node(ANTLRParser.ID, "z")),
			new FixedAST(ANTLRParser.RANGE, new FixedAST(ANTLRParser.STRING_LITERAL, node(ANTLRParser.ID, "x")), term(ANTLRParser.STRING_LITERAL, "'z'")),
			new FixedAST(ANTLRParser.RANGE, term(ANTLRParser.STRING_LITERAL, "'a'"), new FixedAST(ANTLRParser.STRING_LITERAL, node(ANTLRParser.ID, "x"))),
			new FixedAST(ANTLRParser.RANGE, term(ANTLRParser.STRING_LITERAL, "'ab'"), term(ANTLRParser.STRING_LITERAL, "'z'")),
			new FixedAST(ANTLRParser.RANGE, term(ANTLRParser.STRING_LITERAL, "'a'"), term(ANTLRParser.STRING_LITERAL, "'yz'"))
		};
		for (GrammarAST br : badRanges) {
			GrammarAST lr = ruleOf(ANTLRParser.TOKEN_REF, "L", blockOf(altOf(br), altOf(term(ANTLRParser.STRING_LITERAL, "'c'"))));
			dbsTransform(g, lr);
			assertEquals(2, lr.getChild(1).getChildCount());
		}

		// Bad & valid ELEMENT_OPTIONS
		GrammarAST idKid = tree(ANTLRParser.ID, "flag", node(ANTLRParser.ID, "nested"));
		GrammarAST vKid = tree(ANTLRParser.ID, "val", node(ANTLRParser.ID, "nested"));
		GrammarAST[] badEos = {
			new FixedAST(ANTLRParser.ELEMENT_OPTIONS, (Tree) null), new FixedAST(ANTLRParser.ELEMENT_OPTIONS, idKid),
			new FixedAST(ANTLRParser.ELEMENT_OPTIONS, node(ANTLRParser.ASSIGN, "=")),
			new FixedAST(ANTLRParser.ELEMENT_OPTIONS, new FixedAST(ANTLRParser.ASSIGN, null, node(ANTLRParser.ID, "v"))),
			new FixedAST(ANTLRParser.ELEMENT_OPTIONS, new FixedAST(ANTLRParser.ASSIGN, node(ANTLRParser.ID, "k"), null)),
			new FixedAST(ANTLRParser.ELEMENT_OPTIONS, new FixedAST(ANTLRParser.ASSIGN, node(ANTLRParser.INT, "1"), node(ANTLRParser.ID, "v"))),
			new FixedAST(ANTLRParser.ELEMENT_OPTIONS, new FixedAST(ANTLRParser.ASSIGN, idKid, node(ANTLRParser.ID, "v"))),
			new FixedAST(ANTLRParser.ELEMENT_OPTIONS, new FixedAST(ANTLRParser.ASSIGN, node(ANTLRParser.ID, "k"), vKid)),
			new FixedAST(ANTLRParser.ELEMENT_OPTIONS, new FixedAST(ANTLRParser.ASSIGN, node(ANTLRParser.ID, "k"), node(ANTLRParser.COLON, ":"))),
			new FixedAST(ANTLRParser.ELEMENT_OPTIONS, node(ANTLRParser.INT, "99"))
		};
		for (GrammarAST badEo : badEos) {
			TerminalAST s1 = term(ANTLRParser.STRING_LITERAL, "'a'");
			s1.addChild(badEo);
			GrammarAST pr = ruleOf(ANTLRParser.RULE_REF, "r", blockOf(altOf(s1), altOf(term(ANTLRParser.STRING_LITERAL, "'b'"))));
			dbsTransform(g, pr);
			assertEquals(2, pr.getChild(1).getChildCount());
		}
		GrammarAST goodEo = tree(ANTLRParser.ELEMENT_OPTIONS, "E", node(ANTLRParser.ID, "flag"),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k"), node(ANTLRParser.ID, "v")),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k"), term(ANTLRParser.STRING_LITERAL, "'s'")),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k"), act(ANTLRParser.ACTION, "{x}")),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k"), node(ANTLRParser.INT, "7")));
		TerminalAST sGood = term(ANTLRParser.STRING_LITERAL, "'a'");
		sGood.addChild(goodEo);
		GrammarAST rGood = ruleOf(ANTLRParser.RULE_REF, "r", blockOf(altOf(sGood), altOf(term(ANTLRParser.STRING_LITERAL, "'b'"))));
		dbsTransform(g, rGood);
		assertEquals(ANTLRParser.SET, rGood.getChild(1).getChild(0).getChild(0).getType());

		// DirectAltLabelExtractor guards + legacy string-literal fallback
		Class<?>[] ruleArg = new Class<?>[] { RuleAST.class };
		assertTrue(((List<?>) daleCall("getUnlabeledAlternatives", ruleArg, (Object) null)).isEmpty());
		assertTrue(((Map<?, ?>) daleCall("getLabeledAlternatives", ruleArg, (Object) null)).isEmpty());
		RuleAST noBlk = ruleOf(ANTLRParser.RULE_REF, "empty");
		assertTrue(((List<?>) daleCall("getUnlabeledAlternatives", ruleArg, noBlk)).isEmpty());
		assertTrue(((Map<?, ?>) daleCall("getLabeledAlternatives", ruleArg, noBlk)).isEmpty());
		AltAST labeled = altOf();
		labeled.altLabel = node(ANTLRParser.ID, "L1");
		RuleAST mixed = ruleOf(ANTLRParser.RULE_REF, "m", blockOf(node(ANTLRParser.OPTIONS, "O"), altOf(), labeled));
		assertEquals(1, ((List<?>) daleCall("getUnlabeledAlternatives", ruleArg, mixed)).size());
		assertEquals(1, ((Map<?, ?>) daleCall("getLabeledAlternatives", ruleArg, mixed)).size());
		Class<?>[] litArgs = new Class<?>[] { GrammarRootAST.class, ErrorManager.class };
		assertTrue(((Set<?>) daleCall("collectStringLiterals", litArgs, null, tool.errMgr)).isEmpty());

		GrammarRootAST astFall = tool.parseGrammarFromString("grammar StrFall; r : 'hello' | 'world';");
		astFall.addChild(node(ANTLRParser.INT, "999"));
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			Set<String> lits = daleCall("collectStringLiterals", litArgs, astFall, tool.errMgr);
			assertTrue(lits.contains("'hello'") && lits.contains("'world'"));
			assertNotNull(std.err());
		}
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testScopeParserTokenVocabAndParseHelpers() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Grammar g = new Grammar("grammar ScopeCov; a[int x, String y] returns [int z] locals [int w] : 'a' ;", eq);
		g.tool.process(g, false);

		// 1. All 25 classic TestScopeParsing typed arg-list cases
		String[] argPairs = {
			"", "", " ", "", "int i", "i:int", "int[] i, int j[]", "i:int[], j:int []",
			"Map<A,B>[] i, int j[]", "i:Map<A,B>[], j:int []", "Map<A,List<B>>[] i", "i:Map<A,List<B>>[]",
			"int i = 34+a[3], int j[] = new int[34]", "i:int=34+a[3], j:int []=new int[34]",
			"char *[3] foo = {1,2,3}", "foo:char *[3]={1,2,3}", "String[] headers", "headers:String[]",
			"std::vector<std::string> x", "x:std::vector<std::string>",
			"i", "i", "i,j", "i, j", "i\t,j, k", "i, j, k",
			"x: int", "x:int", "x :int", "x:int", "x:int", "x:int", "x:int=3", "x:int=3",
			"r:Rectangle=Rectangle(fromLength: 6, fromBreadth: 12)", "r:Rectangle=Rectangle(fromLength: 6, fromBreadth: 12)",
			"p:pointer to int", "p:pointer to int", "a: array[3] of int", "a:array[3] of int",
			"a \t:\tfunc(array[3] of int)", "a:func(array[3] of int)", "x:int, y:float", "x:int, y:float",
			"x:T?, f:func(array[3] of int), y:int", "x:T?, f:func(array[3] of int), y:int",
			"float64 x = 3", "x:float64=3", "map[string]int x", "x:map[string]int"
		};
		for (int i = 0; i < argPairs.length; i += 2) {
			LinkedHashMap<String, Attribute> attrs = ScopeParser.parseTypedArgList(null, argPairs[i], g).attributes;
			List<String> out = new ArrayList<String>();
			for (Attribute attr : attrs.values()) out.add(attr.toString());
			assertEquals(argPairs[i], argPairs[i + 1], Utils.join(out.toArray(), ", "));
		}
		assertNotNull(ScopeParser.parseTypedArgList(null, "Map<String,List<Integer>> m, T.U v", g).get("m"));

		// 2. ScopeParser comments, quotes, angle brackets, EOF comments, postfix/prefix errors
		List<Tuple2<String, Integer>> args = new ArrayList<Tuple2<String, Integer>>();
		assertEquals(-1, ScopeParser._splitArgumentList(null, 0, -1, ',', args));
		ScopeParser._splitArgumentList("int a = 1 / 2, String s = \"//notComment\", char c = '/', int b = x/", 0, -1, ',', args);
		assertEquals(4, args.size());
		args.clear();
		ScopeParser._splitArgumentList("Map<String, Integer> m = null, boolean flag = a < b", 0, -1, ',', args);
		assertEquals(2, args.size());
		args.clear();
		ScopeParser._splitArgumentList("String s = \"unclosed\\", 0, -1, ',', args);
		assertEquals(1, args.size());

		for (String raw : new String[] { "[// leading\nString s = \"a\\\"b\", int x = 1]", "[int a = 1, , // eof]", "[   , !!!]" }) {
			ANTLRStringStream cs = new ANTLRStringStream(raw);
			CommonToken tok = new CommonToken(cs, ANTLRParser.ARG_ACTION, 0, 0, raw.length() - 1);
			tok.setLine(1);
			tok.setCharPositionInLine(2);
			String inner = raw.substring(1, raw.length() - 1);
			tok.setText(inner);
			ActionAST actNode = new ActionAST(tok);
			AttributeDict d = ScopeParser.parseTypedArgList(actNode, inner, g);
			if (raw.contains("!!!")) {
				assertEquals(0, d.size());
				Attribute p1 = new Attribute();
				ScopeParser._parsePostfixDecl(p1, "  _my_var  :  List<Int>", actNode, g);
				assertEquals("_my_var", p1.name);
				assertEquals(Integer.valueOf(-1), ScopeParser._parsePostfixDecl(new Attribute(), "  :  Int", actNode, g).getItem1());
			}
			else {
				assertTrue(d.size() >= 1);
			}
		}
		assertEquals(Integer.valueOf(-1), ScopeParser._parsePrefixDecl(new Attribute(), "   ", null, g).getItem1());
		Attribute post1 = new Attribute();
		assertEquals(Integer.valueOf(0), ScopeParser._parsePostfixDecl(post1, "myVar : int", null, g).getItem1());
		assertEquals("int", post1.type);
		Attribute post2 = new Attribute();
		assertEquals(Integer.valueOf(0), ScopeParser._parsePostfixDecl(post2, "bareName", null, g).getItem1());
		assertNull(post2.type);
		assertEquals(Integer.valueOf(-1), ScopeParser._parsePostfixDecl(new Attribute(), " : int", null, g).getItem1());
		assertFalse(eq.errors.isEmpty());

		// 3. TokenVocabParser: valid/malformed/missing/directory IOException
		File dir = tmp.getRoot();
		ToolTestSupport.writeUtf8(dir, "MyVocab.tokens", "ID=1\n'+'=2\nBAD_LINE_NO_EQ\nBAD_NUM=notAnInt\n=\n");
		assertTrue(new File(dir, "DirVocab.tokens").mkdir());
		ErrorQueue tvEq = new ErrorQueue();
		Tool tvTool = ToolTestSupport.newQuietTool(tvEq, "-lib", dir.getAbsolutePath() + "/", "-o", dir.getAbsolutePath() + "/");
		for (String vName : new String[] { "MyVocab", "DoesNotExistVocab", "DirVocab" }) {
			Grammar vg = new Grammar(tvTool, tvTool.parseGrammarFromString("parser grammar U; options { tokenVocab=" + vName + "; } s : 'a' ;"));
			vg.fileName = new File(dir, "U.g4").getAbsolutePath();
			vg.ast.setOption("tokenVocab", node(ANTLRParser.ID, vName));
			Map<String, Integer> loaded = new TokenVocabParser(vg).load();
			if ("MyVocab".equals(vName)) assertEquals(Integer.valueOf(1), loaded.get("ID"));
			else assertTrue(loaded.isEmpty());
			if ("DoesNotExistVocab".equals(vName)) {
				vg.fileName = "BareU.g4";
				assertTrue(new TokenVocabParser(vg).load().isEmpty());
			}
		}
		assertFalse(tvEq.errors.isEmpty());

		// 4. GrammarToken, GrammarASTAdaptor, v3/v4 exceptions, AttributeDict, CharSupport, misc helpers
		CommonToken base = new CommonToken(ANTLRParser.ID, "a\nb\rc\td");
		base.setChannel(2);
		String gtStr = new GrammarToken(g, base).toString();
		assertTrue(gtStr.contains("channel=2") && gtStr.contains("\\n") && gtStr.contains("\\r") && gtStr.contains("\\t"));
		assertTrue(new GrammarToken(g, new CommonToken(ANTLRParser.ID, (String) null)).toString().contains("<no text>"));

		CommonToken tok = new CommonToken(1, "TEST");
		assertSame(tok, new v3TreeGrammarException(tok).location);
		assertNull(new v4ParserException().msg);
		assertEquals("msg", new v4ParserException("msg", new ANTLRStringStream("x")).msg);

		GrammarASTAdaptor adaptor = new GrammarASTAdaptor();
		GrammarAST created = adaptor.create(tok);
		assertEquals("TEST", created.getText());
		assertNotNull(adaptor.create(ANTLRParser.RULE, "r"));
		assertNotNull(adaptor.create(ANTLRParser.STRING_LITERAL, "'x'"));
		assertNotNull(adaptor.create(ANTLRParser.TOKEN_REF, "ID"));
		assertNull(adaptor.dupNode(null));
		assertEquals("TEST", adaptor.dupNode(created).getText());

		for (AttributeDict.DictType dt : AttributeDict.DictType.values()) {
			AttributeDict d = new AttributeDict(dt);
			d.add(new Attribute("x", "int"));
			d.add(new Attribute("y"));
			assertNotNull(d.toString());
			assertNotNull(d.get("x"));
		}

		// Tool path helpers (trailing backslash, relative/bare getOutputDirectory, inputDirectory, null ast)
		Tool bsTool = ToolTestSupport.newQuietTool(null, "-o", dir.getAbsolutePath() + "\\", "-lib", dir.getAbsolutePath() + "\\");
		assertFalse(bsTool.outputDirectory.endsWith("\\") || bsTool.libDirectory.endsWith("\\"));
		assertNotNull(bsTool.getOutputDirectory("rel/Sub.g4"));
		assertEquals(new File(bsTool.outputDirectory).getCanonicalFile(), bsTool.getOutputDirectory("BareName.g4").getCanonicalFile());
		ToolTestSupport.writeUtf8(dir, "RelLoad.g4", "grammar RelLoad; r : 'a' ;");
		Tool inDirTool = ToolTestSupport.newQuietTool(null);
		inDirTool.inputDirectory = dir;
		assertNotNull(inDirTool.loadGrammar("RelLoad.g4"));
		assertNotNull(inDirTool.getOutputDirectory("OnlyName.g4"));
		assertNotNull(inDirTool.getOutputDirectory(new File(dir, "Sub.g4").getAbsolutePath()));
		Grammar nullAstG = new Grammar("grammar N; r:'a';", SILENT);
		nullAstG.ast = null;
		inDirTool.process(nullAstG, false);

		// CharSupport hex boundaries & misc FrequencySet/Graph/ErrorSeverity/LabelType/CharSetParseState/Sync/dbg
		assertEquals("'\\\\'", CharSupport.getANTLRCharLiteralForChar('\\'));
		assertNotNull(CharSupport.getANTLRCharLiteralForChar('\n'));
		assertNotNull(CharSupport.getANTLRCharLiteralForChar(0x10000));
		assertEquals("\u0000", CharSupport.getStringFromGrammarStringLiteral("'\\u0000'"));
		assertEquals("\u0099", CharSupport.getStringFromGrammarStringLiteral("'\\u0099'"));
		assertEquals("\u00aa", CharSupport.getStringFromGrammarStringLiteral("'\\u00aa'"));
		assertEquals("\u00ff", CharSupport.getStringFromGrammarStringLiteral("'\\u00ff'"));
		assertEquals("\u00AA", CharSupport.getStringFromGrammarStringLiteral("'\\u00AA'"));
		assertEquals("\u00FF", CharSupport.getStringFromGrammarStringLiteral("'\\u00FF'"));
		for (String badEsc : new String[] { "'\\u000/'", "'\\u000:'", "'\\u000@'", "'\\u000`'", "'\\u{0/}'", "'\\u'" }) {
			assertNull(CharSupport.getStringFromGrammarStringLiteral(badEsc));
		}

		FrequencySet<String> freq = new FrequencySet<String>();
		freq.add("a");
		freq.add("a");
		freq.add("b");
		assertEquals(2, freq.count("a"));
		Graph<String> gr = new Graph<String>();
		gr.addEdge("a", "b");
		gr.addEdge("b", "c");
		assertEquals(3, gr.sort().size());
		ErrorManager em = ToolTestSupport.newQuietTool(null).errMgr;
		em.setFormat("gnu");
		assertNotNull(em.getMessageFormat());
		em.formatWantsSingleLineMessage();
		for (ErrorSeverity s : ErrorSeverity.values()) assertNotNull(s.getText());
		for (LabelType lt : LabelType.values()) assertNotNull(lt.name());

		Class<?> modeCls = Class.forName("org.antlr.v4.automata.LexerATNFactory$CharSetParseState$Mode");
		Object[] modes = modeCls.getEnumConstants();
		Class<?> stateCls = Class.forName("org.antlr.v4.automata.LexerATNFactory$CharSetParseState");
		Constructor<?> ctor = stateCls.getDeclaredConstructor(modeCls, boolean.class, int.class, IntervalSet.class);
		ctor.setAccessible(true);
		Object s1 = ctor.newInstance(modes[0], false, -1, IntervalSet.EMPTY_SET);
		Object s2 = ctor.newInstance(modes[0], false, -1, IntervalSet.EMPTY_SET);
		Object s3 = ctor.newInstance(modes[1], true, 65, IntervalSet.of(65));
		assertEquals(s1, s2);
		assertEquals(s1.hashCode(), s2.hashCode());
		assertFalse(s1.equals(s3) || s1.equals("x"));
		assertTrue(s1.equals(s1));
		assertNotNull(s1.toString());
		assertNotNull(s3.toString());
		Field noneF = stateCls.getField("NONE");
		Field errF = stateCls.getField("ERROR");
		noneF.setAccessible(true);
		errF.setAccessible(true);
		assertNotNull(noneF.get(null));
		assertNotNull(errF.get(null));

		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		pf.setController(new OutputModelController(pf));
		assertNotNull(new Sync(pf, node(1, "x"), IntervalSet.of(1), 0, "s"));
		assertNotNull(new dbg());
	}
}
