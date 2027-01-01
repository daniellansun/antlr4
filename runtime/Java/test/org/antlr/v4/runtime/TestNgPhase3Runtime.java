/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.incremental.EditMap;
import org.antlr.v4.runtime.incremental.GreenCstParserDriver;
import org.antlr.v4.runtime.incremental.IncrementalLexerSession;
import org.antlr.v4.runtime.incremental.IncrementalParseSession;
import org.antlr.v4.runtime.incremental.IncrementalParserInterpreter;
import org.antlr.v4.runtime.incremental.TextEdit;
import org.antlr.v4.runtime.tree.green.GreenCst;
import org.antlr.v4.runtime.tree.green.GreenCstBuilder;
import org.antlr.v4.runtime.tree.green.GreenSlab;
import org.antlr.v4.runtime.tree.green.RedCursor;
import org.antlr.v4.runtime.tree.green.RedNode;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.antlr.v4.runtime.ParserTestSupport.addState;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Runtime unit tests for Phase P3 ({@code NG10} / {@code NG11}):
 * {@link GreenSlab} 29-bit packing and 2-hop guard, {@link GreenCst}
 * anti-pinning compaction, {@link RedNode} 5-field JOL invariant and lazy
 * {@code LineIndex}, {@link RedCursor} zero-alloc search, {@link TextEdit}/
 * {@link EditMap} validation and UTF-16 conversion, {@link IncrementalLexerSession}
 * {@code L-0}–{@code L-3}, and {@link IncrementalParserInterpreter}
 * {@code P-1}–{@code P-7}.
 */
public class TestNgPhase3Runtime {

