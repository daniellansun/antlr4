/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodegenTestSupport.ConfigurableJavaTarget;
import org.antlr.v4.codegen.CodegenTestSupport.TargetFlag;
import org.antlr.v4.codegen.model.BaseListenerFile;
import org.antlr.v4.codegen.model.BaseVisitorFile;
import org.antlr.v4.codegen.model.LexerFile;
import org.antlr.v4.codegen.model.ListenerFile;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.VisitorFile;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.unicode.UnicodeData;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.antlr.v4.codegen.CodegenTestSupport.buildGrammar;
import static org.antlr.v4.codegen.CodegenTestSupport.createController;
import static org.antlr.v4.codegen.CodegenTestSupport.readUtf8;
import static org.antlr.v4.codegen.CodegenTestSupport.renderSt4;
import static org.antlr.v4.codegen.CodegenTestSupport.withSt4DebugFlags;
import static org.antlr.v4.codegen.CodegenTestSupport.writeUtf8;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Differential parity tests comparing {@link DirectJavaCodeEmitter} against
 * StringTemplate 4 ({@code Java.stg} and {@code JavaSplitParser.stg}) across
 * default, intermediate, and legacy {@link JavaTarget} flag matrices,
 * monolithic and split-parser views, end-to-end CLI generation, eligibility
 * guards, and {@link UnicodeData} property lookup caching.
 */
public class TestDirectJavaEmitterParity {

	@Rule public final TemporaryFolder tmp = new TemporaryFolder();

	private static final Set<TargetFlag> ALL_FLAGS = EnumSet.allOf(TargetFlag.class);
	private static final Set<TargetFlag> NO_FLAGS = EnumSet.noneOf(TargetFlag.class);

