/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerMintermEdgeCache;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.StaticLexerDfaSupport;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Predicate;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.antlr.v4.runtime.tree.Tree;
import org.antlr.v4.runtime.tree.Trees;
import org.antlr.v4.runtime.tree.green.GreenCst;
import org.antlr.v4.runtime.tree.green.GreenCstBuilder;
import org.antlr.v4.runtime.tree.green.GreenSlab;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.fail;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Deep branch and tail-line coverage tests for {@link TokenList},
 * {@link CodePointByteFrontierScanner}, {@link CodePointFrontierScanner},
 * {@link CodePointTokenBatcher}, {@link LineIndex}, {@link CodePointCharStream},
 * {@link Trees}, and {@link GreenCst}.
 */
public class TestCovRuntimeCoreTokenBatcherAndMiscBranches {

	private static final int T_AB = 1;
	private static final int T_WS = 2;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'ab'", null },
		new String[] { null, "AB", "WS" }
	);

	private static final class SimpleLexer extends Lexer {
		private final ATN atn;

		SimpleLexer(CharStream input, ATN atn) {
			super(input);
			this.atn = atn;
			removeErrorListeners();
			setInterpreter(new LexerATNSimulator(this, atn));
		}

		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[] { "AB", "WS" }; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String getGrammarFileName() { return "BatchLex.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static ATN buildAbWsLexerAtn(boolean wsSkip, boolean includeCrInWs) {
		ATN atn = new ATN(ATNType.LEXER, 2);
		atn.ruleToTokenType = new int[] { T_AB, T_WS };
		atn.ruleToStartState = new RuleStartState[2];
		atn.ruleToStopState = new RuleStopState[2];
		atn.lexerActions = new LexerAction[] {
			wsSkip ? LexerSkipAction.INSTANCE : new LexerChannelAction(Lexer.HIDDEN)
		};
		TokensStartState m0 = new TokensStartState();
		m0.decision = 0;
		atn.addState(m0);
		atn.decisionToState.add(m0);
		atn.modeToStartState.add(m0);

		// Rule 0: 'a' 'b' -> T_AB (2-char token so s1 is non-accept!)
		RuleStartState rsAb = new RuleStartState();
		rsAb.ruleIndex = 0;
		BasicState midAb = new BasicState();
		midAb.ruleIndex = 0;
		RuleStopState reAb = new RuleStopState();
		reAb.ruleIndex = 0;
		rsAb.stopState = reAb;
		atn.addState(rsAb);
		atn.addState(midAb);
		atn.addState(reAb);
		rsAb.addTransition(new AtomTransition(midAb, 'a'));
		midAb.addTransition(new AtomTransition(reAb, 'b'));
		atn.ruleToStartState[0] = rsAb;
		atn.ruleToStopState[0] = reAb;

		// Rule 1: [ \t\n] (+ '\r' if includeCrInWs) + -> skip or hidden
		RuleStartState rsWs = new RuleStartState();
		rsWs.ruleIndex = 1;
		PlusBlockStartState pStart = new PlusBlockStartState();
		pStart.ruleIndex = 1;
		BasicState wsChar = new BasicState();
		wsChar.ruleIndex = 1;
		BlockEndState pEnd = new BlockEndState();
		pEnd.ruleIndex = 1;
		PlusLoopbackState pBack = new PlusLoopbackState();
		pBack.ruleIndex = 1;
		pBack.decision = 1;
		LoopEndState lEnd = new LoopEndState();
		lEnd.ruleIndex = 1;
		RuleStopState reWs = new RuleStopState();
		reWs.ruleIndex = 1;
		rsWs.stopState = reWs;
		pStart.endState = pEnd;
		pStart.loopBackState = pBack;
		pEnd.startState = pStart;
		lEnd.loopBackState = pBack;
		atn.addState(rsWs);
		atn.addState(pStart);
		atn.addState(wsChar);
		atn.addState(pEnd);
		atn.addState(pBack);
		atn.addState(lEnd);
		atn.addState(reWs);
		atn.decisionToState.add(pBack);
		IntervalSet wsSet = new IntervalSet();
		wsSet.add(' ');
		wsSet.add('\t');
		wsSet.add('\n');
		if (includeCrInWs) {
			wsSet.add('\r');
		}
		rsWs.addTransition(new EpsilonTransition(pStart));
		pStart.addTransition(new EpsilonTransition(wsChar));
		wsChar.addTransition(new SetTransition(pEnd, wsSet));
		pEnd.addTransition(new EpsilonTransition(pBack));
		pBack.addTransition(new EpsilonTransition(pStart));
		pBack.addTransition(new EpsilonTransition(lEnd));
		lEnd.addTransition(new ActionTransition(reWs, 1, 0, false));
		atn.ruleToStartState[1] = rsWs;
		atn.ruleToStopState[1] = reWs;

		m0.addTransition(new EpsilonTransition(rsAb));
		m0.addTransition(new EpsilonTransition(rsWs));
		atn.clearDFA();
		return atn;
	}

	@Test
	public void testTokenListWideCommitReuseAndLineFreeBranches() {
		CharStream cs1 = CharStreams.fromString("abcdef");
		CharStream cs2 = CharStreams.fromString("abcdef");
		SimpleLexer lex = new SimpleLexer(cs1, buildAbWsLexerAtn(true, false));
		Tuple2<? extends TokenSource, CharStream> pair1 = lex._tokenFactorySourcePair;
		Tuple2<? extends TokenSource, CharStream> pair2 = Tuple.<TokenSource, CharStream>create(lex, cs2);

		TokenList list = new TokenList();
		// 1. Append a wide packed token on page 0 (channel=10 -> curPackedB != null),
		//    then prepareBatchPage + commitBatchPage(1, 1) -> hits TokenList L302 (expandCompactRangeToWide)!
		list.appendPacked(pair1, T_AB, 10, 0, 1, 1, 0, null);
		assertTrue(list.isCurrentPageWide());
		long[] page = list.prepareBatchPage(pair1);
		assertNotNull(page);
		assertEquals(1, list.currentPackedOffset());
		page[1] = TokenListSupport.packCompact(2, 2, T_AB, 0, 1, 2);
		list.commitBatchPage(1, 1); // L302!
		assertEquals(2, list.size);
		assertEquals(T_AB, list.get(1).getType());
		assertEquals(2, list.get(1).getStartIndex());
		assertEquals(3, list.get(1).getStopIndex());

		// 2. clear() retains cached packedMetaA[0]/packedMetaB[0]; next compact append reuses page 0 as compact -> hits L508-509!
		list.clear();
		list.appendPacked(pair1, T_AB, 0, 0, 1, 1, 0, null);
		assertFalse(list.isCurrentPageWide());
		// And clear() again then wide append -> hits B503 (wide && pageB == null)!
		list.clear();
		list.appendPacked(pair1, T_AB, 10, 0, 1, 1, 0, null);
		assertTrue(list.isCurrentPageWide());

		// 3. appendPackedLineFree branches (B341/351/355/366) + resolveLineAndCharPos different stream (B108):
		list.clear();
		list.appendPackedLineFree(pair1, T_AB, 0, 0, 1); // compact at pOff == 0 -> B366
		list.appendPackedLineFree(pair1, T_AB, 0, 2, 3); // compact fast path -> B355
		list.appendPackedLineFree(pair1, T_AB, 10, 4, 5); // wide promotes page -> B351/366
		list.appendPackedLineFree(pair2, T_AB, 0, 0, 1); // different sourcePair -> unpackable -> B341 & B108!
		assertEquals(4, list.size);
		assertEquals(T_AB, list.typeAtFast(3));
		assertEquals(0, list.channelAtFast(3));
	}

	@Test
	public void testByteFrontierScannerFrontierMasksAndTokenBatcherBranches() {
		// 1. Byte frontier scanner: emitToken == false -> PACKED_PREPARED (L288-292),
		//    ds0 accept/non-static guard (L92), resolveColdEdge returning null at ds0 (L169) and mid-token (L259)!
		ATN skipCrAtn = buildAbWsLexerAtn(true, true);
		byte[] bytes = " ab \r\n ab ".getBytes(StandardCharsets.ISO_8859_1);
		CodePointCharStream.CodePoint8BitCharStream byteIn =
			(CodePointCharStream.CodePoint8BitCharStream) CodePointCharStream.fromBuffer(
				CodePointBuffer.withBytes(ByteBuffer.wrap(bytes)));
		SimpleLexer lex = new SimpleLexer(byteIn, skipCrAtn);
		// Warm up DFA on "ab" and " \r\n" so realDs0 is staticLexerStart with 'a' -> s1 (non-accept)!
		Token first = lex.nextToken();
		assertEquals(T_AB, first.getType());
		DFA dfa = lex.getInterpreter().atn.modeToDFA[0];
		DFAState realDs0 = dfa.s0.get();
		assertNotNull(realDs0);

		// Test emitToken == false on a matched byte token (L288-292):
		lex._token = null;
		lex._hitEOF = false;
		CommonToken prep = CodePointByteFrontierScanner.scanAsciiBytesToken(lex, byteIn, realDs0, -1, false);
		assertSame(CodePointFrontierScanner.PACKED_PREPARED, prep);
		assertEquals(T_AB, lex._type);

		// Test L92: accept state passed as ds0 -> returns null immediately!
		DFAState acceptState = realDs0.getLexerTarget('a').getLexerTarget('b');
		assertNotNull(acceptState);
		assertTrue(acceptState.isAcceptState());
		assertNull(CodePointByteFrontierScanner.scanAsciiBytesToken(lex, byteIn, acceptState, -1, true));

		// Test L169 (cold edge at ds0 returns null) & L259 (cold edge mid-token returns null):
		// Temporarily swap dfa.s0 to a different state so resolveColdEdge returns null on any uncached edge!
		byte[] coldBytes = "zaz".getBytes(StandardCharsets.ISO_8859_1);
		CodePointCharStream.CodePoint8BitCharStream coldIn =
			(CodePointCharStream.CodePoint8BitCharStream) CodePointCharStream.fromBuffer(
				CodePointBuffer.withBytes(ByteBuffer.wrap(coldBytes)));
		lex.setInputStream(coldIn);
		lex._token = null;
		lex._hitEOF = false;
		dfa.s0.set(org.antlr.v4.runtime.atn.ATNSimulator.ERROR);
		try {
			// 'z' has null edge on realDs0 -> resolveColdEdge returns null -> L169!
			assertNull(CodePointByteFrontierScanner.scanAsciiBytesToken(lex, coldIn, realDs0, -1, true));
			// Advance to "az": 'a' transitions to s1, then 'z' has null edge on s1 -> resolveColdEdge returns null -> L259!
			coldIn.seek(1);
			assertNull(CodePointByteFrontierScanner.scanAsciiBytesToken(lex, coldIn, realDs0, -1, true));
		}
		finally {
			dfa.s0.set(realDs0);
		}

		// 2. CodePointFrontierScanner.resolveLeadingMask (L570, L573): both CR-present and CR-free skip DFAs!
		dfa.initStaticFastSkipLo((1L << ' ') | (1L << '\t') | (1L << '\n'), true);
		long maskWithCr = CodePointFrontierScanner.resolveLeadingMask(lex, dfa, realDs0, -1, '\r');
		assertTrue((maskWithCr & (1L << '\r')) != 0L);

		ATN skipNoCrAtn = buildAbWsLexerAtn(true, false);
		SimpleLexer lexNoCr = new SimpleLexer(CharStreams.fromString(" ab"), skipNoCrAtn);
		assertEquals(T_AB, lexNoCr.nextToken().getType());
		DFA dfaNoCr = lexNoCr.getInterpreter().atn.modeToDFA[0];
		DFAState ds0NoCr = dfaNoCr.s0.get();
		dfaNoCr.initStaticFastSkipLo((1L << ' ') | (1L << '\t') | (1L << '\n'), false);
		long maskNoCr = CodePointFrontierScanner.resolveLeadingMask(lexNoCr, dfaNoCr, ds0NoCr, -1, ' ');
		assertTrue(maskNoCr < 0L); // Long.MIN_VALUE bit set because isFastSkipCrFree() == true (L573)!

		// 3. CodePointFrontierScanner L144: AOT single-string token returning Long.MIN_VALUE on non-matching char!
		ATN aotAtn = buildAbWsLexerAtn(true, false);
		final String aotB64 = buildMinimalAotV2Base64(T_AB);
		StaticLexerDfaSupport.register(aotAtn, new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int i) { return aotB64; }
		});
		CodePointCharStream.CodePointStringCharStream aotIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("z");
		SimpleLexer aotLex = new SimpleLexer(aotIn, aotAtn);
		// 'z' fails AOT fast path -> scanAotSingleStringToken returns Long.MIN_VALUE -> L144!
		assertNull(CodePointFrontierScanner.nextStreamToken(aotLex, aotIn, Token.DEFAULT_CHANNEL, true, 0, false));

		// 4. CodePointTokenBatcher L238 (lineFreeState reset to -1 when line manually mutated)
		//    + L312-313 / L370-371 (scanFlatStringPage & scanFlatBytePage returning < 0L on non-ASCII char)!
		StringBuilder bigStr = new StringBuilder(600);
		for (int i = 0; i < 120; i++) {
			bigStr.append("ab ");
		}
		bigStr.append("\u0100ab");
		SimpleLexer strLex = new SimpleLexer(CharStreams.fromString(bigStr.toString()), buildAbWsLexerAtn(true, false));
		CommonTokenStream strCts = new CommonTokenStream(strLex);
		strCts.fastTokens.lineFreeState = 1;
		strLex.setLine(7); // sets isLineManuallyMutated() == true -> resolveFlatModeBits hits L238!
		strCts.fill();
		assertEquals(-1, strCts.fastTokens.lineFreeState);
		assertTrue(strCts.size() > 100);

		// Byte flat batch with high-bit Latin-1 byte (0xE9) to exercise byte flat scanner fallback (L370-371):
		byte[] bigBytes = new byte[400];
		for (int i = 0; i < 360; i += 3) {
			bigBytes[i] = 'a';
			bigBytes[i + 1] = 'b';
			bigBytes[i + 2] = ' ';
		}
		bigBytes[360] = (byte) 0xE9;
		for (int i = 361; i < 400; i++) {
			bigBytes[i] = ' ';
		}
		CodePointCharStream bigByteIn = CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(bigBytes)));
		SimpleLexer byteBatchLex = new SimpleLexer(bigByteIn, buildAbWsLexerAtn(true, false));
		CommonTokenStream byteBatchCts = new CommonTokenStream(byteBatchLex);
		byteBatchCts.fill();
		assertTrue(byteBatchCts.size() >= 120);
	}

	@Test
	public void testLineIndexCodePointCharStreamTreesAndGreenCstCompactDeepSliceGrowth() {
		// 1. LineIndex buildFromString with limit < str.length() -> hits L100, L112, L120, B75!
		CodePointCharStream.CodePointStringCharStream s1 =
			new CodePointCharStream.CodePointStringCharStream(5, "s1", "a\nb\rc\n");
		LineIndex li1 = LineIndex.build(s1); // nextLf at 5 >= limit(5) -> L100!
		assertEquals(3, (int) (li1.lineAndCharPosStateless(4) >>> 32));

		CodePointCharStream.CodePointStringCharStream s2 =
			new CodePointCharStream.CodePointStringCharStream(4, "s2", "a\r\nb\r");
		LineIndex li2 = LineIndex.build(s2); // nextCr at 4 >= limit(4) after \r\n -> L112!
		assertEquals(2, (int) (li2.lineAndCharPosStateless(3) >>> 32));

		CodePointCharStream.CodePointStringCharStream s3 =
			new CodePointCharStream.CodePointStringCharStream(3, "s3", "a\rb\r");
		LineIndex li3 = LineIndex.build(s3); // nextCr at 3 >= limit(3) after bare \r -> L120!
		assertEquals(2, (int) (li3.lineAndCharPosStateless(2) >>> 32));

		CodePointCharStream.CodePointStringCharStream s4 =
			new CodePointCharStream.CodePointStringCharStream(3, "s4", "a\nb\r");
		LineIndex li4 = LineIndex.build(s4); // initial nextCr at 3 >= limit(3) -> B75!
		assertEquals(2, (int) (li4.lineAndCharPosStateless(2) >>> 32));

		// 2. CodePointCharStream: consume at EOF (L203), negative seek (L262-263), 32-bit matchesExact OOB (L902)!
		CodePointCharStream cpStr = CharStreams.fromString("a");
		cpStr.consume();
		boolean caughtEof = false;
		try {
			cpStr.consume();
		}
		catch (IllegalStateException expected) {
			caughtEof = true;
		}
		assertTrue(caughtEof);

		boolean caughtNegSeek = false;
		try {
			cpStr.seek(-1);
		}
		catch (IllegalArgumentException expected) {
			caughtNegSeek = true;
		}
		assertTrue(caughtNegSeek);

		CodePointCharStream cp32 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withInts(IntBuffer.wrap(new int[] { 'a', 0x1F600 })));
		assertFalse(cp32.matchesExact(1, "\uD83D\uDE00xyz")); // pos >= size -> L902!

		// 3. Trees: stack growth in findAllRuleNodes (L331), getDescendants (L365), findNodeSuchThat (L485, L492, L510, L515)!
		ParserRuleContext wideRoot = new ParserRuleContext();
		for (int i = 0; i < 80; i++) {
			ParserRuleContext child = new ParserRuleContext(wideRoot, i);
			child.addChild(new TerminalNodeImpl(new CommonToken(T_AB, "ab")));
			wideRoot.addChild(child);
		}
		wideRoot.children.add(null); // null child triggers L510!
		assertEquals(81, Trees.findAllRuleNodes(wideRoot, -1).size()); // L331!
		List<ParseTree> desc = Trees.getDescendants(wideRoot);         // L365!
		assertEquals(161, desc.size());
		// findNodeSuchThat matching root (L485), leaf with 0 children (L492), and wide tree with null child (L510, L515)!
		assertSame(wideRoot, Trees.findNodeSuchThat(wideRoot, new Predicate<Tree>() {
			@Override public boolean eval(Tree t) { return t == wideRoot; }
		}));
		TerminalNodeImpl leaf = new TerminalNodeImpl(new CommonToken(T_AB, "ab"));
		assertNull(Trees.findNodeSuchThat(leaf, new Predicate<Tree>() {
			@Override public boolean eval(Tree t) { return false; }
		}));
		assertNull(Trees.findNodeSuchThat(wideRoot, new Predicate<Tree>() {
			@Override public boolean eval(Tree t) { return false; }
		}));

		// 4. GreenCst.compact() stack growth inside KIND_SLICE_REF (L290-294):
		//    Nest 63 rules (sp == 1 + 63 == 64 == sSlab.length) and place a KIND_SLICE_REF at depth 63!
		CharStream gcs = CharStreams.fromString("ab");
		GreenCstBuilder refB = new GreenCstBuilder();
		refB.enterRule(0, 0, 0);
		refB.appendToken(T_AB, 0, 2, 1, false, null, 0, 0, 0);
		refB.exitRule(0);
		GreenCst refCst = refB.finish(gcs, new String[] { "r" });
		GreenSlab refSlab = refCst.getRootSlab();

		GreenCstBuilder deepB = new GreenCstBuilder();
		for (int i = 0; i < 63; i++) {
			deepB.enterRule(0, 0, 0);
		}
		deepB.appendReusedSlice(refSlab, refCst.getRootIndex(), 0, 0);
		for (int i = 0; i < 63; i++) {
			deepB.exitRule(0);
		}
		GreenCst deepCst = deepB.finish(gcs, new String[] { "r" });
		assertEquals(1, deepCst.getRootSlab().getReferencedSlabCount());
		GreenCst compacted = deepCst.compact(); // grows sSlab inside KIND_SLICE_REF -> L290-294!
		assertEquals(0, compacted.getRootSlab().getReferencedSlabCount());
		assertEquals(65, compacted.getLiveNodeCount());

		// 5. RuleDependencyChecker: mismatched recognizer class (L113, B112) & missing @RuleVersion (B167)!
		org.antlr.v4.runtime.misc.RuleDependencyChecker.checkDependencies(DepMismatchHolder.class);

		// 6. Extra AtnRepairSimulator & BoundedRepairErrorStrategy branches:
		//    dead-end startClosure (B167), zero-length expandedOut (B196), RuleTransition into prec rule + RuleStop pop (B417/420/485),
		//    maxRuleDepth (B481), explicit EOF transition (B307), DecisionState straight-line false (B320),
		//    BoundedRepair exhausted budget (B246/300) and sync rejecting insert-only plan (B307) & multi-delete LT exception (B450/457)!
		ATN precRecAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState pr0 = new RuleStartState();
		pr0.ruleIndex = 0;
		pr0.isPrecedenceRule = true;
		RuleStopState pstop0 = new RuleStopState();
		pstop0.ruleIndex = 0;
		pr0.stopState = pstop0;
		BasicState deadEnd = new BasicState();
		deadEnd.ruleIndex = 0;
		org.antlr.v4.runtime.atn.BasicBlockStartState dec = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		dec.ruleIndex = 0;
		dec.decision = 0;
		BasicState callSelf = new BasicState();
		callSelf.ruleIndex = 0;
		BasicState afterCall = new BasicState();
		afterCall.ruleIndex = 0;
		BasicState eofSt = new BasicState();
		eofSt.ruleIndex = 0;
		precRecAtn.addState(pr0);
		precRecAtn.addState(deadEnd);
		precRecAtn.addState(dec);
		precRecAtn.addState(callSelf);
		precRecAtn.addState(afterCall);
		precRecAtn.addState(eofSt);
		precRecAtn.addState(pstop0);
		precRecAtn.decisionToState.add(dec);
		pr0.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(callSelf));
		dec.addTransition(new EpsilonTransition(afterCall));
		callSelf.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(pr0, 0, 2, afterCall)); // self-recursive prec rule!
		afterCall.addTransition(new AtomTransition(eofSt, T_AB));
		eofSt.addTransition(new AtomTransition(pstop0, Token.EOF)); // explicit EOF transition (B307)!
		precRecAtn.ruleToStartState = new RuleStartState[] { pr0 };
		precRecAtn.ruleToStopState = new RuleStopState[] { pstop0 };
		precRecAtn.clearDFA();

		final List<Token> badToks = java.util.Arrays.<Token>asList(
			new CommonToken(T_WS, " "),
			new CommonToken(T_WS, " "),
			new CommonToken(T_AB, "ab"),
			new CommonToken(Token.EOF, "<EOF>")
		);
		final boolean[] throwOnRangeText = new boolean[1];
		CommonTokenStream repCts = new CommonTokenStream(new ListTokenSource(badToks)) {
			@Override public String getText(Object start, Object stop) {
				if (throwOnRangeText[0]) {
					throw new UnsupportedOperationException("no range text");
				}
				return super.getText(start, stop);
			}
		};
		repCts.fill();
		Parser repParser = new Parser(repCts) {
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public String[] getRuleNames() { return new String[] { "expr" }; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "Rep.g4"; }
			@Override public ATN getATN() { return precRecAtn; }
		};
		repParser.removeErrorListeners();
		repParser.setInterpreter(new org.antlr.v4.runtime.atn.ParserATNSimulator(repParser, precRecAtn));
		repParser.setContext(new ParserRuleContext(null, -1));
		DelimiterRecoveryTable emptyDt = DelimiterRecoveryTable.builder().build();

		// Dead-end start state -> startClosure.count == 0 && !reachedRootStop (B167)!
		repParser.setState(deadEnd.stateNumber);
		assertNull(AtnRepairSimulator.findRepair(repParser, emptyDt, false, 2, 2, 32, 64, new int[0]));

		// Self-recursive prec rule -> exercises RuleTransition prec push (B485), maxRuleDepth (B481), prec pop (B417/420), explicit EOF (B307), expandedOut len==0 (B196)!
		repParser.setState(pr0.stateNumber);
		AtnRepairSimulator.RepairPlan p2 = AtnRepairSimulator.findRepair(repParser, emptyDt, false, 2, 2, 64, 128, new int[0]);
		assertNotNull(p2);
		assertEquals(2, p2.deleteCount);

		// BoundedRepairErrorStrategy multi-delete with LT(2) throwing UnsupportedOperationException (B450/457)!
		BoundedRepairErrorStrategy br = new BoundedRepairErrorStrategy();
		br.setMaxTotalRepairNodesPerParse(1000);
		repParser.setErrorHandler(br);
		repParser.setState(afterCall.stateNumber);
		throwOnRangeText[0] = true;
		Token rec = br.recoverInline(repParser);
		throwOnRangeText[0] = false;
		assertEquals(T_AB, rec.getType());

		// BoundedRepairErrorStrategy exhausted repairsAtCurrentIndex & sync with insert-only plan (B246/300/307):
		CommonTokenStream insOnlyCts = new CommonTokenStream(new ListTokenSource(java.util.Collections.<Token>singletonList(
			new CommonToken(Token.EOF, "<EOF>")
		)));
		insOnlyCts.fill();
		repParser.setTokenStream(insOnlyCts);
		repParser.setState(afterCall.stateNumber);
		br.reset(repParser);
		br.sync(repParser); // insert-only plan rejected in sync (B307) -> falls back to super.sync!
		assertFalse(br.inErrorRecoveryMode(repParser));
	}

	@RuleDependencies({
		@RuleDependency(recognizer = OtherDepParser.class, rule = 0, version = 0),
		@RuleDependency(recognizer = DepMismatchHolder.class, rule = 0, version = 0)
	})
	public static final class DepMismatchHolder extends Parser {
		@SuppressWarnings("unused")
		public static final String[] ruleNames = { "r" };
		DepMismatchHolder() { super(null); }
		@RuleVersion(0)
		public void r() { }
		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public String getGrammarFileName() { return "Dep.g4"; }
		@Override public ATN getATN() { return null; }
	}

	public static final class OtherDepParser extends Parser {
		@SuppressWarnings("unused")
		public static final String[] ruleNames = { "r" };
		OtherDepParser() { super(null); }
		// Intentionally omits @RuleVersion to exercise default version 0 (RuleDependencyChecker B167)!
		public void r() { }
		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public String getGrammarFileName() { return "OtherDep.g4"; }
		@Override public ATN getATN() { return null; }
	}

	private static String buildMinimalAotV2Base64(int tokType) {
		java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
		out.write('A');
		out.write('L');
		out.write(2);
		writeVarUInt(out, 1);
		out.write(1);
		writeVarUInt(out, 1);
		writeVarUInt(out, 1);
		out.write(0);
		writeVarUInt(out, 1);
		writeVarUInt(out, 0);
		writeVarUInt(out, 0);
		writeVarUInt(out, 0);
		writeVarUInt(out, (1 << 16) | tokType);
		writeVarUInt(out, 0);
		int horizEdge = -2 - tokType;
		int zzHoriz = (horizEdge << 1) ^ (horizEdge >> 31);
		writeVarUInt(out, 96 << 1);
		writeVarUInt(out, 0);
		writeVarUInt(out, 1);
		writeVarUInt(out, zzHoriz);
		writeVarUInt(out, 29 << 1);
		writeVarUInt(out, 0);
		out.write(1);
		writeVarUInt(out, 0);
		writeVarUInt(out, 1);
		writeVarUInt(out, 127 << 1);
		out.write(0);
		writeVarUInt(out, 1);
		writeVarUInt(out, 0);
		writeVarUInt(out, 0);
		writeVarUInt(out, 0);
		writeVarUInt(out, 0);
		out.write(0);
		return java.util.Base64.getEncoder().encodeToString(out.toByteArray());
	}

	private static void writeVarUInt(java.io.ByteArrayOutputStream out, int v) {
		while ((v & ~0x7F) != 0) {
			out.write((v & 0x7F) | 0x80);
			v >>>= 7;
		}
		out.write(v);
	}

	@Test
	public void testBatcherFlatClearFallbackLineFreeMutationsAndStreamEdgeBranches() throws Exception {
		// 1. CodePointTokenBatcher L311-313 & L369-371: scanFlatStringPage & scanFlatBytePage return -1L
		// when DFA is cleared between page 1 and page 2 inside the batch loop!
		ATN flatAtn = new LexerTestSupport.AtnBuilder()
			.actions(LexerSkipAction.INSTANCE)
			.plus(1, IntervalSet.of('a', 'z'))
			.plus(2, IntervalSet.of(' ').or(IntervalSet.of('\n')), 0)
			.atom(3, ';')
			.atom(4, '=')
			.plus(5, IntervalSet.of('0', '9'))
			.build();
		StringBuilder bigSrc = new StringBuilder();
		for (int i = 0; i < 120; i++) {
			bigSrc.append("a = 1;\n");
		}
		String bigStr = bigSrc.toString();

		for (boolean useBytes : new boolean[] { false, true }) {
			CharStream cs = useBytes
				? CharStreams.fromStream(
					new java.io.ByteArrayInputStream(bigStr.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8)
				: CharStreams.fromString(bigStr);
			final DFA dfa0 = flatAtn.modeToDFA[0];
			dfa0.clear();
			LexerTestSupport.warmFlat(flatAtn, "a = 1;\n ");
			assertTrue(dfa0.ensureFlatLexerReady(4096));

			final int[] lineCalls = { 0 };
			LexerTestSupport.TestLexer clearingLex = new LexerTestSupport.TestLexer(flatAtn, cs);
			clearingLex.removeErrorListeners();
			LexerATNSimulator clearingSim = new LexerATNSimulator(clearingLex, flatAtn) {
				@Override protected Class<? extends LexerATNSimulator> fastDfaEligibleClass() { return getClass(); }
				@Override public int getLine() {
					// Call #1 is resolveFlatModeBits; Call #2 is inside scanPage for page 1 -> clear DFA so page 2 returns -1L!
					if (++lineCalls[0] == 2) {
						dfa0.clear();
					}
					return super.getLine();
				}
			};
			clearingLex.setInterpreter(clearingSim);
			clearingSim.setLine(2);
			CommonTokenStream cts = new CommonTokenStream(clearingLex);
			cts.fastTokens.lineFreeState = -1;
			CodePointTokenBatcher.appendPackedBatch(cts, 400, clearingLex, cts.fastTokens, false, 0);
			assertTrue("expected scanPage page 1 to clear DFA and continue via fallback", lineCalls[0] >= 2 && cts.fastTokens.size >= 400);
		}

		// 2. CodePointTokenBatcher line-free mutations (L174-175, L182, L198, L208, L234, L256, L434, L499, L554)
		ATN actAtn = new LexerTestSupport.AtnBuilder()
			.actions(LexerSkipAction.INSTANCE, new LexerChannelAction(Token.HIDDEN_CHANNEL),
				new org.antlr.v4.runtime.atn.LexerCustomAction(2, 0),
				new org.antlr.v4.runtime.atn.LexerCustomAction(3, 1),
				new org.antlr.v4.runtime.atn.LexerCustomAction(4, 2))
			.plus(1, IntervalSet.of('a', 'z'))
			.plus(2, IntervalSet.of(' '), 0)
			.atom(3, '@', 2)
			.atom(4, '$', 3)
			.atom(5, '#', 4)
			.build();
		// Custom lexer overriding getLine() -> isDefaultLinePosEligible() == false with keepChannel=2 (L175, L256)
		Lexer nonDefaultLineLex = new LexerTestSupport.TestLexer(actAtn, CharStreams.fromString("@ abc")) {
			@Override public int getLine() { return super.getLine(); }
		};
		CommonTokenStream ctsNdl = new CommonTokenStream(nonDefaultLineLex);
		ctsNdl.fastTokens.lineFreeState = 1;
		CodePointTokenBatcher.appendPackedBatch(ctsNdl, 10, nonDefaultLineLex, ctsNdl.fastTokens, true, 2);
		assertEquals(1, ctsNdl.fastTokens.size);
		// canReenableFlat L208: lineFreeState <= 0 with col >= (1 << 10)
		LexerTestSupport.TestLexer hiColLex = new LexerTestSupport.TestLexer(flatAtn, CharStreams.fromString("a b"));
		hiColLex.getInterpreter().setCharPositionInLine(2000);
		CommonTokenStream ctsHiCol = new CommonTokenStream(hiColLex);
		ctsHiCol.fastTokens.lineFreeState = -1;
		CodePointTokenBatcher.appendPackedBatch(ctsHiCol, 10, hiColLex, ctsHiCol.fastTokens, false, 0);
		assertEquals(3, ctsHiCol.fastTokens.size);

		// Custom action mutating line, text, and slow-token factory swap (L174-175, L234, L499)
		LexerTestSupport.TestLexer mutLex = new LexerTestSupport.TestLexer(actAtn, CharStreams.fromString("@ $ # a")) {
			@Override public void action(RuleContext ctx, int ruleIndex, int actionIndex) {
				if (actionIndex == 0) {
					setText("CUSTOM");
				}
				else if (actionIndex == 1) {
					getInterpreter().setLine(5);
				}
				else if (actionIndex == 2) {
					emit(new CommonToken(5, "#"));
					setTokenFactory(new CommonTokenFactory(true)); // handleBatchNonEmit L499!
				}
			}
		};
		CommonTokenStream ctsMut = new CommonTokenStream(mutLex);
		CodePointTokenBatcher.appendPackedBatch(ctsMut, 10, mutLex, ctsMut.fastTokens, false, 0);
		assertEquals("CUSTOM", ctsMut.fastTokens.get(0).getText());
		assertEquals(5, ctsMut.fastTokens.size);

		// !interp.isFastStringReady() inside tryAppendFlatStringPages (L256)
		LexerTestSupport.TestLexer optOutLex = new LexerTestSupport.TestLexer(flatAtn, CharStreams.fromString("abc def"));
		optOutLex.setInterpreter(new LexerTestSupport.ExplicitOptOutSim(optOutLex, flatAtn));
		CommonTokenStream ctsOpt = new CommonTokenStream(optOutLex);
		CodePointTokenBatcher.appendPackedBatch(ctsOpt, 10, optOutLex, ctsOpt.fastTokens, false, 0);
		assertEquals(3, ctsOpt.fastTokens.size);

		// emitMatchedPackedAfterFlat L182: overflow token (len >= 256, text == null) returning true AND false (mismatched sourcePair)
		StringBuilder longTok = new StringBuilder(270);
		for (int i = 0; i < 270; i++) {
			longTok.append('a');
		}
		LexerTestSupport.TestLexer longLex = new LexerTestSupport.TestLexer(actAtn, CharStreams.fromString(longTok.toString()));
		longLex.getInterpreter().setLine(20000);
		CommonTokenStream ctsLong = new CommonTokenStream(longLex);
		CodePointTokenBatcher.appendPackedBatch(ctsLong, 10, longLex, ctsLong.fastTokens, false, 0);
		assertEquals(2, ctsLong.fastTokens.size);
		LexerTestSupport.TestLexer longLex2 = new LexerTestSupport.TestLexer(actAtn, CharStreams.fromString(longTok.toString()));
		longLex2.getInterpreter().setLine(20000);
		CommonTokenStream ctsLong2 = new CommonTokenStream(longLex2);
		ctsLong2.fastTokens.appendPacked(Tuple.<TokenSource, CharStream>create(null, CharStreams.fromString("x")), 1, 0, 0, 0, 1, 0, null);
		CodePointTokenBatcher.appendPackedBatch(ctsLong2, 10, longLex2, ctsLong2.fastTokens, false, 0);
		assertEquals(3, ctsLong2.fastTokens.size);

		// appendPackedNextToken L554: swap _input, _interp, and _factory while discarding an off-channel token
		for (final int swapKind : new int[] { 0, 1, 2 }) {
			LexerTestSupport.TestLexer swapLex = new LexerTestSupport.TestLexer(actAtn, CharStreams.fromString("$ b")) {
				@Override public void action(RuleContext ctx, int ruleIndex, int actionIndex) {
					if (actionIndex == 1) {
						if (swapKind == 0) {
							setInputStream(CharStreams.fromString("b"));
						}
						else if (swapKind == 1) {
							setInterpreter(new LexerATNSimulator(this, actAtn));
						}
						else {
							setTokenFactory(new CommonTokenFactory(true));
						}
						setChannel(Token.HIDDEN_CHANNEL);
					}
				}
			};
			TokenList swapSink = new TokenList();
			assertEquals(1, CodePointTokenBatcher.appendPackedNextToken(swapLex, swapSink, true, 0));
		}
	}

	@Test
	public void testAotFrontierScannerGuardsLineFreeWsOnlyAndStructuralTokens() {
		// CodePointFrontierScanner L155/L157/L160: AOT single-string scanner guards and skip/hidden flag combinations
		ATN flatAtn = new LexerTestSupport.AtnBuilder()
			.actions(LexerSkipAction.INSTANCE)
			.plus(1, IntervalSet.of('a', 'z'))
			.plus(2, IntervalSet.of(' ').or(IntervalSet.of('\n')), 0)
			.build();
		LexerTestSupport.warmFlat(flatAtn, "a \n ");
		ATN aotAtn = new LexerTestSupport.AtnBuilder()
			.plus(1, IntervalSet.of('a', 'z'))
			.build();
		LexerMintermEdgeCache.registerAotLexerSource(
			aotAtn,
			new org.antlr.v4.runtime.dfa.StaticLexerDfaSupport.BlobSource() {
				@Override public int getSegmentCount() { return 1; }
				@Override public String getSegment(int index) { return ""; }
			});
		CodePointCharStream.CodePointStringCharStream aotIn =
			(CodePointCharStream.CodePointStringCharStream) CharStreams.fromString("a b");
		LexerTestSupport.TestLexer aotHitEof = new LexerTestSupport.TestLexer(aotAtn, aotIn);
		aotHitEof._hitEOF = true;
		assertNull(CodePointFrontierScanner.nextStreamToken(aotHitEof, aotIn, 0, true, 0, true));
		LexerTestSupport.TestLexer aotHasTok = new LexerTestSupport.TestLexer(aotAtn, aotIn);
		aotHasTok._token = new CommonToken(1, "x");
		assertNull(CodePointFrontierScanner.nextStreamToken(aotHasTok, aotIn, 0, true, 0, true));
		LexerTestSupport.TestLexer aotHasTxt = new LexerTestSupport.TestLexer(aotAtn, aotIn);
		aotHasTxt._text = "x";
		assertNull(CodePointFrontierScanner.nextStreamToken(aotHasTxt, aotIn, 0, true, 0, true));
		LexerTestSupport.TestLexer aotOptOut = new LexerTestSupport.TestLexer(aotAtn, aotIn);
		aotOptOut.setInterpreter(new LexerTestSupport.ExplicitOptOutSim(aotOptOut, aotAtn));
		assertNull(CodePointFrontierScanner.nextStreamToken(aotOptOut, aotIn, 0, true, 0, true));
		LexerTestSupport.TestLexer aotCustomFlags = new LexerTestSupport.TestLexer(aotAtn, aotIn) {
			@Override public void skip() { super.skip(); }
			@Override public void setChannel(int channel) { super.setChannel(channel); }
		};
		assertNull(CodePointFrontierScanner.nextStreamToken(aotCustomFlags, aotIn, 0, true, 0, true));
		assertNull(CodePointFrontierScanner.nextStreamToken(aotCustomFlags, aotIn, 0, false, 0, false));

		// Line-free and eager-line flat scan ending on whitespace-only input (totalWritten == 0, stopReason == 0x11 vs 1 -> L434)
		CommonTokenStream wsOnly = new CommonTokenStream(new LexerTestSupport.TestLexer(flatAtn, CharStreams.fromString("   ")));
		wsOnly.fill();
		assertEquals(Token.EOF, wsOnly.LA(1));
		CommonTokenStream wsEager = new CommonTokenStream(new LexerTestSupport.TestLexer(flatAtn, CharStreams.fromString("   ")));
		wsEager.fastTokens.lineFreeState = -1;
		wsEager.fill();
		assertEquals(Token.EOF, wsEager.LA(1));

		// 3. StructuralTokens.getCached slot collision with same maxTok & different vocab, and same slot & different maxTok (L70)
		Vocabulary baseVocab = new VocabularyImpl(new String[] { null, "'('" }, new String[] { null, "LP" });
		StructuralTokens stBase = StructuralTokens.getCached(baseVocab, 2);
		int targetSlot = (System.identityHashCode(baseVocab) ^ (2 * 0x9E3779B9));
		targetSlot = (targetSlot ^ (targetSlot >>> 16)) & 63;
		Vocabulary collider = null;
		int diffMaxTok = -1;
		for (int i = 0; i < 4096; i++) {
			Vocabulary cand = new VocabularyImpl(new String[] { null, "'('" }, new String[] { null, "LP" });
			int h = System.identityHashCode(cand) ^ (2 * 0x9E3779B9);
			if (((h ^ (h >>> 16)) & 63) == targetSlot) {
				collider = cand;
				break;
			}
		}
		for (int m = 3; m < 4096; m++) {
			int h = System.identityHashCode(baseVocab) ^ (m * 0x9E3779B9);
			if (((h ^ (h >>> 16)) & 63) == targetSlot) {
				diffMaxTok = m;
				break;
			}
		}
		assertNotNull("pigeonhole must find slot-colliding Vocabulary", collider);
		assertTrue("must find colliding maxTok != 2", diffMaxTok > 2);
		assertNotNull(StructuralTokens.getCached(collider, 2));
		assertNotNull(StructuralTokens.getCached(baseVocab, 2));
		assertNotNull(StructuralTokens.getCached(baseVocab, diffMaxTok)); // entry.maxTok (2) != diffMaxTok!
		assertNotNull(stBase);

		// 4. CodePointUtf8ChunkDecoder L328: 4-byte UTF-8 sequences failing b1 low/high, b2, and b3 checks
		byte[][] bad4 = new byte[][] {
			new byte[] { (byte) 0xF0, (byte) 0x80, (byte) 0x80, (byte) 0x80 }, // b1 < 0x90
			new byte[] { (byte) 0xF4, (byte) 0x90, (byte) 0x80, (byte) 0x80 }, // b1 > 0x8F
			new byte[] { (byte) 0xF0, (byte) 0x90, (byte) 0x41, (byte) 0x80 }, // bad b2
			new byte[] { (byte) 0xF0, (byte) 0x90, (byte) 0x80, (byte) 0x41 }, // bad b3
		};
		for (byte[] seq : bad4) {
			CodePointBuffer.Builder b = CodePointBuffer.builder(8);
			b.appendUtf8(ByteBuffer.wrap(seq));
			assertTrue(b.build().remaining() >= 1);
		}

		// 5. UnbufferedCharStream L447 (\uFFFF at data[n-1] with hitEOF==false using bufferSize=1)
		//    + BufferedTokenStream L647 & TokenStreamCursor L303/312/316/321 OOB/empty-EOF fallbacks
		UnbufferedCharStream ucs = new UnbufferedCharStream(new java.io.StringReader("\uFFFFa"), 1);
		assertEquals('\uFFFF', ucs.LA(1));
		assertEquals("\uFFFF", ucs.getText(org.antlr.v4.runtime.misc.Interval.of(0, 0)));

		BufferedTokenStream btsOob = new BufferedTokenStream(new ListTokenSource(java.util.Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(1, "b"))));
		btsOob.fill();
		// nextTokenOnChannel starting past tokenCount with !startedInRange clamps to EOF index (size - 1 == 2)
		assertEquals(2, btsOob.nextTokenOnChannel(10, 0));
		assertTrue(btsOob.fetchedEOF);
		// TokenStreamCursor L303 (k<0, idx >= list.size), L316 (idx < 0), L312 & L321 (empty list with fetchedEOF)
		btsOob.p = 10;
		btsOob.cachedLTMinus1 = null;
		try {
			TokenStreamCursor.laSlow(btsOob, -1);
			fail("expected IndexOutOfBoundsException for lookback past buffer");
		}
		catch (IndexOutOfBoundsException expected) {
			assertEquals(10, btsOob.p);
		}
		btsOob.p = -5;
		try {
			TokenStreamCursor.laSlow(btsOob, 1);
			fail("expected IndexOutOfBoundsException for negative cursor");
		}
		catch (IndexOutOfBoundsException expected) {
			assertEquals(-5, btsOob.p);
		}
		BufferedTokenStream emptyEof = new BufferedTokenStream(new ListTokenSource(java.util.Collections.<Token>emptyList()));
		emptyEof.fetchedEOF = true;
		emptyEof.p = 0;
		try {
			TokenStreamCursor.laSlow(emptyEof, Integer.MAX_VALUE);
			fail("expected IndexOutOfBoundsException on empty EOF stream with k=MAX_VALUE");
		}
		catch (IndexOutOfBoundsException expected) {
			assertEquals(0, emptyEof.fastTokens.size);
		}
		try {
			TokenStreamCursor.laSlow(emptyEof, 2);
			fail("expected IndexOutOfBoundsException on empty EOF stream with k=2");
		}
		catch (IndexOutOfBoundsException expected) {
			assertEquals(0, emptyEof.fastTokens.size);
		}

		// 6. TokenList.growTokenChunks L533 (chunks==null && chunkPackedBase!=null)
		TokenList tl = new TokenList();
		Tuple2<TokenSource, CharStream> pair = Tuple.<TokenSource, CharStream>create(null, CharStreams.fromString("ab"));
		tl.appendPacked(pair, 1, 0, 0, 0, 1, 0, null);
		assertNull(tl.chunks);
		assertNotNull(tl.chunkPackedBase);
		assertEquals("a", tl.get(0).getText());
	}
}