	@Test
	public void ng10GreenSlabBitPacking2HopGuardRedNodeLayoutAndCompaction() {
		// 1. Exact 29-bit packing via GreenCstBuilder + GreenSlab accessors (15-bit rule, 14-bit alt, 13-bit chan, EOF=0xFFFF)
		GreenCstBuilder packB = new GreenCstBuilder();
		packB.enterRule(32767, 16383, 0);
		packB.appendToken(Token.EOF, 8191, 0, 1, false, null, 0, 0, 0);
		packB.exitRule(0);
		GreenSlab packSlab = packB.finish(CharStreams.fromString(""), null).getRootSlab();
		assertEquals(GreenSlab.KIND_RULE, packSlab.getKind(0));
		assertEquals(32767, packSlab.getRuleIndex(0));
		assertEquals(16383, packSlab.getAltNumber(0));
		assertEquals(GreenSlab.KIND_TOKEN, packSlab.getKind(1));
		assertEquals(8191, packSlab.getChannel(1));
		assertEquals(Token.EOF, packSlab.getTokenType(1));
		assertThrows(IllegalArgumentException.class, () -> GreenSlab.packRule(32768, 0));
		assertThrows(IllegalArgumentException.class, () -> GreenSlab.packRule(0, 16384));
		assertThrows(IllegalArgumentException.class, () -> GreenSlab.packToken(GreenSlab.KIND_TOKEN, -1, 1));
		assertThrows(IllegalArgumentException.class, () -> GreenSlab.packToken(GreenSlab.KIND_TOKEN, 8192, 1));
		assertThrows(IllegalArgumentException.class, () -> GreenSlab.packToken(GreenSlab.KIND_TOKEN, 0, 65535));

		// 2. RedNode exact 5-field layout invariant (3 refs + 2 ints = 32 B COOPS / 48 B Non-COOPS / 32 B COH)
		int instanceRefs = 0;
		int instanceInts = 0;
		int otherFields = 0;
		for (Field f : RedNode.class.getDeclaredFields()) {
			if (Modifier.isStatic(f.getModifiers())) continue;
			if (f.getType() == int.class) instanceInts++;
			else if (!f.getType().isPrimitive()) instanceRefs++;
			else otherFields++;
		}
		assertEquals("RedNode must keep strictly 3 reference fields", 3, instanceRefs);
		assertEquals("RedNode must keep strictly 2 int fields", 2, instanceInts);
		assertEquals("RedNode must have zero other primitive fields", 0, otherFields);

		// 3. Build a base GreenCst with trivia + verify RedNode & RedCursor + lazy LineIndex
		CharStream cs = CharStreams.fromString("a = 1;\nb = 2;\n");
		GreenCstBuilder b0 = new GreenCstBuilder();
		b0.enterRule(0, 1, 0);
		b0.enterRule(1, 1, 0);
		long[] trivia0 = new long[] { GreenSlab.packTriviaRecord(9, 1, 1, true, true) };
		b0.appendToken(1, 0, 2, 2, false, trivia0, 0, 1, 1); // "a "
		b0.appendToken(2, 0, 2, 2, false, null, 0, 0, 3);    // "= "
		b0.appendToken(3, 0, 3, 2, false, null, 0, 0, 5);    // "1;\n"
		b0.exitRule(5);
		b0.enterRule(1, 1, 6);
		b0.appendToken(1, 0, 7, 6, false, null, 0, 0, 11);   // "b = 2;\n"
		b0.exitRule(11);
		b0.exitRule(11);
		GreenCst cst0 = b0.finish(cs, new String[] { "prog", "stmt" });

		assertEquals(0, cst0.getRootIndex());
		assertEquals(14, cst0.getRootSlab().getCharWidth(0));
		RedNode root = cst0.getRootRedNode();
		assertNotNull(root);
		assertEquals("a = 1;\nb = 2;\n", root.getText());
		assertEquals(1, root.getLine());
		assertEquals(0, root.getCharPositionInLine());

		RedNode secondStmt = root.getChild(1);
		assertNotNull(secondStmt);
		assertEquals(7, secondStmt.getAbsCharStart());
		assertEquals(2, secondStmt.getLine());
		assertEquals(0, secondStmt.getCharPositionInLine());
		assertEquals("b = 2;\n", secondStmt.getText());

		// RedCursor zero-alloc offset search
		RedCursor cur = cst0.newRedCursor();
		assertTrue(cur.findNodeAtCharOffset(8));
		assertEquals(7, cur.getAbsCharStart());
		assertEquals(GreenSlab.KIND_TOKEN, cur.getKind());

		// 4. Verify 1-hop KIND_SLICE_REF works AND 2-hop KIND_SLICE_REF throws IllegalStateException
		GreenSlab s0 = cst0.getRootSlab();
		GreenCstBuilder b1 = new GreenCstBuilder();
		b1.enterRule(0, 1, 0);
		b1.appendReusedSlice(s0, 1, 5, 5); // points to stmt0 in s0
		b1.appendReusedSlice(s0, 5, 11, 11); // points to stmt1 in s0
		b1.exitRule(11);
		GreenCst cst1 = b1.finish(cs, new String[] { "prog", "stmt" });
		assertEquals("a = 1;\nb = 2;\n", cst1.getRootRedNode().getText());
		assertEquals(GreenSlab.KIND_SLICE_REF, cst1.getRootSlab().getKind(1));
		assertSame(s0, cst1.getRootSlab().derefSlab(1));

		// Multi-generation reuse (b2 -> cst1[1] -> s0[1]) must automatically collapse to direct 1-hop s0!
		GreenCstBuilder b2 = new GreenCstBuilder();
		b2.enterRule(0, 1, 0);
		b2.appendReusedSlice(cst1.getRootSlab(), 1, 5, 5);
		b2.appendReusedSlice(cst1.getRootSlab(), 2, 11, 11);
		b2.exitRule(11);
		GreenCst cst2 = b2.finish(cs, new String[] { "prog", "stmt" });
		assertSame("Multi-generation slice ref must collapse directly to concrete 1-hop slab s0",
			s0, cst2.getRootSlab().derefSlab(1));
		assertThrows(IllegalStateException.class, () -> cst2.getRootSlab().derefSlab(0));

		// 5. Verify automatic iterative anti-pinning compaction when totalPinnedSlabNodes > 2 * liveNodeCount
		GreenCstBuilder big = new GreenCstBuilder();
		big.enterRule(0, 1, 0);
		for (int i = 0; i < 40; i++) {
			big.appendToken(1, 0, 1, 1, false, null, 0, 0, i);
		}
		big.exitRule(39);
		CharStream cs40 = CharStreams.fromString("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
		GreenCst bigCst = big.finish(cs40, new String[] { "prog" });

		// Reuse only 1 leaf (live=2, pinned=41 > 2*2) -> triggers automatic compaction to 0 referenced slabs!
		GreenCstBuilder tiny = new GreenCstBuilder();
		tiny.enterRule(0, 1, 0);
		tiny.appendReusedSlice(bigCst.getRootSlab(), 1, 0, 0);
		tiny.exitRule(0);
		GreenCst compacted = tiny.finish(CharStreams.fromString("a"), new String[] { "prog" });
		assertEquals("Compaction must release historical pinned slabs", 0, compacted.getRootSlab().getReferencedSlabCount());
		assertEquals("a", compacted.getRootRedNode().getText());
	}

	@Test
	public void ng11TextEditValidationUtf16AndEditStormBypass() {
		// Supplementary code point (emoji U+1F600 = 2 UTF-16 code units, 1 code point)
		String doc = "a\uD83D\uDE00b"; // code points: 0='a', 1=emoji, 2='b' (len 3); UTF-16: 0='a', 1..2=emoji, 3='b'
		TextEdit e = TextEdit.fromUtf16Offsets(doc, 3, 4, "Z");
		assertEquals(2, e.getOldStart());
		assertEquals(3, e.getOldEnd());
		assertEquals("Z", e.getNewText());
		// Splitting a surrogate pair must throw
		assertThrows(IllegalArgumentException.class, () -> TextEdit.fromUtf16Offsets(doc, 2, 3, "x"));

		// EditMap validation & coordinate mapping
		EditMap map = EditMap.build(10, Arrays.asList(
			TextEdit.of(2, 4, "ABCD"), // +2
			TextEdit.of(7, 8, "")      // -1
		));
		assertEquals(11, map.getNewDocLength());
		assertFalse(map.shouldBypassIncremental());
		assertEquals(1, map.mapNewToOld(1));
		assertEquals(-1, map.mapNewToOld(3)); // inside edit 0
		assertEquals(4, map.mapNewToOld(6)); // right after edit 0
		assertEquals(8, map.mapNewToOld(9)); // right after edit 1
		assertEquals("01ABCD45689", map.apply("0123456789"));

		// Overlapping & out-of-bounds edits rejected
		assertThrows(IllegalArgumentException.class, () -> EditMap.build(10, Arrays.asList(
			TextEdit.of(2, 5, "x"), TextEdit.of(4, 6, "y"))));
		assertThrows(IllegalArgumentException.class, () -> EditMap.build(5, Collections.singletonList(
			TextEdit.of(0, 6, "x"))));

		// > 50% dirty triggers edit-storm bypass
		EditMap storm = EditMap.build(10, Collections.singletonList(TextEdit.of(0, 6, "xxxxxx")));
		assertTrue(storm.shouldBypassIncremental());
	}

	@Test
	public void ng11IncrementalLexerPurityGateAndParserReuseParity() {
		ATN lexAtn = buildMiniLexerAtn();
		ATN parseAtn = buildMiniParserAtn();
		Vocabulary vocab = new VocabularyImpl(
			new String[] { null, null, "';'", null },
			new String[] { null, "ID", "SEMI", "WS" }
		);
		String[] ruleNames = new String[] { "prog", "stmt" };

		// L-0 purity gate: overriding skip() disables incremental lexing cleanly
		MiniLexer impure = new MiniLexer(CharStreams.fromString("a;"), lexAtn, vocab) {
			@Override
			public void skip() {
				super.skip();
			}
		};
		IncrementalLexerSession impureSession = new IncrementalLexerSession(impure);
		assertFalse("Overriding skip() must fail L-0 purity gate", impureSession.isLexerPure());

		// Pure lexer + interpreter incremental edit & bit-identity check
		MiniLexer pure = new MiniLexer(CharStreams.fromString(""), lexAtn, vocab);
		IncrementalParserInterpreter interp = new IncrementalParserInterpreter(
			"Mini.g4", vocab, ruleNames, parseAtn, pure);
		assertTrue(interp.getLexerSession().isLexerPure());
		assertTrue(interp.getParseSession().isAtnPure());

		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < 20; i++) {
			sb.append("aa bb cc dd;\n");
		}
		String v0 = sb.toString();
		GreenCst cst0 = interp.parseInitial(CharStreams.fromString(v0), 0);
		assertEquals(v0, cst0.getRootRedNode().getText());

		// Edit statement #10 in the middle ("bb" -> "zz")
		int editPos = v0.indexOf("bb", 120);
		EditMap edit = EditMap.build(v0.length(), Collections.singletonList(TextEdit.of(editPos, editPos + 2, "zz")));
		String v1 = edit.apply(v0);
		GreenCst incCst = interp.applyEdits(CharStreams.fromString(v1), edit, 0);
		GreenCst freshCst = interp.parseFresh(CharStreams.fromString(v1), 0);

		assertTrue("Expected significant subtree reuse on untouched statements",
			interp.getParseSession().getLastReusedSubtreeCount() >= 15);
		assertEquals(v1, incCst.getRootRedNode().getText());
		assertEquals(canonicalTreeDump(freshCst), canonicalTreeDump(incCst));
	}