	private static final String MEGA_PARSER_GRAMMAR =
		"grammar MegaMatrix;\n" +
		"options { TokenLabelType = CommonToken; contextSuperClass = org.antlr.v4.runtime.ParserRuleContext; }\n" +
		"@header { /* header */ }\n" +
		"@lexer::members { int lexMem = 0; }\n" +
		"@parser::members { int m = 0; boolean chk() { return true; } }\n" +
		"entry[int p1, String p2] returns [int res] locals [int loc1 = 0, int loc2 = 1]\n" +
		"@init { $loc1 = $p1; }\n" +
		"@after { $res = $loc1 + $loc2; }\n" +
		"  : a=ID b+=INT+ (c=SEMI | d=COMMA) op=('+' | '-' | '*' | '/')\n" +
		"    notTok=~(SEMI | COMMA | PLUS | MINUS) wd=. ll1Choice ll1Labeled\n" +
		"    nonLl1Choice nonLl1Labeled singleLabeled singleUnlabeled\n" +
		"    optMulti optSingle starMulti plusMulti plusNonGreedy\n" +
		"    exprBase exprLabeled exprWithCatch exprWithRetLocals predRule impTok EOF\n" +
		"  ;\n" +
		"catch[IllegalArgumentException ex1] { throw ex1; }\n" +
		"catch[RuntimeException ex2] { throw ex2; }\n" +
		"finally { m++; }\n" +
		"ll1Choice : ID | INT | SEMI | COMMA | PLUS | MINUS ;\n" +
		"ll1Labeled : t=ID # Ll1Id | t=INT # Ll1Int | t=SEMI # Ll1Semi | t=COMMA # Ll1Comma ;\n" +
		"ll1BigBitset : (ID | INT | SEMI | COMMA) | (PLUS | MINUS | STAR | SLASH) ;\n" +
		"nonLl1Choice : ID ID SEMI | ID ID COMMA | ID ID PLUS ;\n" +
		"nonLl1TwoAlt : ID SEMI | ID COMMA ;\n" +
		"nonLl1Labeled : x=ID SEMI # NL1 | x=ID COMMA # NL2 ;\n" +
		"nonLl1LabeledThree : x=ID SEMI # NLT1 | x=ID COMMA # NLT2 | x=ID PLUS # NLT3 ;\n" +
		"nonLl1CatchFinally : ID SEMI | ID COMMA ;\n" +
		"catch[RuntimeException e] { throw e; }\n" +
		"finally { m++; }\n" +
		"nonLl1NoCatchFinally : ID SEMI | ID COMMA ;\n" +
		"finally { m++; }\n" +
		"singleLabeled : ID # OnlyAlt ;\n" +
		"singleUnlabeled : INT ;\n" +
		"optMulti : (ID SEMI | INT COMMA)? (ID SEMI | ID COMMA)? (ID SEMI | ID COMMA)?? (ID SEMI)? (ID SEMI)?? EOF ;\n" +
		"optSingle : ID? PLUS (ID | INT)? (SEMI | COMMA | PLUS)? EOF ;\n" +
		"starMulti : ID* (ID | INT | SEMI)* (ID SEMI | ID COMMA)* (ID SEMI)* (ID SEMI)*? EOF ;\n" +
		"plusMulti : ID+ (ID | INT | SEMI)+ (ID SEMI | ID COMMA)+ (ID SEMI)+ EOF ;\n" +
		"plusNonGreedy : (ID SEMI | ID COMMA)+? (ID SEMI)+? EOF ;\n" +
		"exprBase : exprBase ('*' | '/') exprBase | exprBase ('+' | '-') exprBase | ID | INT ;\n" +
		"exprLabeled : a=exprLabeled op=('*' | '/') b=exprLabeled # MulOp\n" +
		"  | a=exprLabeled op=('+' | '-') b=exprLabeled # AddOp\n" +
		"  | '(' exprLabeled ')' # GroupExpr | ID # VarExpr | INT # LitExpr ;\n" +
		"exprWithCatch : exprWithCatch '+' exprWithCatch | ID ;\n" +
		"catch[IllegalStateException e1] { throw e1; }\n" +
		"catch[RuntimeException e2] { throw e2; }\n" +
		"finally { m++; }\n" +
		"exprWithFinally : exprWithFinally '+' exprWithFinally | ID ;\n" +
		"finally { m++; }\n" +
		"exprWithRetLocals returns [int v] locals [int z = 2]\n" +
		"  : a=exprWithRetLocals '+' b=exprWithRetLocals { $v = $z; } | ID { $v = 1; } ;\n" +
		"exprNonLl1Primary : exprNonLl1Primary '+' exprNonLl1Primary # LrAdd | ID SEMI # LrIdSemi | ID COMMA # LrIdComma ;\n" +
		"predRule : {chk()}? ID | {chk()}?<fail='bad'> INT | {_input.LA(1) == SEMI}? SEMI ;\n" +
		"impTok : ID { int n = $ID.text.length(); } ;\n" +
		"labeledBlock : x=(ID | INT) y+=(SEMI | COMMA) ;\n" +
		"PLUS:'+' ; MINUS:'-' ; STAR:'*' ; SLASH:'/' ; SEMI:';' ; COMMA:',' ; LPAREN:'(' ; RPAREN:')' ;\n" +
		"ID:[a-zA-Z_][a-zA-Z0-9_]* ; INT:[0-9]+ ; WS:[ \\t\\r\\n]+ -> skip ;\n";

	private static final String MEGA_LEXER_GRAMMAR =
		"lexer grammar MegaLex;\n" +
		"channels { CH_A, CH_B }\n" +
		"@header { /* lex hdr */ }\n" +
		"@members { int n = 0; boolean ok() { return n >= 0; } }\n" +
		"A : 'a' { n++; } ;\n" +
		"B : 'b' {\n    n += 2;\n    n -= 1;\n  } ;\n" +
		"C : {ok()}? 'c' ;\n" +
		"D : {n > 0}? 'd' -> pushMode(M1) ;\n" +
		"E : 'e' -> channel(CH_A) ;\n" +
		"WS: [ \\t\\r\\n]+ -> skip ;\n" +
		"mode M1;\n" +
		"F : 'f' { n--; } -> pushMode(M2) ;\n" +
		"G : 'g' -> popMode ;\n" +
		"mode M2;\n" +
		"H : {ok()}? 'h' -> popMode ;\n";

