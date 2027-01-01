/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.MemoryToolFileSystem;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ToolFileSystem;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral coverage tests for {@link AstProjectionSpecParser},
 * {@link AstProjectionValidator}, and {@link AstProjectionDefaultInferrer}
 * ({@code NG9}), covering `.ast` specification parsing, comment/type/error
 * handling, inline cycle detection, pass-through lifting, field binding type
 * compatibility, expansion caps, and positional disambiguation.
 */
public class TestCovCodegenAstProjection {

	private static final class CapturingTool extends Tool {
		final List<String> errors = new ArrayList<String>();

		CapturingTool() {
			removeListeners();
			addListener(new ANTLRToolListener() {
				@Override public void info(String msg) { }
				@Override public void error(ANTLRMessage msg) {
					errors.add(msg.getErrorType().name() + ":" + Arrays.toString(msg.getArgs()));
				}
				@Override public void warning(ANTLRMessage msg) { }
			});
		}
	}

	private static Grammar loadGrammar(CapturingTool tool, String text) {
		GrammarRootAST root = tool.parseGrammarFromString(text);
		Grammar g = tool.createGrammar(root);
		tool.process(g, false);
		return g;
	}

	private static void writeVfs(ToolFileSystem fs, String path, String content) throws IOException {
		String parent = fs.parent(path);
		if (parent != null && !parent.isEmpty()) {
			fs.createDirectories(parent);
		}
		try (Writer w = fs.openWriter(path, "UTF-8")) {
			w.write(content);
		}
	}

