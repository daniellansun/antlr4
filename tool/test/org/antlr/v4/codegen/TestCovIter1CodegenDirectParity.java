/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.BaseListenerFile;
import org.antlr.v4.codegen.model.BaseVisitorFile;
import org.antlr.v4.codegen.model.LexerFile;
import org.antlr.v4.codegen.model.ListenerFile;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.VisitorFile;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.tool.Grammar;
import org.junit.Test;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STWriter;

import java.io.IOException;
import java.io.StringWriter;
import java.util.EnumSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Exhaustive differential parity tests comparing {@link DirectJavaCodeEmitter}
 * against StringTemplate 4 ({@code Java.stg} and {@code JavaSplitParser.stg})
 * across default and legacy {@link JavaTarget} opt-in flag matrices, monolithic
 * and split-parser views, listener/visitor modes, left-recursive rules,
 * outer-alt entry strategies, bitmask/action/sempred dispatch, and
 * multi-segment serialized ATNs.
 */
public class TestCovIter1CodegenDirectParity {

	private enum Flag {
		COMPACT_SINGLE_TOKEN_STAR,
		COMPACT_LL1_ALT_TESTS,
		FLAT_ACTION_AND_SEMPRED,
		COMPACT_METADATA_TABLES,
		COMPACT_CONTEXT_CLASSES,
		DEFERRED_ALT_BLOCK_CONTEXT,
		FUSED_STATE_MATCH,
		COMPACT_SINGLE_TOKEN_OPT,
		EXACT_UTF8_ATN_SEGMENTS,
		COMPACT_ALT_BLOCKS,
		COMPACT_RULE_ENTRY,
		VERIFIED_LL1_CONSUME,
		COMPACT_SYNC_LA,
		COMPACT_BITMASK_TESTS,
		COMPACT_TWO_ALT_SWITCH,
		FUSED_DEFERRED_ALT_ENTRY,
		DEFERRED_CHOICE_SYNC,
		DIRECT_PRECEDENCE_CHECK,
		COMPACT_LISTENER_VISITOR,
		COMPACT_CONTROL_FLOW,
		FAST_LEFT_RECURSIVE,
		DIRECT_PRECEDENCE_SWITCH
	}