	@Test
	public void testAllDefaultFlagsAndCliEndToEndByteIdentityMonolithicAndSplit() throws Throwable {
		verifyParserMatrix(MEGA_PARSER_GRAMMAR, ALL_FLAGS, true, true, false, 220, true);
		verifyParserMatrix(MEGA_PARSER_GRAMMAR, ALL_FLAGS, false, false, false, 220, true);
		verifyParserMatrix(MEGA_PARSER_GRAMMAR, ALL_FLAGS, true, true, true, 220, true);
		verifyLexerMatrix(MEGA_LEXER_GRAMMAR, ALL_FLAGS, 220, true);

		// End-to-end CLI Tool parity on full action/attribute/dynamic-fail/list-label/tokenVocab/mode matrix
		String kitchenSink =
			"grammar KitchenSink;\n" +
			"options { TokenLabelType = CommonToken; }\n" +
			"@header { /* hdr */ }\n" +
			"@members { int count = 0; boolean ok() { return true; } }\n" +
			"start[int a, String b] returns [int r] locals [int loc = 1]\n" +
			"@init { $loc = $a; } @after { $r = $loc + $a; }\n" +
			"  : t=ID ts+=ID* sub=item[1] subs+=item[2]+ e=expr\n" +
			"    { $r = $t.text.length() + $t.type + $t.line + $t.pos + $t.channel + $t.index + $t.int;\n" +
			"      count += ($sub.start != null && $sub.stop != null && $sub.text != null && $sub.ctx != null && $sub.parser != null) ? 1 : 0;\n" +
			"      count += ($start != null && $stop != null && $text != null && $ctx != null && $parser != null) ? 1 : 0;\n" +
			"      $loc = $sub.val; }\n" +
			"    notset=~(SEMI | COMMA) any=. EOF ;\n" +
			"catch[RuntimeException ex] { throw ex; } finally { count++; }\n" +
			"item[int x] returns [int val]\n" +
			"  : {ok()}? ID { $val = $x + $start::a; $start::loc = 3; }\n" +
			"  | {ok()}?<fail='fixed msg'> INT { $val = 2; }\n" +
			"  | {ok()}?<fail={\"dyn \" + $x}> ('+' | '-' | '*') { $val = 3; } ;\n" +
			"expr : xs+=expr ',' xs+=expr # CommaList | a=expr op=('*' | '/') b=expr # MulDiv\n" +
			"  | '(' expr ')' # Parens | {_input.LA(1) == ID}? ID # GuardedId | INT # IntExpr ;\n" +
			"nongreedy : ID+? INT*? (SEMI | COMMA)?? EOF ;\n" +
			"SEMI:';' ; COMMA:',' ; ID:[a-zA-Z_][a-zA-Z0-9_]* ; INT:[0-9]+ ; WS:[ \\t\\r\\n]+ -> skip ;\n";
		File ksFile = writeUtf8(new File(tmp.newFolder("ks"), "KitchenSink.g4"), kitchenSink);
		assertCliByteIdenticalVsSt4(ksFile, false, "-package", "org.example.gen", "-listener", "-visitor");
		assertCliByteIdenticalVsSt4(ksFile, true, "-package", "org.example.gen", "-listener", "-visitor");

		String modeLex =
			"lexer grammar ModeLex;\nchannels { COMMENTS, DIRECTIVES }\n@header { /* lex hdr */ }\n" +
			"@members { int depth = 0; boolean pred() { return depth >= 0; } }\n" +
			"OPEN:'{' { depth++; } -> pushMode(INNER) ; ID:{pred()}? [a-z]+ ; CMT:'//' ~[\\r\\n]* -> channel(COMMENTS) ;\n" +
			"WS:[ \\t\\r\\n]+ -> skip ; mode INNER; CLOSE:'}' { depth--; } -> popMode ; WORD:[a-z0-9]+ ; IWS:[ \\t]+ -> skip ;\n";
		File lexFile = writeUtf8(new File(tmp.newFolder("ml"), "ModeLex.g4"), modeLex);
		assertCliByteIdenticalVsSt4(lexFile, false, "-package", "org.example.lex");
		File tokDir = tmp.newFolder("tokdir");
		runToolCli(lexFile, tokDir, false, false, "-package", "org.example.lex");

		File parFile = writeUtf8(new File(tmp.newFolder("mp"), "ModePar.g4"),
			"parser grammar ModePar;\noptions { tokenVocab = ModeLex; contextSuperClass = org.antlr.v4.runtime.ParserRuleContext; }\n" +
			"doc : (ID | OPEN WORD* CLOSE)+ EOF ;\n");
		assertCliByteIdenticalVsSt4(parFile, false, "-lib", tokDir.getAbsolutePath(), "-listener", "-visitor");
		assertCliByteIdenticalVsSt4(parFile, true, "-lib", tokDir.getAbsolutePath(), "-listener", "-visitor");
	}