	@Test
	public void testSpecParserValidSyntaxCommentsAndAllErrorBranches() throws Exception {
		CapturingTool tool = new CapturingTool();
		MemoryToolFileSystem vfs = MemoryToolFileSystem.create();
		tool.setFileSystem(vfs);

		// Missing file -> CANNOT_OPEN_FILE
		assertNull(AstProjectionSpecParser.parseFile(tool, "/missing.ast"));
		assertFalse(tool.errors.isEmpty());

		// Oversized file (> MAX_AST_SPEC_BYTES)
		ToolFileSystem hugeFs = new ToolFileSystem() {
			@Override public boolean exists(String path) { return vfs.exists(path); }
			@Override public boolean isDirectory(String path) { return vfs.isDirectory(path); }
			@Override public void createDirectories(String path) throws IOException { vfs.createDirectories(path); }
			@Override public OutputStream openOutputStream(String path) throws IOException { return vfs.openOutputStream(path); }
			@Override public String toAbsolutePath(String path) { return vfs.toAbsolutePath(path); }

			@Override
			public InputStream openInputStream(String path) {
				return new InputStream() {
					int remaining = AstProjectionSpecParser.MAX_AST_SPEC_BYTES + 16;

					@Override
					public int read() {
						if (remaining <= 0) return -1;
						remaining--;
						return ' ';
					}

					@Override
					public int read(byte[] b, int off, int len) {
						if (remaining <= 0) return -1;
						int n = Math.min(len, remaining);
						Arrays.fill(b, off, off + n, (byte) ' ');
						remaining -= n;
						return n;
					}
				};
			}
		};
		tool.setFileSystem(hugeFs);
		tool.errors.clear();
		assertNull(AstProjectionSpecParser.parseFile(tool, "/huge.ast"));
		assertTrue(tool.errors.get(0).contains("exceeds maximum size"));

		tool.setFileSystem(vfs);

		// Valid rich spec exercising // comments, /* multi\nline */ comments, escaped quotes,
		// prune, inline, sealed, keep as String, node with #altLabel & List<T> & scalar fields
		String validSpec =
			"// line comment\n" +
			"/* multi-line\n   block comment */\n" +
			"prune ';', ',';\n" +
			"inline wrapper;\n" +
			"sealed expr;\n" +
			"keep '+' as String;\n" +
			"keep '\\'' as String;\n" +
			"node AddExpr from expr#add {\n" +
			"  left : ExprAst <- a;\n" +
			"  op : String <- '+';\n" +
			"  nums : List<int> <- INT;\n" +
			"  flags : List<boolean> <- BOOL;\n" +
			"  bigs : List<long> <- LONG;\n" +
			"}\n";
		writeVfs(vfs, "/valid.ast", validSpec);
		tool.errors.clear();
		AstProjectionSpecParser.AstSpec spec = AstProjectionSpecParser.parseFile(tool, "/valid.ast");
		assertNotNull("Valid spec should parse: " + tool.errors, spec);
		assertTrue(spec.prunedSymbols.contains("';'"));
		assertTrue(spec.prunedSymbols.contains("','"));
		assertTrue(spec.inlinedRules.contains("wrapper"));
		assertTrue(spec.sealedRules.contains("expr"));
		assertTrue(spec.keptAsString.contains("'+'"));
		assertTrue(spec.keptAsString.contains("'\\''"));
		assertEquals(1, spec.nodeDecls.size());
		assertEquals("add", spec.nodeDecls.get(0).altLabel);
		assertEquals(5, spec.nodeDecls.get(0).fields.size());

		// Trailing stray '#' stops nextWord cleanly (kw == null -> break)
		AstProjectionSpecParser.AstSpec hashStop = AstProjectionSpecParser.parseContent(tool, "/hash.ast", "#");
		assertNotNull(hashStop);
		assertTrue(hashStop.nodeDecls.isEmpty());

		// Comprehensive syntax error matrix
		String[] badSpecs = new String[] {
			"unknownDir foo;",
			"prune ;",
			"prune ID, ;",
			"prune ID",
			"inline ;",
			"sealed ;",
			"keep ID is String;",
			"keep ID as int;",
			"keep ID as String",
			"keep 'unterminated as String;",
			"node Bad only two",
			"node Bad from rule# { }",
			"node Bad from rule noBrace",
			"node Bad from rule { 123 : String <- ID; }",
			"node Bad from rule { f String <- ID; }",
			"node Bad from rule { f : <- ID; }",
			"node Bad from rule { f : List String <- ID; }",
			"node Bad from rule { f : List<List> <- ID; }",
			"node Bad from rule { f : List<String <- ID; }",
			"node Bad from rule { f : Map<String> <- ID; }",
			"node Bad from rule { f : java.lang.String <- ID; }",
			"node Bad from rule { f : String[] <- ID; }",
			"node Bad from rule { f : String = ID; }",
			"node Bad from rule { f : String <- ; }",
			"node Bad from rule { f : String <- ID }",
			"node Bad from rule { f : String <- ID; /* unterminated"
		};
		for (int i = 0; i < badSpecs.length; i++) {
			tool.errors.clear();
			assertNull("Expected spec parse error for case " + i + ": " + badSpecs[i],
				AstProjectionSpecParser.parseContent(tool, "/bad_" + i + ".ast", badSpecs[i]));
			assertFalse("Expected toolError for case " + i, tool.errors.isEmpty());
		}

		// Exceeding MAX_AST_DECLARATIONS cap
		StringBuilder many = new StringBuilder(AstProjectionSpecParser.MAX_AST_DECLARATIONS * 12);
		for (int i = 0; i <= AstProjectionSpecParser.MAX_AST_DECLARATIONS; i++) {
			many.append("prune ID;\n");
		}
		tool.errors.clear();
		assertNull(AstProjectionSpecParser.parseContent(tool, "/many.ast", many.toString()));
		assertTrue(tool.errors.get(0).contains("maximum declarations"));
	}