	private static final String COMPREHENSIVE_PARSER_GRAMMAR =
		"grammar MegaMatrix;\n" +
		"options { TokenLabelType = CommonToken; contextSuperClass = org.antlr.v4.runtime.ParserRuleContext; }\n" +
		"@header { /* header */ }\n" +
		"@members { int m = 0; boolean chk() { return true; } }\n" +
		"entry[int p1, String p2] returns [int res] locals [int loc1 = 0, int loc2 = 1]\n" +
		"@init { $loc1 = $p1; }\n" +
		"@after { $res = $loc1 + $loc2; }\n" +
		"  : a=ID b+=INT+ (c=SEMI | d=COMMA) op=('+' | '-' | '*' | '/')\n" +
		"    notTok=~(SEMI | COMMA | PLUS | MINUS) wd=. ll1Choice ll1Labeled\n" +
		"    nonLl1Choice nonLl1Labeled singleLabeled singleUnlabeled\n" +
		"    optMulti optSingle starMulti plusMulti plusNonGreedy\n" +
		"    exprBase exprLabeled exprWithCatch exprWithRetLocals predRule\n" +
		"    EOF\n" +
		"  ;\n" +
		"catch[IllegalArgumentException ex1] { throw ex1; }\n" +
		"catch[RuntimeException ex2] { throw ex2; }\n" +
		"finally { m++; }\n" +
		"ll1Choice\n" +
		"  : ID\n" +
		"  | INT\n" +
		"  | SEMI\n" +
		"  | COMMA\n" +
		"  | PLUS\n" +
		"  | MINUS\n" +
		"  ;\n" +
		"ll1Labeled\n" +
		"  : t=ID     # Ll1Id\n" +
		"  | t=INT    # Ll1Int\n" +
		"  | t=SEMI   # Ll1Semi\n" +
		"  | t=COMMA  # Ll1Comma\n" +
		"  ;\n" +
		"ll1BigBitset\n" +
		"  : (ID | INT | SEMI | COMMA)\n" +
		"  | (PLUS | MINUS | STAR | SLASH)\n" +
		"  ;\n" +
		"nonLl1Choice\n" +
		"  : ID ID SEMI\n" +
		"  | ID ID COMMA\n" +
		"  | ID ID PLUS\n" +
		"  ;\n" +
		"nonLl1TwoAlt\n" +
		"  : ID SEMI\n" +
		"  | ID COMMA\n" +
		"  ;\n" +
		"nonLl1Labeled\n" +
		"  : x=ID SEMI  # NL1\n" +
		"  | x=ID COMMA # NL2\n" +
		"  ;\n" +
		"nonLl1LabeledThree\n" +
		"  : x=ID SEMI  # NLT1\n" +
		"  | x=ID COMMA # NLT2\n" +
		"  | x=ID PLUS  # NLT3\n" +
		"  ;\n" +
		"nonLl1CatchFinally\n" +
		"  : ID SEMI\n" +
		"  | ID COMMA\n" +
		"  ;\n" +
		"catch[RuntimeException e] { throw e; }\n" +
		"finally { m++; }\n" +
		"nonLl1NoCatchFinally\n" +
		"  : ID SEMI\n" +
		"  | ID COMMA\n" +
		"  ;\n" +
		"finally { m++; }\n" +
		"singleLabeled\n" +
		"  : ID # OnlyAlt\n" +
		"  ;\n" +
		"singleUnlabeled\n" +
		"  : INT\n" +
		"  ;\n" +
		"optMulti\n" +
		"  : (ID SEMI | ID COMMA)?\n" +
		"    (ID SEMI | ID COMMA)??\n" +
		"    (ID SEMI)?\n" +
		"    (ID SEMI)??\n" +
		"    EOF\n" +
		"  ;\n" +
		"optSingle\n" +
		"  : ID? (ID | INT)? (SEMI | COMMA | PLUS)? EOF\n" +
		"  ;\n" +
		"starMulti\n" +
		"  : ID* (ID | INT | SEMI)* (ID SEMI | ID COMMA)* (ID SEMI)* (ID SEMI)*? EOF\n" +
		"  ;\n" +
		"plusMulti\n" +
		"  : ID+ (ID | INT | SEMI)+ (ID SEMI | ID COMMA)+ (ID SEMI)+ EOF\n" +
		"  ;\n" +
		"plusNonGreedy\n" +
		"  : (ID SEMI | ID COMMA)+? (ID SEMI)+? EOF\n" +
		"  ;\n" +
		"exprBase\n" +
		"  : exprBase ('*' | '/') exprBase\n" +
		"  | exprBase ('+' | '-') exprBase\n" +
		"  | ID\n" +
		"  | INT\n" +
		"  ;\n" +
		"exprLabeled\n" +
		"  : a=exprLabeled op=('*' | '/') b=exprLabeled  # MulOp\n" +
		"  | a=exprLabeled op=('+' | '-') b=exprLabeled  # AddOp\n" +
		"  | '(' exprLabeled ')'                         # GroupExpr\n" +
		"  | ID                                          # VarExpr\n" +
		"  | INT                                         # LitExpr\n" +
		"  ;\n" +
		"exprWithCatch\n" +
		"  : exprWithCatch '+' exprWithCatch\n" +
		"  | ID\n" +
		"  ;\n" +
		"catch[IllegalStateException e1] { throw e1; }\n" +
		"catch[RuntimeException e2] { throw e2; }\n" +
		"finally { m++; }\n" +
		"exprWithFinally\n" +
		"  : exprWithFinally '+' exprWithFinally\n" +
		"  | ID\n" +
		"  ;\n" +
		"finally { m++; }\n" +
		"exprWithRetLocals returns [int v] locals [int z = 2]\n" +
		"  : a=exprWithRetLocals '+' b=exprWithRetLocals { $v = $z; }\n" +
		"  | ID { $v = 1; }\n" +
		"  ;\n" +
		"exprNonLl1Primary\n" +
		"  : exprNonLl1Primary '+' exprNonLl1Primary # LrAdd\n" +
		"  | ID SEMI                                 # LrIdSemi\n" +
		"  | ID COMMA                                # LrIdComma\n" +
		"  ;\n" +
		"predRule\n" +
		"  : {chk()}? ID\n" +
		"  | {chk()}?<fail='bad'> INT\n" +
		"  | {_input.LA(1) == SEMI}? SEMI\n" +
		"  ;\n" +
		"labeledBlock\n" +
		"  : x=(ID | INT) y+=(SEMI | COMMA)\n" +
		"  ;\n" +
		"PLUS  : '+' ;\n" +
		"MINUS : '-' ;\n" +
		"STAR  : '*' ;\n" +
		"SLASH : '/' ;\n" +
		"SEMI  : ';' ;\n" +
		"COMMA : ',' ;\n" +
		"LPAREN: '(' ;\n" +
		"RPAREN: ')' ;\n" +
		"ID    : [a-zA-Z_][a-zA-Z0-9_]* ;\n" +
		"INT   : [0-9]+ ;\n" +
		"WS    : [ \\t\\r\\n]+ -> skip ;\n";