	@Test
	public void testLl1OptionalSwitchLegacyAndIntermediateFlagMatrices() throws Exception {
		String optSwitch = "grammar OptSwitch;\ns : (A | B | C | D)? (A B | C D | E F | G H)? EOF ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d'; E:'e'; F:'f'; G:'g'; H:'h';\n";
		Set<TargetFlag> noCompactCtrl = EnumSet.allOf(TargetFlag.class);
		noCompactCtrl.remove(TargetFlag.COMPACT_CONTROL_FLOW);
		noCompactCtrl.remove(TargetFlag.COMPACT_SYNC_LA);
		verifyParserMatrix(optSwitch, noCompactCtrl, false, false, false, 72, true);
		verifyParserMatrix(optSwitch, ALL_FLAGS, false, false, false, 220, true);

		// All legacy flags disabled
		verifyParserMatrix(MEGA_PARSER_GRAMMAR, NO_FLAGS, true, true, false, 72, false);
		verifyParserMatrix(MEGA_PARSER_GRAMMAR, NO_FLAGS, false, false, false, 72, false);
		verifyParserMatrix(MEGA_PARSER_GRAMMAR, NO_FLAGS, true, true, true, 72, false);
		verifyLexerMatrix(MEGA_LEXER_GRAMMAR, NO_FLAGS, 72, false);

		// Intermediate flag sets hitting every middle-tier emitter branch
		Set<TargetFlag> mid1 = EnumSet.of(
			TargetFlag.COMPACT_CONTEXT_CLASSES, TargetFlag.COMPACT_METADATA_TABLES, TargetFlag.COMPACT_BITMASK_TESTS,
			TargetFlag.FUSED_STATE_MATCH, TargetFlag.COMPACT_ALT_BLOCKS, TargetFlag.DEFERRED_ALT_BLOCK_CONTEXT,
			TargetFlag.DEFERRED_CHOICE_SYNC, TargetFlag.COMPACT_TWO_ALT_SWITCH, TargetFlag.COMPACT_SINGLE_TOKEN_STAR_LOOP,
			TargetFlag.COMPACT_SINGLE_TOKEN_OPT, TargetFlag.COMPACT_LL1_ALT_TESTS, TargetFlag.VERIFIED_LL1_CONSUME);
		Set<TargetFlag> mid2 = EnumSet.of(
			TargetFlag.COMPACT_CONTROL_FLOW, TargetFlag.COMPACT_CONTEXT_CLASSES, TargetFlag.COMPACT_METADATA_TABLES,
			TargetFlag.COMPACT_BITMASK_TESTS, TargetFlag.DEFERRED_ALT_BLOCK_CONTEXT, TargetFlag.DEFERRED_CHOICE_SYNC,
			TargetFlag.COMPACT_LL1_ALT_TESTS, TargetFlag.COMPACT_SYNC_LA, TargetFlag.COMPACT_TWO_ALT_SWITCH,
			TargetFlag.COMPACT_ALT_BLOCKS, TargetFlag.COMPACT_RULE_ENTRY, TargetFlag.FUSED_STATE_MATCH);
		Set<TargetFlag> mid3 = EnumSet.of(
			TargetFlag.COMPACT_METADATA_TABLES, TargetFlag.COMPACT_BITMASK_TESTS, TargetFlag.DEFERRED_ALT_BLOCK_CONTEXT,
			TargetFlag.FUSED_DEFERRED_ALT_ENTRY, TargetFlag.DEFERRED_CHOICE_SYNC, TargetFlag.COMPACT_LL1_ALT_TESTS,
			TargetFlag.COMPACT_SYNC_LA, TargetFlag.COMPACT_TWO_ALT_SWITCH, TargetFlag.COMPACT_RULE_ENTRY,
			TargetFlag.FUSED_STATE_MATCH, TargetFlag.FAST_LEFT_RECURSIVE_RULE, TargetFlag.DIRECT_PRECEDENCE_CHECK,
			TargetFlag.DIRECT_PRECEDENCE_SWITCH);

		verifyParserMatrix(MEGA_PARSER_GRAMMAR, mid1, true, false, false, 72, false);
		verifyParserMatrix(MEGA_PARSER_GRAMMAR, mid1, false, false, false, 72, false);
		verifyParserMatrix(MEGA_PARSER_GRAMMAR, mid2, true, true, false, 220, false);
		verifyParserMatrix(MEGA_PARSER_GRAMMAR, mid2, false, false, false, 220, false);
		verifyParserMatrix(MEGA_PARSER_GRAMMAR, mid3, true, true, false, 72, false);
		verifyParserMatrix(MEGA_PARSER_GRAMMAR, mid3, false, false, false, 72, false);
	}