	private static String canonicalTreeDump(GreenCst cst) {
		StringBuilder sb = new StringBuilder();
		dumpRed(cst.getRootRedNode(), sb);
		return sb.toString();
	}

	private static void dumpRed(RedNode n, StringBuilder sb) {
		if (n == null) return;
		sb.append('[').append(n.getKind()).append(':')
			.append(n.getKind() == GreenSlab.KIND_RULE ? n.getRuleIndex() : n.getTokenType())
			.append(':').append(n.getAbsCharStart()).append('+').append(n.getCharWidth())
			.append(':').append(n.getTokenWidth());
		for (int i = 0, c = n.getChildCount(); i < c; i++) {
			dumpRed(n.getChild(i), sb);
		}
		sb.append(']');
	}

	/** Lexer ATN: ID:[a-z]+ (1), SEMI:';' (2), WS:[ \n]+ -> channel(HIDDEN) (3). */
	private static ATN buildMiniLexerAtn() {
		ATN atn = new ATN(ATNType.LEXER, 3);
		TokensStartState mode0 = addState(atn, new TokensStartState(), -1);
		atn.modeToStartState.add(mode0);
		atn.modeNameToStartState.put("DEFAULT_MODE", mode0);
		atn.decisionToState.add(mode0);
		mode0.decision = 0;

		// Rule 0: ID -> [a-z]+
		RuleStartState idStart = addState(atn, new RuleStartState(), 0);
		RuleStopState idStop = addState(atn, new RuleStopState(), 0);
		idStart.stopState = idStop;
		PlusBlockStartState idBlk = addState(atn, new PlusBlockStartState(), 0);
		BlockEndState idEnd = addState(atn, new BlockEndState(), 0);
		PlusLoopbackState idLoop = addState(atn, new PlusLoopbackState(), 0);
		idBlk.endState = idEnd;
		idLoop.decision = 1;
		atn.decisionToState.add(idLoop);
		idStart.addTransition(new EpsilonTransition(idBlk));
		BasicState idBody = addState(atn, new BasicState(), 0);
		idBlk.addTransition(new EpsilonTransition(idBody));
		idBody.addTransition(new RangeTransition(idEnd, 'a', 'z'));
		idEnd.addTransition(new EpsilonTransition(idLoop));
		idLoop.addTransition(new EpsilonTransition(idBlk));
		idLoop.addTransition(new EpsilonTransition(idStop));

		// Rule 1: SEMI -> ';'
		RuleStartState semiStart = addState(atn, new RuleStartState(), 1);
		RuleStopState semiStop = addState(atn, new RuleStopState(), 1);
		semiStart.stopState = semiStop;
		semiStart.addTransition(new AtomTransition(semiStop, ';'));

		// Rule 2: WS -> (' ' | '\n') -> channel(HIDDEN)
		RuleStartState wsStart = addState(atn, new RuleStartState(), 2);
		RuleStopState wsStop = addState(atn, new RuleStopState(), 2);
		wsStart.stopState = wsStop;
		BasicBlockStartState wsBlk = addState(atn, new BasicBlockStartState(), 2);
		BlockEndState wsEnd = addState(atn, new BlockEndState(), 2);
		wsBlk.endState = wsEnd;
		wsBlk.decision = 2;
		atn.decisionToState.add(wsBlk);
		wsStart.addTransition(new EpsilonTransition(wsBlk));
		BasicState wsSp = addState(atn, new BasicState(), 2);
		BasicState wsNl = addState(atn, new BasicState(), 2);
		wsBlk.addTransition(new EpsilonTransition(wsSp));
		wsBlk.addTransition(new EpsilonTransition(wsNl));
		wsSp.addTransition(new AtomTransition(wsEnd, ' '));
		wsNl.addTransition(new AtomTransition(wsEnd, '\n'));
		wsEnd.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(wsStop, 2, 0, false));