	private static final String COMPREHENSIVE_LEXER_GRAMMAR =
		"lexer grammar MegaLex;\n" +
		"channels { CH_A, CH_B }\n" +
		"@header { /* lex hdr */ }\n" +
		"@members { int n = 0; boolean ok() { return n >= 0; } }\n" +
		"A : 'a' { n++; } ;\n" +
		"B : 'b' {\n" +
		"    n += 2;\n" +
		"    n -= 1;\n" +
		"  } ;\n" +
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
	public void testAllDefaultJavaFlagsByteForByteParityMonolithicAndSplit() throws Exception {
		Set<Flag> all = EnumSet.allOf(Flag.class);
		verifyParserMatrix(COMPREHENSIVE_PARSER_GRAMMAR, all, true, true, false, 220, true);
		verifyParserMatrix(COMPREHENSIVE_PARSER_GRAMMAR, all, false, false, false, 220, true);
		verifyParserMatrix(COMPREHENSIVE_PARSER_GRAMMAR, all, true, true, true, 220, true);
		verifyLexerMatrix(COMPREHENSIVE_LEXER_GRAMMAR, all, 220, true);
	}

	@Test
	public void testLl1OptionalSwitchBlockDefaultAndLegacyModes() throws Exception {
		// Exercises DirectJavaChoiceEmitter.emitLL1OptionalBlock switch arms
		// (both compact and non-compact control flow and syncLa modes).
		String optSwitchGrammar =
			"grammar OptSwitch;\n" +
			"s : (A | B | C | D)? (A B | C D | E F | G H)? EOF ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ; E : 'e' ; F : 'f' ; G : 'g' ; H : 'h' ;\n";
		// Non-compact control flow also matches ST4 byte-for-byte on LL1OptionalBlock switch.
		Set<Flag> allButCompactCtrl = EnumSet.allOf(Flag.class);
		allButCompactCtrl.remove(Flag.COMPACT_CONTROL_FLOW);
		allButCompactCtrl.remove(Flag.COMPACT_SYNC_LA);
		verifyParserMatrix(optSwitchGrammar, allButCompactCtrl, false, false, false, 72, true);

		// Compact control flow (default JavaTarget): strict 0-byte parity with ST4 after DirectJavaChoiceEmitter:190 fix.
		Set<Flag> all = EnumSet.allOf(Flag.class);
		verifyParserMatrix(optSwitchGrammar, all, false, false, false, 220, true);
	}

	@Test
	public void testAllLegacyFlagsDisabledNormalizedParityMonolithicAndSplit() throws Exception {
		// All opt-in flags disabled: exercises every legacy non-compact branch across all DirectJava* emitters.
		Set<Flag> none = EnumSet.noneOf(Flag.class);
		verifyParserMatrix(COMPREHENSIVE_PARSER_GRAMMAR, none, true, true, false, 72, false);
		verifyParserMatrix(COMPREHENSIVE_PARSER_GRAMMAR, none, false, false, false, 72, false);
		verifyParserMatrix(COMPREHENSIVE_PARSER_GRAMMAR, none, true, true, true, 72, false);
		verifyLexerMatrix(COMPREHENSIVE_LEXER_GRAMMAR, none, 72, false);
	}