	@Test
	public void testMultiSegmentAtnSuperClassLexerVariantsAndHighTokenBitsetShift() throws Exception {
		String segG = "grammar SegG; s : (A | B | C | D)+ EOF ; A:'a'; B:'b'; C:'c'; D:'d';";
		verifySegmentLimit(segG, ALL_FLAGS, 12, true, false);
		verifySegmentLimit(segG, NO_FLAGS, 12, false, true);
		Set<TargetFlag> legacySingleSeg = EnumSet.allOf(TargetFlag.class);
		legacySingleSeg.remove(TargetFlag.EXACT_UTF8_ATN_SEGMENTS);
		verifySegmentLimit(segG, legacySingleSeg, 65535 / 3, true, false);

		String[] lexVariants = {
			"lexer grammar PlainLex; options { superClass = org.antlr.v4.runtime.Lexer; } A:'a'; B:'b';",
			"lexer grammar ActOnlyLex; @members { int x; } A:'a' { x = 1; }; B:'b' {\n x = 2;\n x = 3;\n};",
			"lexer grammar PredOnlyLex; @members { boolean p() { return true; } } A:{p()}? 'a'; B:{p()}? 'b';"
		};
		for (String lex : lexVariants) {
			verifyLexerMatrix(lex, ALL_FLAGS, 220, true);
			verifyLexerMatrix(lex, NO_FLAGS, 72, false);
		}

		String simpleParser = "grammar PlainPar; options { superClass = org.antlr.v4.runtime.Parser; } s : A ; A:'a';";
		verifyParserMatrix(simpleParser, ALL_FLAGS, false, false, false, 220, true);
		verifyParserMatrix(simpleParser, ALL_FLAGS, false, false, true, 220, true);
		verifyParserMatrix(simpleParser, NO_FLAGS, false, false, false, 72, false);
		verifyParserMatrix(simpleParser, NO_FLAGS, false, false, true, 72, false);

		// > 64 token types forces non-zero TestSetInline.Bitset.shift in compact, legacy, and fused-no-compact-mask paths
		StringBuilder big = new StringBuilder("grammar BigToks;\ns : (T65 | T66 | T67 | T68) (T65 | T66 | T67 | T68)* (T65 | T66 | T67 | T68)? EOF ;\n");
		for (int i = 1; i <= 70; i++) big.append('T').append(i).append(" : 'k").append(i).append("' ;\n");
		String gText = big.toString();
		verifyParserMatrix(gText, ALL_FLAGS, false, false, false, 220, true);
		verifyParserMatrix(gText, NO_FLAGS, false, false, false, 72, false);
		Set<TargetFlag> fusedNoCompactMask = EnumSet.of(
			TargetFlag.FUSED_STATE_MATCH, TargetFlag.COMPACT_CONTROL_FLOW,
			TargetFlag.COMPACT_ALT_BLOCKS, TargetFlag.COMPACT_METADATA_TABLES);
		verifyParserMatrix(gText, fusedNoCompactMask, false, false, false, 220, false);
	}