	@Test
	public void testValidatorDirectivesCyclesPassThroughCollisionsAndTypeCompat() {
		String grammarText =
			"grammar AstVal;\n" +
			"prog : stmt+ EOF ;\n" +
			"stmt : wrap ';'       #wrapped\n" +
			"     | expr           #exprOnly\n" +
			"     | paren          #parenStmt\n" +
			"     ;\n" +
			"wrap : ID ;\n" +
			"paren : '(' paren ')' | ID ;\n" +
			"expr : left=expr '+' right=expr  #add\n" +
			"     | INT                       #num\n" +
			"     | a=ID b=ID                 #pair\n" +
			"     ;\n" +
			"cycA : ID cycB | ID ;\n" +
			"cycB : ID cycA | ID ;\n" +
			"ID   : [a-z]+ ;\n" +
			"INT  : [0-9]+ ;\n";

		CapturingTool tool = new CapturingTool();
		Grammar g = loadGrammar(tool, grammarText);

		// 1) Valid full validation: null spec (default inference) + explicit spec with pass-through,
		//    inline, sealed, prune, keep, boxed List<int>/List<long>/List<boolean>, Node wildcard, variant target
		AstProjectionValidator.AstModel defaultModel = AstProjectionValidator.buildAndValidate(g, null);
		assertNotNull(defaultModel);
		assertTrue(tool.errors.isEmpty());

		String goodSpecSrc =
			"prune ';';\n" +
			"inline wrap;\n" +
			"sealed expr;\n" +
			"keep '+' as String;\n" +
			"node AddNode from expr#add {\n" +
			"  lhs : ExprAst <- left;\n" +
			"  rhs : Node <- right;\n" +
			"  op  : String <- '+';\n" +
			"}\n" +
			"node NumNode from expr#num {\n" +
			"  vals : List<int> <- INT;\n" +
			"  bigs : List<long> <- INT;\n" +
			"  bits : List<boolean> <- INT;\n" +
			"}\n" +
			"node ExprOnlyNode from stmt#exprOnly {\n" +
			"  e : AddNode <- expr;\n" +
			"}\n";
		AstProjectionSpecParser.AstSpec goodSpec = AstProjectionSpecParser.parseContent(tool, "/good.ast", goodSpecSrc);
		assertNotNull(goodSpec);
		tool.errors.clear();
		AstProjectionValidator.AstModel goodModel = AstProjectionValidator.buildAndValidate(g, goodSpec);
		assertNotNull("Valid AST model expected: " + tool.errors, goodModel);

		// Verify pass-through lifting occurred on paren alt 1 ('(' paren ')')
		AstProjectionValidator.AstRuleType parenRt = goodModel.ruleByIndex.get(Integer.valueOf(g.getRule("paren").index));
		assertNotNull(parenRt);
		boolean sawPassThrough = false;
		for (AstProjectionValidator.AstVariant v : parenRt.variants) {
			if (v.passThrough) {
				sawPassThrough = true;
			}
		}
		assertTrue("Expected unlabeled '(' paren ')' alt to be pass-through lifted", sawPassThrough);

		// 2) Validation error matrix
		String[] badValidatorSpecs = new String[] {
			// Unknown prune symbol
			"prune NO_SUCH_SYM;",
			// Unknown inline rule
			"inline noSuchRule;",
			// Inline cycle (cycA -> cycB -> cycA)
			"inline cycA, cycB;",
			// Unknown sealed rule
			"sealed noSuchRule;",
			// Node referencing unknown rule
			"node Bad from noSuchRule { }",
			// Node targeting inlined rule
			"inline wrap; node Bad from wrap { }",
			// Node referencing unknown altLabel
			"node Bad from expr#noSuchAlt { }",
			// Duplicate node declaration
			"node A1 from expr#num { } node A2 from expr#num { }",
			// Reserved Java keyword as AST class name
			"node class from expr#num { }",
			// Case-folding class name collision with built-in "Node"
			"node NODE from expr#num { }",
			// Case-folding class name collision between two nodes
			"node Foo from expr#num { } node foo from expr#add { }",
			// Reserved member name as field ('equals' / 'class')
			"node BadF from expr#num { equals : String <- INT; }",
			"node BadF2 from expr#num { class : String <- INT; }",
			// Duplicate field name
			"node DupF from expr#pair { x : String <- a; x : String <- b; }",
			// Unknown field type
			"node UnkT from expr#num { x : NoSuchType <- INT; }",
			// Unknown source binding
			"node UnkS from expr#num { x : String <- noSuchLabel; }",
			// Rule bound to builtin non-AST type
			"node RuleToBuiltin from stmt#exprOnly { e : String <- expr; }",
			// Rule bound to incompatible AST type
			"node RuleWrongAst from stmt#exprOnly { e : ProgAst <- expr; }",
			// Token bound to AST node type
			"node TokToAst from expr#num { n : ExprAst <- INT; }"
		};

		for (int i = 0; i < badValidatorSpecs.length; i++) {
			tool.errors.clear();
			AstProjectionSpecParser.AstSpec sp =
				AstProjectionSpecParser.parseContent(tool, "/vbad_" + i + ".ast", badValidatorSpecs[i]);
			assertNotNull("Spec syntax should be valid for validator case " + i, sp);
			assertNull("Expected validator rejection for case " + i + ": " + badValidatorSpecs[i],
				AstProjectionValidator.buildAndValidate(g, sp));
			assertFalse("Expected toolError for validator case " + i, tool.errors.isEmpty());
		}

		// isValidJavaFieldIdentifier edge cases
		assertFalse(AstProjectionValidator.isValidJavaFieldIdentifier(null));
		assertFalse(AstProjectionValidator.isValidJavaFieldIdentifier(""));
		assertFalse(AstProjectionValidator.isValidJavaFieldIdentifier("int"));
		assertFalse(AstProjectionValidator.isValidJavaFieldIdentifier("1abc"));
		assertFalse(AstProjectionValidator.isValidJavaFieldIdentifier("a-b"));
		assertTrue(AstProjectionValidator.isValidJavaFieldIdentifier("validName_1"));
	}