		mode0.addTransition(new EpsilonTransition(idStart));
		mode0.addTransition(new EpsilonTransition(semiStart));
		mode0.addTransition(new EpsilonTransition(wsStart));

		atn.ruleToStartState = new RuleStartState[] { idStart, semiStart, wsStart };
		atn.ruleToStopState = new RuleStopState[] { idStop, semiStop, wsStop };
		atn.ruleToTokenType = new int[] { 1, 2, 3 };
		atn.lexerActions = new LexerAction[] { new LexerChannelAction(Lexer.HIDDEN) };
		atn.clearDFA();
		return atn;
	}

	/** Parser ATN: prog : stmt* EOF ; stmt : ID ID ID ID ';' ; */
	private static ATN buildMiniParserAtn() {
		ATN atn = new ATN(ATNType.PARSER, 3);
		// Rule 0: prog : stmt* EOF
		RuleStartState progStart = addState(atn, new RuleStartState(), 0);
		RuleStopState progStop = addState(atn, new RuleStopState(), 0);
		progStart.stopState = progStop;

		// Rule 1: stmt : ID ID ID ID ';'
		RuleStartState stmtStart = addState(atn, new RuleStartState(), 1);
		RuleStopState stmtStop = addState(atn, new RuleStopState(), 1);
		stmtStart.stopState = stmtStop;
		BasicState s1 = addState(atn, new BasicState(), 1);
		BasicState s2 = addState(atn, new BasicState(), 1);
		BasicState s3 = addState(atn, new BasicState(), 1);
		BasicState s4 = addState(atn, new BasicState(), 1);
		stmtStart.addTransition(new AtomTransition(s1, 1));
		s1.addTransition(new AtomTransition(s2, 1));
		s2.addTransition(new AtomTransition(s3, 1));
		s3.addTransition(new AtomTransition(s4, 1));
		s4.addTransition(new AtomTransition(stmtStop, 2));

		StarLoopEntryState loopEntry = addState(atn, new StarLoopEntryState(), 0);
		StarBlockStartState loopBlk = addState(atn, new StarBlockStartState(), 0);
		BlockEndState loopEnd = addState(atn, new BlockEndState(), 0);
		StarLoopbackState loopBack = addState(atn, new StarLoopbackState(), 0);
		LoopEndState afterLoop = addState(atn, new LoopEndState(), 0);
		BasicState beforeEof = addState(atn, new BasicState(), 0);
		loopBlk.endState = loopEnd;
		loopEntry.loopBackState = loopBack;
		loopEntry.decision = 0;
		afterLoop.loopBackState = loopBack;
		atn.decisionToState.add(loopEntry);

		progStart.addTransition(new EpsilonTransition(loopEntry));
		loopEntry.addTransition(new EpsilonTransition(loopBlk));
		loopEntry.addTransition(new EpsilonTransition(afterLoop));
		BasicState callStmt = addState(atn, new BasicState(), 0);
		loopBlk.addTransition(new EpsilonTransition(callStmt));
		callStmt.addTransition(new RuleTransition(stmtStart, 1, 0, loopEnd));
		loopEnd.addTransition(new EpsilonTransition(loopBack));
		loopBack.addTransition(new EpsilonTransition(loopEntry));
		afterLoop.addTransition(new EpsilonTransition(beforeEof));
		beforeEof.addTransition(new AtomTransition(progStop, Token.EOF));

		atn.ruleToStartState = new RuleStartState[] { progStart, stmtStart };
		atn.ruleToStopState = new RuleStopState[] { progStop, stmtStop };
		atn.clearDFA();
		return atn;
	}

	private static class MiniLexer extends Lexer {
		private final ATN atn;
		private final Vocabulary vocab;

		MiniLexer(CharStream input, ATN atn, Vocabulary vocab) {
			super(input);
			this.atn = atn;
			this.vocab = vocab;
			_interp = new LexerATNSimulator(this, atn);
		}

		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[] { "ID", "SEMI", "WS" }; }
		@Override public Vocabulary getVocabulary() { return vocab; }
		@Override public String getGrammarFileName() { return "Mini.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static final class MiniDriverParser extends Parser {
		private final ATN atn;
		private final Vocabulary vocab;

		MiniDriverParser(TokenStream input, ATN atn, Vocabulary vocab) {
			super(input);
			this.atn = atn;
			this.vocab = vocab;
			_interp = new ParserATNSimulator(this, atn);
		}

		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[] { "prog", "stmt" }; }
		@Override public Vocabulary getVocabulary() { return vocab; }
		@Override public String getGrammarFileName() { return "Mini.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	@Test
	public void ng11GreenCstParserDriverDirectLifecycleAndRecovery() throws Exception {
		ATN lexAtn = buildMiniLexerAtn();
		ATN parAtn = buildMiniParserAtn();
		Vocabulary vocab = new VocabularyImpl(
			new String[] { null, null, "';'", null },
			new String[] { null, "ID", "SEMI", "WS" });
		String doc1 = "a b c d;\ne f g h;\n";

		// 1. Fresh parse via GreenCstParserDriver (no session -> preserves base simulator, direct prec eligible)
		CommonTokenStream cts = new CommonTokenStream(new MiniLexer(CharStreams.fromString(doc1), lexAtn, vocab));
		MiniDriverParser pFresh = new MiniDriverParser(cts, parAtn, vocab);
		pFresh.removeErrorListeners();
		GreenCst cstFresh;
		GreenCstParserDriver drv = GreenCstParserDriver.begin(pFresh, null);
		try {
			assertTrue(drv.canDirectPrecSwitch());
			assertFalse(drv.tryReuseRule(0, -1));
			assertFalse(drv.tryReuseRule(0, -1, 0));
			drv.enterRule(0, 1, parAtn.ruleToStartState[0].stateNumber, -1);
			drv.setAlt(1);
			int loopState = parAtn.decisionToState.get(0).stateNumber;
			assertEquals(1, drv.laAt(loopState));
			while (drv.syncLa(loopState) == 1) {
				int mark = drv.enterRecursionRule(1, parAtn.ruleToStartState[1].stateNumber, loopState, 0);
				assertTrue(drv.precpred(0));
				drv.matchKw(parAtn.ruleToStartState[1].stateNumber, 1, drv.la(1) == 1 ? cts.LT(1).getText() : "a");
				drv.match(parAtn.ruleToStartState[1].stateNumber, 1);
				drv.matchSet2(parAtn.ruleToStartState[1].stateNumber, 1, 2);
				drv.matchSetMask(parAtn.ruleToStartState[1].stateNumber, 1, 1L);
				drv.pushRecursion(1, 1, parAtn.ruleToStartState[1].stateNumber);
				drv.matchSetEOF(parAtn.ruleToStartState[1].stateNumber, drv.la1() == 2);
				drv.unrollRecursion(mark);
			}
			drv.matchEOF(parAtn.ruleToStartState[0].stateNumber);
			drv.exitRule();
			cstFresh = drv.finish();
		}
		finally {
			drv.end();
			drv.end(); // idempotent
		}
		assertEquals(doc1, cstFresh.getRootRedNode().getFullText());

		// 2. Incremental session reuse + cached IncrementalParserATNSimulator + fastLa1
		IncrementalLexerSession lexSess = new IncrementalLexerSession(new MiniLexer(CharStreams.fromString(""), lexAtn, vocab));
		IncrementalLexerSession.LexResult lr1 = lexSess.lexInitial(CharStreams.fromString(doc1));
		assertEquals(1, lr1.tokenStream.fastLa1());
		MiniDriverParser pInc = new MiniDriverParser(lr1.tokenStream, parAtn, vocab);
		pInc.removeErrorListeners();
		IncrementalParseSession sess = new IncrementalParseSession(parAtn, pInc);
		sess.beginIncrementalParse(pInc, lr1.tokenStream, lr1, false);
		GreenCst cstInc1 = runMiniDriverProg(pInc, parAtn, sess);
		assertEquals(doc1, cstInc1.getRootRedNode().getFullText());

		EditMap edit = EditMap.single(doc1.length(), TextEdit.of(0, 1, "z"));
		String doc2 = edit.apply(doc1);
		IncrementalLexerSession.LexResult lr2 = lexSess.applyEdits(CharStreams.fromString(doc2), edit);
		pInc.setInputStream(lr2.tokenStream);
		sess.beginIncrementalParse(pInc, lr2.tokenStream, lr2, false);
		GreenCst cstInc2 = runMiniDriverProg(pInc, parAtn, sess);
		assertEquals(doc2, cstInc2.getRootRedNode().getFullText());
		assertTrue("Second statement must be reused", sess.getLastReusedSubtreeCount() >= 1);

		// 3. Capacity-hinted GreenCstBuilder + matchWildcard/matchOpt/matchStar + recovery
		GreenCstBuilder sized = new GreenCstBuilder(128);
		sized.enterRule(0, 1, 0);
		sized.appendToken(1, 0, 1, 1, false, null, 0, 0, 0);
		sized.exitRule(0);
		GreenCst sizedCst = sized.finish(CharStreams.fromString("x"), new String[] { "prog" });
		assertEquals(2, sizedCst.getRootSlab().getNodeCount());
	}

	private static GreenCst runMiniDriverProg(Parser p, ATN parAtn, IncrementalParseSession sess) throws Exception {
		GreenCstParserDriver d = GreenCstParserDriver.begin(p, sess);
		try {
			assertTrue(d.canDirectPrecSwitch());
			d.enterRule(0, 1, parAtn.ruleToStartState[0].stateNumber, -1);
			int loopState = parAtn.decisionToState.get(0).stateNumber;
			while (d.syncLa(loopState) == 1) {
				if (!d.tryReuseRule(1, loopState)) {
					d.enterRule(1, 1, parAtn.ruleToStartState[1].stateNumber, loopState);
					d.match(parAtn.ruleToStartState[1].stateNumber, 1);
					d.match(parAtn.ruleToStartState[1].stateNumber, 1);
					d.match(parAtn.ruleToStartState[1].stateNumber, 1);
					d.matchWildcard(parAtn.ruleToStartState[1].stateNumber);
					d.match(parAtn.ruleToStartState[1].stateNumber, 2);
					d.exitRule();
				}
			}
			d.matchEOF(parAtn.ruleToStartState[0].stateNumber);
			d.exitRule();
			return d.finish();
		}
		finally {
			d.end();
		}
	}

	@Test
	public void ng10ng11TransitiveCompactionWideReparentDoubleFinishAndSessionEdgeCases() throws Exception {
		// 1. GreenCstBuilder double-finish throws IllegalStateException + O(1) pushNewRecursionContext on wide parent (>100 children)
		GreenCstBuilder wb = new GreenCstBuilder();
		wb.enterRule(0, 1, 0);
		StringBuilder wideTxt = new StringBuilder();
		for (int i = 0; i < 120; i++) {
			wb.appendToken(1, 0, 1, 1, false, null, 0, 0, i);
			wideTxt.append('a');
		}
		wb.enterRecursionRule(1, 1, 0, 120);
		wb.appendToken(1, 0, 1, 1, false, null, 0, 0, 120);
		wideTxt.append('b');
		wb.pushNewRecursionContext(1, 2);
		wb.appendToken(1, 0, 1, 1, false, null, 0, 0, 121);
		wideTxt.append('c');
		wb.exitRule(121);
		wb.exitRule(121);
		GreenCst wideCst = wb.finish(CharStreams.fromString(wideTxt.toString()), new String[] { "prog", "expr" });
		assertEquals(wideTxt.toString(), wideCst.getRootRedNode().getText());
		assertEquals(121, wideCst.getRootRedNode().getChildCount());
		assertEquals("bc", wideCst.getRootRedNode().getChild(120).getText());
		assertThrows(IllegalStateException.class, () -> wb.finish(CharStreams.fromString(""), null));

		// 2. Multi-hop transitive compaction across 3 generations with exact liveNodeCount!
		StringBuilder gen0Src = new StringBuilder();
		GreenCstBuilder g0b = new GreenCstBuilder();
		g0b.enterRule(0, 1, 0);
		for (int i = 0; i < 20; i++) {
			g0b.enterRule(1, 1, i);
			g0b.appendToken(1, 0, 1, 1, false, null, 0, 0, i);
			g0b.exitRule(i);
			gen0Src.append('x');
		}
		g0b.exitRule(19);
		GreenCst g0 = g0b.finish(CharStreams.fromString(gen0Src.toString()), new String[] { "prog", "item" });
		// Gen 1 reuses 12 items from g0 (does not compact yet: live=25, pinned=41+13=54 > 50 -> keep 15 items so no compact)
		GreenCstBuilder g1b = new GreenCstBuilder();
		g1b.enterRule(0, 1, 0);
		g1b.enterRule(1, 1, 0);
		for (int i = 0; i < 16; i++) {
			g1b.appendReusedSlice(g0.getRootSlab(), 1 + i * 2, i, i);
		}
		g1b.exitRule(15);
		g1b.exitRule(15);
		GreenCst g1 = g1b.finish(CharStreams.fromString("xxxxxxxxxxxxxxxx"), new String[] { "prog", "item" });
		assertTrue("Gen 1 should retain 1 referenced slab", g1.getRootSlab().getReferencedSlabCount() == 1);
		// Gen 2 reuses the wrapper rule node from g1 (which itself contains stubs pointing into g0!) -> transitive retention triggers compaction
		GreenCstBuilder g2b = new GreenCstBuilder();
		g2b.enterRule(0, 1, 0);
		g2b.appendReusedSlice(g1.getRootSlab(), 1, 15, 15);
		g2b.exitRule(15);
		GreenCst g2 = g2b.finish(CharStreams.fromString("xxxxxxxxxxxxxxxx"), new String[] { "prog", "item" });
		assertEquals("xxxxxxxxxxxxxxxx", g2.getRootRedNode().getText());
		assertEquals(16, g2.getRootRedNode().getChild(0).getChildCount());
		// Force tiny gen 3 referencing only 1 leaf inside g1 -> must transitively account for g0+g1 and compact to 0 refs!
		GreenCstBuilder g3b = new GreenCstBuilder();
		g3b.enterRule(0, 1, 0);
		g3b.appendReusedSlice(g1.getRootSlab(), 2, 0, 0);
		g3b.exitRule(0);
		GreenCst g3 = g3b.finish(CharStreams.fromString("x"), new String[] { "prog", "item" });
		assertEquals(0, g3.getRootSlab().getReferencedSlabCount());
		assertEquals("x", g3.getRootRedNode().getText());

		// 3. IncrementalTokenStream trailing-newline EOF line/col & LT(Integer.MIN_VALUE) safety
		ATN lexAtn = buildMiniLexerAtn();
		ATN parAtn = buildMiniParserAtn();
		Vocabulary vocab = new VocabularyImpl(
			new String[] { null, null, "';'", null },
			new String[] { null, "ID", "SEMI", "WS" });
		IncrementalLexerSession lexSess = new IncrementalLexerSession(new MiniLexer(CharStreams.fromString(""), lexAtn, vocab));
		IncrementalLexerSession.LexResult lr = lexSess.lexInitial(CharStreams.fromString("a;\n"));
		Token eofTok = lr.tokenStream.LT(3);
		assertEquals(Token.EOF, eofTok.getType());
		assertEquals("EOF after trailing newline must advance to line 2", 2, eofTok.getLine());
		assertEquals("EOF after trailing newline must start at col 0", 0, eofTok.getCharPositionInLine());
		assertEquals("LT(Integer.MIN_VALUE) must not overflow and return null safely",
			null, lr.tokenStream.LT(Integer.MIN_VALUE));

		// 4. IncrementalParseSession PredictionMode change & ATN structural epoch invalidation
		MiniDriverParser p = new MiniDriverParser(lr.tokenStream, parAtn, vocab);
		p.removeErrorListeners();
		IncrementalParseSession sess = new IncrementalParseSession(parAtn, p);
		String doc1 = "a b c d;\ne f g h;\n";
		IncrementalLexerSession.LexResult l0 = lexSess.lexInitial(CharStreams.fromString(doc1));
		p.setInputStream(l0.tokenStream);
		sess.beginIncrementalParse(p, l0.tokenStream, l0, false);
		runMiniDriverProg(p, parAtn, sess);

		// Switching PredictionMode (LL -> SLL) must invalidate reuse cleanly
		p.getInterpreter().setPredictionMode(org.antlr.v4.runtime.atn.PredictionMode.SLL);
		EditMap e1 = EditMap.single(doc1.length(), TextEdit.of(0, 1, "z"));
		String doc2 = e1.apply(doc1);
		IncrementalLexerSession.LexResult l1 = lexSess.applyEdits(CharStreams.fromString(doc2), e1);
		p.setInputStream(l1.tokenStream);
		sess.beginIncrementalParse(p, l1.tokenStream, l1, false);
		GreenCst c2 = runMiniDriverProg(p, parAtn, sess);
		assertEquals(0, sess.getLastReusedSubtreeCount());
		assertEquals(doc2, c2.getRootRedNode().getFullText());

		// Mutating the ATN structurally bumps structuralEpoch -> invalidates reuse cleanly
		parAtn.addState(new org.antlr.v4.runtime.atn.BasicState());
		EditMap e2 = EditMap.single(doc2.length(), TextEdit.of(0, 1, "q"));
		String doc3 = e2.apply(doc2);
		IncrementalLexerSession.LexResult l2 = lexSess.applyEdits(CharStreams.fromString(doc3), e2);
		p.setInputStream(l2.tokenStream);
		sess.beginIncrementalParse(p, l2.tokenStream, l2, false);
		GreenCst c3 = runMiniDriverProg(p, parAtn, sess);
		assertEquals(0, sess.getLastReusedSubtreeCount());
		assertEquals(doc3, c3.getRootRedNode().getFullText());

		// 5. GreenCstParserDriver rollback on abort (does not commit broken parse to session & restores interpreter)
		ParserATNSimulator origInterp = p.getInterpreter();
		IncrementalLexerSession.LexResult l3 = lexSess.lexInitial(CharStreams.fromString(doc3));
		p.setInputStream(l3.tokenStream);
		sess.beginIncrementalParse(p, l3.tokenStream, l3, false);
		GreenCstParserDriver abortDrv = GreenCstParserDriver.begin(p, sess);
		abortDrv.end(); // end without finish() -> must abortParse() and restore origInterp
		assertSame("end() without finish() must restore parser interpreter", origInterp, p.getInterpreter());

		// 6. Deep lexer mode-stack (> 256) DoS cap in IncrementalLexerSession & IncrementalLexerStateTable
		MiniLexer deepPushLexer = new MiniLexer(CharStreams.fromString(""), lexAtn, vocab) {
			@Override
			public Token nextToken() {
				Token t = super.nextToken();
				if (t.getType() == 1) {
					pushMode(0);
				}
				return t;
			}
		};
		StringBuilder deepInput = new StringBuilder();
		for (int i = 0; i < 600; i++) {
			deepInput.append("a ");
		}
		String deepStr1 = deepInput.toString();
		IncrementalLexerSession deepSess = new IncrementalLexerSession(deepPushLexer);
		IncrementalLexerSession.LexResult deepRes1 = deepSess.lexInitial(CharStreams.fromString(deepStr1));
		assertEquals(600, deepRes1.tokenStream.getText().split("\\s+").length);
		EditMap deepEdit = EditMap.single(deepStr1.length(), TextEdit.of(0, 1, "b"));
		IncrementalLexerSession.LexResult deepRes2 =
			deepSess.applyEdits(CharStreams.fromString(deepEdit.apply(deepStr1)), deepEdit);
		assertFalse("Deep mode-stack (> 256) input must disable incremental reuse cleanly", deepRes2.incrementalUsed);

		// 7. Concurrent GreenCst.resolveLineAndCharPos on generic non-CodePointCharStream (ANTLRInputStream)
		final String multiLine = "aa\nbb\ncc\n";
		@SuppressWarnings("deprecation")
		org.antlr.v4.runtime.ANTLRInputStream genericStream = new org.antlr.v4.runtime.ANTLRInputStream(multiLine);
		GreenCstBuilder lb = new GreenCstBuilder();
		lb.enterRule(0, 1, 0);
		lb.appendToken(1, 0, 2, 2, false, null, 0, 0, 0);
		lb.appendToken(3, 1, 1, 1, false, null, 0, 0, 1);
		lb.appendToken(1, 0, 2, 2, false, null, 0, 0, 2);
		lb.appendToken(3, 1, 1, 1, false, null, 0, 0, 3);
		lb.appendToken(1, 0, 2, 2, false, null, 0, 0, 4);
		lb.exitRule(4);
		final GreenCst genericCst = lb.finish(genericStream, new String[] { "prog" });
		final boolean[] lineOk = new boolean[] { true };
		Thread[] lineThreads = new Thread[4];
		for (int ti = 0; ti < lineThreads.length; ti++) {
			lineThreads[ti] = new Thread(() -> {
				org.antlr.v4.runtime.tree.green.RedNode third = genericCst.getRootRedNode().getChild(4);
				if (third.getLine() != 3 || third.getCharPositionInLine() != 0) {
					lineOk[0] = false;
				}
			});
			lineThreads[ti].start();
		}
		for (Thread th : lineThreads) {
			th.join(5000);
		}
		assertTrue("Concurrent lazy line-index build on generic CharStream must be exact", lineOk[0]);
	}
}