	@Test
	public void testEligibilityGuardsAndUnicodeDataPropertyCache() throws Throwable {
		final Grammar g = buildGrammar("grammar GuardG; s : 'a' ;", true, true, false);
		final CodeGenerator baseGen = new CodeGenerator(g);
		withSt4DebugFlags(false, false, () -> {
			assertFalse(DirectJavaCodeEmitter.isEligible(null));
			assertTrue(DirectJavaCodeEmitter.isEligible(baseGen));
			withSt4DebugFlags(true, false, () -> assertFalse(DirectJavaCodeEmitter.isEligible(baseGen)));
			withSt4DebugFlags(false, true, () -> assertFalse(DirectJavaCodeEmitter.isEligible(baseGen)));
			g.tool.launch_ST_inspector = true;
			try { assertFalse(DirectJavaCodeEmitter.isEligible(baseGen)); }
			finally { g.tool.launch_ST_inspector = false; }

			assertFalse(DirectJavaCodeEmitter.isEligible(new CodeGenerator(g) { }));
			assertFalse(DirectJavaCodeEmitter.isEligible(new CodeGenerator(null, g, "Java")));
			assertFalse(DirectJavaCodeEmitter.isEligible(new CodeGenerator(g) {
				@Override public Target getTarget() { return null; }
			}));
			assertFalse(DirectJavaCodeEmitter.isEligible(new CodeGenerator(g) {
				private final JavaTarget custom = new JavaTarget(this) {
					@Override public boolean wantsBaseListener() { return false; }
					@Override public boolean wantsBaseVisitor() { return false; }
				};
				@Override public Target getTarget() { return custom; }
			}));
		});

		// UnicodeData warm-hit & lazy missingCache
		IntervalSet lu = UnicodeData.getPropertyCodePoints("Lu");
		assertNotNull(lu);
		assertSame(lu, UnicodeData.getPropertyCodePoints("Lu"));
		assertSame(lu, UnicodeData.getPropertyCodePoints("lu"));
		for (String missing : new String[]{null, "", "Iter3UnknownProp_ABC", "Iter3UnknownProp_ABC",
			"iter3unknownprop_abc", "NonAscii_\u00F1", "NonAscii_\u00F1"}) {
			assertNull(UnicodeData.getPropertyCodePoints(missing));
		}
	}