	@Test
	public void testIntermediateFlagMatricesCoverAllMiddleBranches() throws Exception {
		// 1. compactContextClasses=true, compactControlFlow=false, fusedStateMatch=true,
		//    compactAltBlocks=true, deferredAltBlockContext=true, fusedDeferredAltEntry=false
		Set<Flag> mid1 = EnumSet.of(
			Flag.COMPACT_CONTEXT_CLASSES,
			Flag.COMPACT_METADATA_TABLES,
			Flag.COMPACT_BITMASK_TESTS,
			Flag.FUSED_STATE_MATCH,
			Flag.COMPACT_ALT_BLOCKS,
			Flag.DEFERRED_ALT_BLOCK_CONTEXT,
			Flag.DEFERRED_CHOICE_SYNC,
			Flag.COMPACT_TWO_ALT_SWITCH,
			Flag.COMPACT_SINGLE_TOKEN_STAR,
			Flag.COMPACT_SINGLE_TOKEN_OPT,
			Flag.COMPACT_LL1_ALT_TESTS,
			Flag.VERIFIED_LL1_CONSUME
		);
		verifyParserMatrix(COMPREHENSIVE_PARSER_GRAMMAR, mid1, true, false, false, 72, false);
		verifyParserMatrix(COMPREHENSIVE_PARSER_GRAMMAR, mid1, false, false, false, 72, false);

		// 2. deferredAltBlockContext=true + compactControlFlow=true + fusedDeferredAltEntry=false
		//    -> DEFERRED_ALT_LABELED_TERNARY, DEFERRED_SYNC_LEGACY, non-fused compact catch in DirectJavaRuleEmitter
		Set<Flag> mid2 = EnumSet.of(
			Flag.COMPACT_CONTROL_FLOW,
			Flag.COMPACT_CONTEXT_CLASSES,
			Flag.COMPACT_METADATA_TABLES,
			Flag.COMPACT_BITMASK_TESTS,
			Flag.DEFERRED_ALT_BLOCK_CONTEXT,
			Flag.DEFERRED_CHOICE_SYNC,
			Flag.COMPACT_LL1_ALT_TESTS,
			Flag.COMPACT_SYNC_LA,
			Flag.COMPACT_TWO_ALT_SWITCH,
			Flag.COMPACT_ALT_BLOCKS,
			Flag.COMPACT_RULE_ENTRY,
			Flag.FUSED_STATE_MATCH
		);
		verifyParserMatrix(COMPREHENSIVE_PARSER_GRAMMAR, mid2, true, true, false, 220, false);
		verifyParserMatrix(COMPREHENSIVE_PARSER_GRAMMAR, mid2, false, false, false, 220, false);

		// 3. fusedDeferredAltEntry=true + compactControlFlow=false + deferredChoiceSync=true
		//    -> DEFERRED_SYNC_LABELED_FUSED, DEFERRED_SYNC_BASE_FUSED, DEFERRED_ALT_FUSED, non-compact fused catch
		Set<Flag> mid3 = EnumSet.of(
			Flag.COMPACT_METADATA_TABLES,
			Flag.COMPACT_BITMASK_TESTS,
			Flag.DEFERRED_ALT_BLOCK_CONTEXT,
			Flag.FUSED_DEFERRED_ALT_ENTRY,
			Flag.DEFERRED_CHOICE_SYNC,
			Flag.COMPACT_LL1_ALT_TESTS,
			Flag.COMPACT_SYNC_LA,
			Flag.COMPACT_TWO_ALT_SWITCH,
			Flag.COMPACT_RULE_ENTRY,
			Flag.FUSED_STATE_MATCH,
			Flag.FAST_LEFT_RECURSIVE,
			Flag.DIRECT_PRECEDENCE_CHECK,
			Flag.DIRECT_PRECEDENCE_SWITCH
		);
		verifyParserMatrix(COMPREHENSIVE_PARSER_GRAMMAR, mid3, true, true, false, 72, false);
		verifyParserMatrix(COMPREHENSIVE_PARSER_GRAMMAR, mid3, false, false, false, 72, false);
	}