	@Test
	public void testDefaultInferrerOperatorsCapsDisambiguationAndLeftRecursion() {
		String grammarText =
			"grammar InferDemo;\n" +
			"root : optTail setBlk multiBlk plusLbl negTok inlineMulti EOF ;\n" +
			"optTail : ID? ID ID ;\n" +
			"setBlk : (A | B) (A | B)+ (A | B)* ;\n" +
			"multiBlk : (A B | C D) ;\n" +
			"plusLbl : xs+=ID+ '~' ~A '+' ;\n" +
			"negTok : ~A ID ;\n" +
			"inlineMulti : multiInl ;\n" +
			"multiInl : A | B ;\n" +
			"kwFields : class=ID kind=ID ID ID ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ; ID : [a-z]+ ;\n";

		CapturingTool tool = new CapturingTool();
		Grammar g = loadGrammar(tool, grammarText);
		AstProjectionSpecParser.AstSpec spec = AstProjectionSpecParser.parseContent(
			tool, "/infer.ast", "inline multiInl;\nkeep '+' as String;\n");
		assertNotNull(spec);
		AstProjectionValidator.AstModel model = AstProjectionValidator.buildAndValidate(g, spec);
		assertNotNull("Expected valid default-inferred model: " + tool.errors, model);

		// Verify optTail optional-before-required sibling disambiguation (bindFromEnd=true, minRequiredAfter)
		AstProjectionValidator.AstRuleType optRt = model.ruleByIndex.get(Integer.valueOf(g.getRule("optTail").index));
		assertNotNull(optRt);
		List<AstProjectionValidator.AstField> optFields = optRt.variants.get(0).fields;
		assertEquals(3, optFields.size());
		assertTrue("First ID? should be nullable", optFields.get(0).nullable);
		assertTrue("Second ID after optional ID? should bindFromEnd", optFields.get(1).bindFromEnd);
		assertEquals(1, optFields.get(1).minRequiredAfter);
		assertTrue("Third ID after optional ID? should bindFromEnd", optFields.get(2).bindFromEnd);
		assertEquals(0, optFields.get(2).minRequiredAfter);

		// Verify kwFields sanitized Java keyword ('class') & reserved member ('kind')
		AstProjectionValidator.AstRuleType kwRt = model.ruleByIndex.get(Integer.valueOf(g.getRule("kwFields").index));
		assertNotNull(kwRt);
		for (AstProjectionValidator.AstField f : kwRt.variants.get(0).fields) {
			assertTrue(AstProjectionValidator.isValidJavaFieldIdentifier(f.name));
			assertFalse(AstProjectionValidator.RESERVED_MEMBERS.contains(f.name));
		}

		// extractRawElements(null altAst) returns empty list
		assertTrue(AstProjectionDefaultInferrer.extractRawElements(g, null, spec, model, new int[2]).isEmpty());

		// findMatchingRawElem: positional expr0/expr1, overflow numeric suffix (NumberFormatException), symbol match, miss
		Rule optRule = g.getRule("optTail");
		List<AltAST> optAlts = AstProjectionDefaultInferrer.collectOuterAltAsts(optRule);
		List<AstProjectionDefaultInferrer.RawElem> rawOpt =
			AstProjectionDefaultInferrer.extractRawElements(g, optAlts.get(0), spec, model, new int[2]);
		assertNotNull(AstProjectionDefaultInferrer.findMatchingRawElem(rawOpt, "ID0"));
		assertNotNull(AstProjectionDefaultInferrer.findMatchingRawElem(rawOpt, "ID2"));
		assertNull(AstProjectionDefaultInferrer.findMatchingRawElem(rawOpt, "ID999999999999999999999"));
		assertNotNull(AstProjectionDefaultInferrer.findMatchingRawElem(rawOpt, "ID"));
		assertNull(AstProjectionDefaultInferrer.findMatchingRawElem(rawOpt, "NO_SUCH"));

		// Expansion caps: MAX_TOTAL_RAW_ELEMS and MAX_AST_EXPANSION_VISITS
		tool.errors.clear();
		assertNull(AstProjectionDefaultInferrer.extractRawElements(
			g, optAlts.get(0), spec, model, new int[] { AstProjectionDefaultInferrer.MAX_TOTAL_RAW_ELEMS, 0 }));
		assertTrue(tool.errors.get(0).contains("cumulative element expansion"));

		tool.errors.clear();
		assertNull(AstProjectionDefaultInferrer.extractRawElements(
			g, optAlts.get(0), spec, model, new int[] { 0, AstProjectionDefaultInferrer.MAX_AST_EXPANSION_VISITS }));
		assertTrue(tool.errors.get(0).contains("AST node visits"));

		// Exponential acyclic inline DAG (2^9 = 512 > MAX_RAW_ELEMS_PER_ALT = 256) hits per-alt cap!
		String dagG =
			"grammar DagCap;\n" +
			"root : d0 ;\n" +
			"d0 : d1 d1 ;\nd1 : d2 d2 ;\nd2 : d3 d3 ;\nd3 : d4 d4 ;\nd4 : d5 d5 ;\n" +
			"d5 : d6 d6 ;\nd6 : d7 d7 ;\nd7 : d8 d8 ;\nd8 : d9 d9 ;\nd9 : ID ;\n" +
			"ID : [a-z]+ ;\n";
		CapturingTool dagTool = new CapturingTool();
		Grammar dg = loadGrammar(dagTool, dagG);
		AstProjectionSpecParser.AstSpec dagSpec = AstProjectionSpecParser.parseContent(
			dagTool, "/dag.ast", "inline d0, d1, d2, d3, d4, d5, d6, d7, d8, d9;");
		assertNotNull(dagSpec);
		assertNull(AstProjectionValidator.buildAndValidate(dg, dagSpec));
		assertTrue(dagTool.errors.get(0).contains("alternative expansion exceeded cap"));

		// baseFieldName on non-ident literal ('+') -> falls back to "tok", and resolveDefaultFields with missing ruleToAstClass -> "Node"
		AstProjectionDefaultInferrer.RawElem plusElem =
			new AstProjectionDefaultInferrer.RawElem(null, "'+'", false, -1, 1, false, false);
		assertEquals("tok", AstProjectionDefaultInferrer.baseFieldName(plusElem));
		AstProjectionDefaultInferrer.RawElem unknownRuleElem =
			new AstProjectionDefaultInferrer.RawElem("1bad", "optTail", true, optRule.index, -1, false, false);
		List<AstProjectionValidator.AstField> fallbackFields = AstProjectionDefaultInferrer.resolveDefaultFields(
			g, Collections.singletonList(unknownRuleElem), Collections.<String, String>emptyMap());
		assertEquals(1, fallbackFields.size());
		assertEquals("Node", fallbackFields.get(0).javaType);
		assertTrue(fallbackFields.get(0).name.startsWith("f_"));
	}
}