	private void verifySegmentLimit(String grammarText, final Set<TargetFlag> flags, final int segLimit,
									boolean strictBytes, boolean expectMultiSeg) throws Exception {
		Grammar g = buildGrammar(grammarText, false, false, false);
		CodeGenerator gen = configurableGen(g, flags, segLimit);
		int width = flags.contains(TargetFlag.COMPACT_CONTROL_FLOW) ? 220 : 72;
		String direct = checkModelParity(gen, SourceType.SOURCE, width, strictBytes);
		checkModelParity(gen, SourceType.SOURCE_DFA, width, strictBytes);
		if (expectMultiSeg) {
			assertTrue(direct.contains("_serializedATNSegment0") && direct.contains("_serializedATNSegment1"));
		}
	}

	private void verifyParserMatrix(String grammarText, Set<TargetFlag> flags, boolean genListener,
									boolean genVisitor, boolean split, int lineWidth, boolean strictBytes) throws Exception {
		Grammar g = buildGrammar(grammarText, genListener, genVisitor, split);
		CodeGenerator gen = configurableGen(g, flags, -1);
		if (split) {
			checkModelParity(gen, SourceType.SOURCE_DFA, lineWidth, strictBytes);
			checkModelParity(gen, SourceType.SOURCE_CONTEXTS, lineWidth, strictBytes);
			checkModelParity(gen, SourceType.SOURCE_LEAN, lineWidth, strictBytes);
		}
		else {
			checkModelParity(gen, SourceType.SOURCE, lineWidth, strictBytes);
		}
		if (genListener) {
			assertListenerVisitorParity(gen, "listener", lineWidth);
			assertListenerVisitorParity(gen, "baseListener", lineWidth);
		}
		if (genVisitor) {
			assertListenerVisitorParity(gen, "visitor", lineWidth);
			assertListenerVisitorParity(gen, "baseVisitor", lineWidth);
		}
	}

	private void verifyLexerMatrix(String grammarText, Set<TargetFlag> flags, int lineWidth, boolean strictBytes) throws Exception {
		Grammar g = buildGrammar(grammarText, false, false, false);
		CodeGenerator gen = configurableGen(g, flags, -1);
		LexerFile st4Model = (LexerFile) createController(gen, false).buildLexerOutputModel(false);
		LexerFile dirModel = (LexerFile) createController(gen, true).buildLexerOutputModel(false);
		assertOutputParity("Lexer flags=" + flags, renderSt4(gen, st4Model, SourceType.SOURCE, lineWidth),
			DirectJavaCodeEmitter.renderToString(dirModel, SourceType.SOURCE, lineWidth), strictBytes);
	}

	private String checkModelParity(CodeGenerator gen, SourceType sourceType, int lineWidth, boolean strictBytes) throws Exception {
		OutputModelController st4Ctrl = createController(gen, false);
		OutputModelObject st4Model = sourceType.isSplitParserType()
			? st4Ctrl.buildParserOutputModel(sourceType) : st4Ctrl.buildParserOutputModel(false);
		OutputModelController dirCtrl = createController(gen, true);
		OutputModelObject dirModel = sourceType.isSplitParserType()
			? dirCtrl.buildParserOutputModel(sourceType) : dirCtrl.buildParserOutputModel(false);
		String dirOut = DirectJavaCodeEmitter.renderToString(dirModel, sourceType, lineWidth);
		assertOutputParity("Parser " + sourceType, renderSt4(gen, st4Model, sourceType, lineWidth), dirOut, strictBytes);
		assertFalse(dirOut.isEmpty());
		return dirOut;
	}