	@Test
	public void testMultiSegmentSerializedAtnBothCompactAndLegacy() throws Exception {
		String smallGrammar =
			"grammar SegG;\n" +
			"s : (A | B | C | D)+ EOF ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ;\n";

		// Compact exact-UTF8 mode with default flags matches ST4 byte-for-byte
		verifySegmentLimit(smallGrammar, EnumSet.allOf(Flag.class), 12, true, false);

		// Legacy segment mode with small segmentLimit=12 splits _serializedATNSegment0 / _serializedATNSegment1
		verifySegmentLimit(smallGrammar, EnumSet.noneOf(Flag.class), 12, false, true);

		// Legacy single-segment mode (exactUtf8ATNSegments=false, large segmentLimit)
		Set<Flag> legacySingleSeg = EnumSet.allOf(Flag.class);
		legacySingleSeg.remove(Flag.EXACT_UTF8_ATN_SEGMENTS);
		verifySegmentLimit(smallGrammar, legacySingleSeg, 65535 / 3, true, false);
	}

	@Test
	public void testAbstractSuperClassAndSimpleLexerVariants() throws Exception {
		String simpleLex =
			"lexer grammar PlainLex;\n" +
			"options { superClass = org.antlr.v4.runtime.Lexer; }\n" +
			"A : 'a' ;\n" +
			"B : 'b' ;\n";
		verifyLexerMatrix(simpleLex, EnumSet.allOf(Flag.class), 220, true);
		verifyLexerMatrix(simpleLex, EnumSet.noneOf(Flag.class), 72, false);

		// Lexer with actions only (single-line and multi-line), no sempreds, no extra modes
		String actionOnlyLex =
			"lexer grammar ActOnlyLex;\n" +
			"@members { int x; }\n" +
			"A : 'a' { x = 1; } ;\n" +
			"B : 'b' {\n  x = 2;\n  x = 3;\n} ;\n";
		verifyLexerMatrix(actionOnlyLex, EnumSet.allOf(Flag.class), 220, true);
		verifyLexerMatrix(actionOnlyLex, EnumSet.noneOf(Flag.class), 72, false);

		// Lexer with sempreds only (no actions)
		String predOnlyLex =
			"lexer grammar PredOnlyLex;\n" +
			"@members { boolean p() { return true; } }\n" +
			"A : {p()}? 'a' ;\n" +
			"B : {p()}? 'b' ;\n";
		verifyLexerMatrix(predOnlyLex, EnumSet.allOf(Flag.class), 220, true);
		verifyLexerMatrix(predOnlyLex, EnumSet.noneOf(Flag.class), 72, false);

		// Parser with custom superClass and no sempreds
		String simpleParser =
			"grammar PlainPar;\n" +
			"options { superClass = org.antlr.v4.runtime.Parser; }\n" +
			"s : A ;\n" +
			"A : 'a' ;\n";
		verifyParserMatrix(simpleParser, EnumSet.allOf(Flag.class), false, false, false, 220, true);
		verifyParserMatrix(simpleParser, EnumSet.allOf(Flag.class), false, false, true, 220, true);
		verifyParserMatrix(simpleParser, EnumSet.noneOf(Flag.class), false, false, false, 72, false);
		verifyParserMatrix(simpleParser, EnumSet.noneOf(Flag.class), false, false, true, 72, false);
	}

	@Test
	public void testHighTokenIndexBitsetShiftNonZero() throws Exception {
		// > 64 token types forces TestSetInline.Bitset.shift != 0 in compact & legacy bitmask paths.
		StringBuilder sb = new StringBuilder();
		sb.append("grammar BigToks;\n");
		sb.append("s : (T65 | T66 | T67 | T68) (T65 | T66 | T67 | T68)* (T65 | T66 | T67 | T68)? EOF ;\n");
		for (int i = 1; i <= 70; i++) {
			sb.append("T").append(i).append(" : 'k").append(i).append("' ;\n");
		}
		String gText = sb.toString();
		// Default flags: strict 0-byte parity with ST4
		verifyParserMatrix(gText, EnumSet.allOf(Flag.class), false, false, false, 220, true);

		// Legacy non-compact bitmask + non-fused MatchSet
		verifyParserMatrix(gText, EnumSet.noneOf(Flag.class), false, false, false, 72, false);

		// Fused MatchSet + non-compact bitmask -> DirectJavaOpEmitter._matchSetMask shift loop (L245-250)
		Set<Flag> fusedNoCompactMask = EnumSet.of(
			Flag.FUSED_STATE_MATCH,
			Flag.COMPACT_CONTROL_FLOW,
			Flag.COMPACT_ALT_BLOCKS,
			Flag.COMPACT_METADATA_TABLES
		);
		verifyParserMatrix(gText, fusedNoCompactMask, false, false, false, 220, false);
	}