	private void assertListenerVisitorParity(CodeGenerator gen, String kind, int lineWidth) throws Exception {
		OutputModelController st4Ctrl = createController(gen, false), dirCtrl = createController(gen, true);
		OutputModelObject st4Model, dirModel;
		if ("listener".equals(kind)) {
			st4Model = st4Ctrl.buildListenerOutputModel(false);
			dirModel = dirCtrl.buildListenerOutputModel(false);
			assertTrue(dirModel instanceof ListenerFile);
		}
		else if ("baseListener".equals(kind)) {
			st4Model = st4Ctrl.buildBaseListenerOutputModel(false);
			dirModel = dirCtrl.buildBaseListenerOutputModel(false);
			assertTrue(dirModel instanceof BaseListenerFile);
		}
		else if ("visitor".equals(kind)) {
			st4Model = st4Ctrl.buildVisitorOutputModel(false);
			dirModel = dirCtrl.buildVisitorOutputModel(false);
			assertTrue(dirModel instanceof VisitorFile);
		}
		else {
			st4Model = st4Ctrl.buildBaseVisitorOutputModel(false);
			dirModel = dirCtrl.buildBaseVisitorOutputModel(false);
			assertTrue(dirModel instanceof BaseVisitorFile);
		}
		assertEquals("Mismatch (" + kind + ")", renderSt4(gen, st4Model, SourceType.SOURCE, lineWidth),
			DirectJavaCodeEmitter.renderToString(dirModel, SourceType.SOURCE, lineWidth));
	}

	private void assertCliByteIdenticalVsSt4(File gFile, boolean split, String... extraArgs) throws Throwable {
		File st4Dir = tmp.newFolder("st4_" + (split ? "s_" : "m_") + gFile.getName());
		File dirDir = tmp.newFolder("dir_" + (split ? "s_" : "m_") + gFile.getName());
		runToolCli(gFile, st4Dir, true, split, extraArgs);
		runToolCli(gFile, dirDir, false, split, extraArgs);
		Map<String, String> expected = readDirFiles(st4Dir), actual = readDirFiles(dirDir);
		assertEquals(expected.keySet(), actual.keySet());
		for (Map.Entry<String, String> e : expected.entrySet()) {
			assertEquals("Byte diff in " + e.getKey() + " (split=" + split + ")", e.getValue(), actual.get(e.getKey()));
		}
	}

	private static void runToolCli(final File gFile, final File outDir, boolean forceSt4,
								   final boolean split, final String... extraArgs) throws Throwable {
		withSt4DebugFlags(forceSt4, false, () -> {
			String[] args = new String[extraArgs.length + (split ? 4 : 3)];
			int i = 0;
			args[i++] = "-o";
			args[i++] = outDir.getAbsolutePath();
			if (split) args[i++] = "-split-parser";
			for (String a : extraArgs) args[i++] = a;
			args[i] = gFile.getAbsolutePath();
			Tool tool = new Tool(args);
			tool.processGrammarsOnCommandLine();
			assertEquals(0, tool.getNumErrors());
		});
	}

	private static Map<String, String> readDirFiles(File dir) throws Exception {
		Map<String, String> map = new TreeMap<String, String>();
		File[] files = dir.listFiles();
		assertNotNull(files);
		Arrays.sort(files);
		for (File f : files) if (f.isFile()) map.put(f.getName(), readUtf8(f));
		return map;
	}

	private static CodeGenerator configurableGen(Grammar g, final Set<TargetFlag> flags, final int segLimit) {
		final ConfigurableJavaTarget[] holder = new ConfigurableJavaTarget[1];
		return new CodeGenerator(g) {
			@Override public Target getTarget() {
				if (holder[0] == null) {
					holder[0] = ConfigurableJavaTarget.fromSet(this, flags, segLimit)
						.set(TargetFlag.SPLIT_PARSER, true)
						.set(TargetFlag.OVERLOADED_METHODS, true);
				}
				return holder[0];
			}
		};
	}

	private static void assertOutputParity(String label, String st4Out, String dirOut, boolean strictBytes) {
		if (strictBytes) assertEquals(label, st4Out, dirOut);
		else assertEquals(label, normalizeTokens(st4Out), normalizeTokens(dirOut));
	}

	private static String normalizeTokens(String s) {
		return s.replaceAll("\\s+", " ").replaceAll("\\s*([{}();,])\\s*", "$1").trim();
	}
}