	private void verifySegmentLimit(String grammarText, Set<Flag> flags, final int segLimit,
									boolean strictBytes, boolean expectMultiSeg) throws Exception {
		Grammar g = buildProcessedGrammar(grammarText, false, false, false);
		ConfigurableJavaTarget[] holder = new ConfigurableJavaTarget[1];
		CodeGenerator gen = new CodeGenerator(g) {
			@Override
			public Target getTarget() {
				if (holder[0] == null) {
					holder[0] = new ConfigurableJavaTarget(this, flags, segLimit);
				}
				return holder[0];
			}
		};
		int width = flags.contains(Flag.COMPACT_CONTROL_FLOW) ? 220 : 72;
		String direct = checkModelParity(gen, SourceType.SOURCE, false, width, strictBytes,
			flags.contains(Flag.COMPACT_BITMASK_TESTS));
		checkModelParity(gen, SourceType.SOURCE_DFA, false, width, strictBytes,
			flags.contains(Flag.COMPACT_BITMASK_TESTS));
		if (expectMultiSeg) {
			assertTrue("Expected multi-segment ATN output", direct.contains("_serializedATNSegment0"));
			assertTrue("Expected second ATN segment", direct.contains("_serializedATNSegment1"));
		}
	}

	private void verifyParserMatrix(String grammarText, Set<Flag> flags,
									boolean genListener, boolean genVisitor,
									boolean split, int lineWidth, boolean strictBytes) throws Exception {
		Grammar g = buildProcessedGrammar(grammarText, genListener, genVisitor, split);
		ConfigurableJavaTarget[] holder = new ConfigurableJavaTarget[1];
		CodeGenerator gen = new CodeGenerator(g) {
			@Override
			public Target getTarget() {
				if (holder[0] == null) {
					holder[0] = new ConfigurableJavaTarget(this, flags, -1);
				}
				return holder[0];
			}
		};
		boolean compactMask = flags.contains(Flag.COMPACT_BITMASK_TESTS);

		if (split) {
			checkModelParity(gen, SourceType.SOURCE_DFA, false, lineWidth, strictBytes, compactMask);
			checkModelParity(gen, SourceType.SOURCE_CONTEXTS, false, lineWidth, strictBytes, compactMask);
			checkModelParity(gen, SourceType.SOURCE_LEAN, false, lineWidth, strictBytes, compactMask);
		}
		else {
			checkModelParity(gen, SourceType.SOURCE, false, lineWidth, strictBytes, compactMask);
		}

		if (genListener) {
			// Listener/BaseListener always match ST4 byte-for-byte in BOTH compact and non-compact modes!
			assertListenerVisitorParity(gen, "listener", lineWidth);
			assertListenerVisitorParity(gen, "baseListener", lineWidth);
		}
		if (genVisitor) {
			// Visitor/BaseVisitor always match ST4 byte-for-byte in BOTH compact and non-compact modes!
			assertListenerVisitorParity(gen, "visitor", lineWidth);
			assertListenerVisitorParity(gen, "baseVisitor", lineWidth);
		}
	}

	private void verifyLexerMatrix(String grammarText, Set<Flag> flags,
								   int lineWidth, boolean strictBytes) throws Exception {
		Grammar g = buildProcessedGrammar(grammarText, false, false, false);
		ConfigurableJavaTarget[] holder = new ConfigurableJavaTarget[1];
		CodeGenerator gen = new CodeGenerator(g) {
			@Override
			public Target getTarget() {
				if (holder[0] == null) {
					holder[0] = new ConfigurableJavaTarget(this, flags, -1);
				}
				return holder[0];
			}
		};

		OutputModelController st4Ctrl = createController(gen, false);
		LexerFile st4Model = (LexerFile) st4Ctrl.buildLexerOutputModel(false);
		String st4Out = renderSt4(gen, st4Model, SourceType.SOURCE, lineWidth);

		OutputModelController dirCtrl = createController(gen, true);
		LexerFile dirModel = (LexerFile) dirCtrl.buildLexerOutputModel(false);
		String dirOut = DirectJavaCodeEmitter.renderToString(dirModel, SourceType.SOURCE, lineWidth);

		if (strictBytes) {
			assertEquals("Lexer byte parity mismatch for flags=" + flags, st4Out, dirOut);
		}
		else {
			assertEquals("Lexer token-normalized parity mismatch for flags=" + flags,
				normalizeJavaTokens(st4Out), normalizeJavaTokens(dirOut));
		}
	}

	private String checkModelParity(CodeGenerator gen, SourceType sourceType,
									boolean header, int lineWidth,
									boolean strictBytes, boolean compactMask) throws Exception {
		OutputModelController st4Ctrl = createController(gen, false);
		OutputModelObject st4Model = sourceType.isSplitParserType()
			? st4Ctrl.buildParserOutputModel(sourceType)
			: st4Ctrl.buildParserOutputModel(header);
		String st4Out = renderSt4(gen, st4Model, sourceType, lineWidth);

		OutputModelController dirCtrl = createController(gen, true);
		OutputModelObject dirModel = sourceType.isSplitParserType()
			? dirCtrl.buildParserOutputModel(sourceType)
			: dirCtrl.buildParserOutputModel(header);
		String dirOut = DirectJavaCodeEmitter.renderToString(dirModel, sourceType, lineWidth);

		if (strictBytes) {
			assertEquals("Parser byte parity mismatch (" + sourceType + ")", st4Out, dirOut);
		}
		else {
			assertEquals("Parser token-normalized parity mismatch (" + sourceType + ")",
				normalizeJavaTokens(st4Out), normalizeJavaTokens(dirOut));
		}
		assertFalse("Rendered output must not be empty", dirOut.isEmpty());
		return dirOut;
	}

	private static String normalizeJavaTokens(String s) {
		return s.replaceAll("\\s+", " ")
			.replaceAll("\\s*([{}();,])\\s*", "$1")
			.trim();
	}

	private void assertListenerVisitorParity(CodeGenerator gen, String kind, int lineWidth) throws Exception {
		OutputModelController st4Ctrl = createController(gen, false);
		OutputModelController dirCtrl = createController(gen, true);
		OutputModelObject st4Model;
		OutputModelObject dirModel;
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
		String st4Out = renderSt4(gen, st4Model, SourceType.SOURCE, lineWidth);
		String dirOut = DirectJavaCodeEmitter.renderToString(dirModel, SourceType.SOURCE, lineWidth);
		assertEquals("Listener/Visitor byte parity mismatch (" + kind + ")", st4Out, dirOut);
	}

	private static OutputModelController createController(CodeGenerator gen, boolean directJavaMode) {
		OutputModelFactory factory = new ParserFactory(gen);
		OutputModelController controller = new OutputModelController(factory);
		controller.directJavaMode = directJavaMode;
		factory.setController(controller);
		return controller;
	}

	private static String renderSt4(CodeGenerator gen, OutputModelObject model,
									SourceType sourceType, int lineWidth) throws IOException {
		Target target = gen.getTarget();
		STGroup group = sourceType.isSplitParserType() ? target.getSplitTemplates() : target.getTemplates();
		OutputModelWalker walker = new OutputModelWalker(gen.tool, group);
		ST st = sourceType.isSplitParserType()
			? walker.walk(model, sourceType)
			: walker.walk(model, false);
		StringWriter sw = new StringWriter(4096);
		STWriter wr = new FastAutoIndentWriter(sw);
		wr.setLineWidth(lineWidth);
		st.write(wr);
		return sw.toString();
	}

	private static Grammar buildProcessedGrammar(String grammarText, boolean genListener,
												 boolean genVisitor, boolean split) throws Exception {
		Tool tool = new Tool();
		tool.gen_listener = genListener;
		tool.gen_visitor = genVisitor;
		tool.gen_split_parser = split;
		Grammar g = tool.createGrammar(tool.parseGrammarFromString(grammarText));
		g.fileName = g.name + ".g4";
		tool.process(g, false);
		assertEquals("Grammar processing errors for " + g.name, 0, tool.getNumErrors());
		return g;
	}

	private static final class ConfigurableJavaTarget extends JavaTarget {
		private final Set<Flag> flags;
		private final int customSegmentLimit;

		ConfigurableJavaTarget(CodeGenerator gen, Set<Flag> flags, int customSegmentLimit) {
			super(gen);
			this.flags = flags;
			this.customSegmentLimit = customSegmentLimit;
		}

		@Override public int getSerializedATNSegmentLimit() {
			return customSegmentLimit > 0 ? customSegmentLimit : super.getSerializedATNSegmentLimit();
		}
		@Override public boolean supportsCompactSingleTokenStarLoop() { return flags.contains(Flag.COMPACT_SINGLE_TOKEN_STAR); }
		@Override public boolean supportsCompactLL1AltTests() { return flags.contains(Flag.COMPACT_LL1_ALT_TESTS); }
		@Override public boolean supportsFlatActionAndSempredDispatch() { return flags.contains(Flag.FLAT_ACTION_AND_SEMPRED); }
		@Override public boolean supportsCompactMetadataTables() { return flags.contains(Flag.COMPACT_METADATA_TABLES); }
		@Override public boolean supportsCompactContextClasses() { return flags.contains(Flag.COMPACT_CONTEXT_CLASSES); }
		@Override public boolean supportsDeferredAltBlockContext() { return flags.contains(Flag.DEFERRED_ALT_BLOCK_CONTEXT); }
		@Override public boolean supportsFusedStateMatch() { return flags.contains(Flag.FUSED_STATE_MATCH); }
		@Override public boolean supportsCompactSingleTokenOpt() { return flags.contains(Flag.COMPACT_SINGLE_TOKEN_OPT); }
		@Override public boolean supportsExactUtf8ATNSegments() { return flags.contains(Flag.EXACT_UTF8_ATN_SEGMENTS); }
		@Override public boolean supportsCompactAltBlocks() { return flags.contains(Flag.COMPACT_ALT_BLOCKS); }
		@Override public boolean supportsCompactRuleEntry() { return flags.contains(Flag.COMPACT_RULE_ENTRY); }
		@Override public boolean supportsVerifiedLL1Consume() { return flags.contains(Flag.VERIFIED_LL1_CONSUME); }
		@Override public boolean supportsCompactSyncLa() { return flags.contains(Flag.COMPACT_SYNC_LA); }
		@Override public boolean supportsCompactBitmaskTests() { return flags.contains(Flag.COMPACT_BITMASK_TESTS); }
		@Override public boolean supportsCompactTwoAltSwitch() { return flags.contains(Flag.COMPACT_TWO_ALT_SWITCH); }
		@Override public boolean supportsFusedDeferredAltEntry() { return flags.contains(Flag.FUSED_DEFERRED_ALT_ENTRY); }
		@Override public boolean supportsDeferredChoiceSync() { return flags.contains(Flag.DEFERRED_CHOICE_SYNC); }
		@Override public boolean supportsDirectPrecedenceCheck() { return flags.contains(Flag.DIRECT_PRECEDENCE_CHECK); }
		@Override public boolean supportsCompactListenerAndVisitor() { return flags.contains(Flag.COMPACT_LISTENER_VISITOR); }
		@Override public boolean supportsCompactControlFlow() { return flags.contains(Flag.COMPACT_CONTROL_FLOW); }
		@Override public boolean supportsFastLeftRecursiveRule() { return flags.contains(Flag.FAST_LEFT_RECURSIVE); }
		@Override public boolean supportsDirectPrecedenceSwitch() { return flags.contains(Flag.DIRECT_PRECEDENCE_SWITCH); }
	}
}
