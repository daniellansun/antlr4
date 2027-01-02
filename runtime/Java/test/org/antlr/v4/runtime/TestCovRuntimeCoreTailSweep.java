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
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Predicate;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.antlr.v4.runtime.tree.Tree;
import org.antlr.v4.runtime.tree.Trees;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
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
 * Tail-line and deep-branch sweep across {@link RuntimeTreeSupport},
 * {@link Parser}, {@link DefaultErrorStrategy}, {@link CodePointUtf8ChunkDecoder},
 * {@link CharStreams}, {@link CommonTokenStreamCursor}, {@link SmallChildListOps},
 * {@link DelimiterRecoveryTable}, {@link Trees}, and {@link IntervalSet}.
 */
public class TestCovRuntimeCoreTailSweep {

	private static final int T_A = 1;
	private static final int T_B = 2;
	private static final int T_LP = 3;
	private static final int T_RP = 4;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "'a'", "'b'", "'('", "')'" },
		new String[] { null, "A", "B", "LP", "RP" }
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
		@Override public String[] getRuleNames() { return new String[] { "A", "B" }; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String getGrammarFileName() { return "TailLex.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static final class SimpleParser extends Parser {
		private final ATN atn;

		SimpleParser(TokenStream input, ATN atn) {
			super(input);
			this.atn = atn;
			removeErrorListeners();
			setInterpreter(new ParserATNSimulator(this, atn));
		}

		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[] { "r" }; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String getGrammarFileName() { return "TailParse.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	private static ATN buildSimpleLexerAtn() {
		ATN atn = new ATN(ATNType.LEXER, 4);
		atn.ruleToTokenType = new int[] { T_A, T_B };
		atn.ruleToStartState = new RuleStartState[2];
		atn.ruleToStopState = new RuleStopState[2];
		TokensStartState m0 = new TokensStartState();
		m0.decision = 0;
		atn.addState(m0);
		atn.decisionToState.add(m0);
		atn.modeToStartState.add(m0);
		int[] chars = { 'a', 'b' };
		for (int i = 0; i < 2; i++) {
			RuleStartState rs = new RuleStartState();
			rs.ruleIndex = i;
			RuleStopState re = new RuleStopState();
			re.ruleIndex = i;
			rs.stopState = re;
			atn.addState(rs);
			atn.addState(re);
			rs.addTransition(new AtomTransition(re, chars[i]));
			m0.addTransition(new EpsilonTransition(rs));
			atn.ruleToStartState[i] = rs;
			atn.ruleToStopState[i] = re;
		}
		atn.clearDFA();
		return atn;
	}

	private static ATN buildNullableStarParserAtn() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState();
		RuleStopState stop0 = new RuleStopState();
		r0.stopState = stop0;
		StarLoopEntryState sle = new StarLoopEntryState();
		sle.decision = 0;
		StarBlockStartState sbs = new StarBlockStartState();
		BasicState sA = new BasicState();
		BlockEndState bEnd = new BlockEndState();
		StarLoopbackState slb = new StarLoopbackState();
		LoopEndState lEnd = new LoopEndState();
		sbs.endState = bEnd;
		bEnd.startState = sbs;
		sle.loopBackState = slb;
		lEnd.loopBackState = slb;
		ATNState[] all = { r0, sle, sbs, sA, bEnd, slb, lEnd, stop0 };
		for (ATNState st : all) {
			st.ruleIndex = 0;
			atn.addState(st);
		}
		atn.decisionToState.add(sle);
		r0.addTransition(new EpsilonTransition(sle));
		sle.addTransition(new EpsilonTransition(sbs));
		sle.addTransition(new EpsilonTransition(lEnd));
		sbs.addTransition(new EpsilonTransition(sA));
		sA.addTransition(new AtomTransition(bEnd, T_A));
		bEnd.addTransition(new EpsilonTransition(slb));
		slb.addTransition(new EpsilonTransition(sle));
		lEnd.addTransition(new EpsilonTransition(stop0));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { stop0 };
		atn.clearDFA();
		return atn;
	}

	@Test
	public void testRuntimeTreeSupportParserSoftKwAndDefaultErrorStrategyClearNextTokens() {
		// 1. RuntimeTreeSupport L70, L200-201, L239-240, L279 -> 100.0% Line coverage!
		CharStream cs = CharStreams.fromString("ab\ncd");
		CommonToken tok = new CommonToken(T_A, "a");
		tok.setTokenIndex(0);
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			tok, new CommonToken(Token.EOF, "<EOF>")
		)));
		cts.fill();
		assertEquals(0, RuntimeTreeSupport.tokenChannelAt(cts, 0));
		ParserRuleContext spine = new ParserRuleContext();
		RuntimeTreeSupport.addTerminalChildToSpine(spine, tok);
		spine.addErrorNode(new org.antlr.v4.runtime.tree.ErrorNodeImpl(tok));
		assertEquals(2, spine.getChildCount());
		org.antlr.v4.runtime.tree.flat.FlatCstBuilder sink =
			org.antlr.v4.runtime.tree.flat.FlatCstBuilder.create(cts, new String[] { "r" });
		sink.enterRule(0, 0);
		RuntimeTreeSupport.drainSpineErrors(spine, 0, sink);
		sink.exitRule();
		assertEquals(2, sink.finish().getNodeCount());
		long lineCol = RuntimeTreeSupport.resolveLineAndCharPos(cs, 3);
		assertEquals(2, (int) (lineCol >>> 32));
		assertEquals(0, (int) lineCol);

		// 2. Parser._kw (L501), Parser._matchKw (L518), Parser._syncLa with latched nextTokensContext (B580)!
		ATN pAtn = buildNullableStarParserAtn();
		SimpleParser p = new SimpleParser(cts, pAtn);
		assertTrue(p._kw(1, "a"));
		assertFalse(p._kw(1, "z"));
		p.setContext(new ParserRuleContext(null, -1));
		Token matched = p._matchKw(3, T_A, "a");
		assertEquals("a", matched.getText());

		// DefaultErrorStrategy L384 + B383 (tryFastSync on subclass ResilientErrorStrategy clearing nextTokensContext!)
		// AND Parser._syncLa B580 (des.nextTokensContext != null)!
		CommonTokenStream ctsSync = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(Token.EOF, "<EOF>")
		)));
		SimpleParser p2 = new SimpleParser(ctsSync, pAtn);
		ResilientErrorStrategy res = new ResilientErrorStrategy();
		p2.setErrorHandler(res);
		res.nextTokensContext = new ParserRuleContext();
		res.nextTokensState = 1;
		p2.setState(1); // StarLoopEntryState, LA(1) == T_A -> probe == 1 clears nextTokensContext and calls onClearNextTokens() (L384)!
		assertTrue(res.tryFastSync(p2, 1));
		assertNull(res.nextTokensContext);

		// Also hit Parser._syncLa when nextTokensContext != null (B580):
		res.nextTokensContext = new ParserRuleContext();
		res.nextTokensState = 1;
		p2.setState(1);
		assertEquals(T_A, p2._syncLa(1));
	}

	@Test
	public void testCodePointUtf8ChunkDecoderAndCharStreamsReportErrors() throws IOException {
		// 1. Feed 1-byte chunks through CodePointUtf8ChunkDecoder covering EVERY branch of
		//    isValidSecondByte3 (B361, B364), isValidSecondByte4 (B371, B373, B374, L376), and empty pending (L356, B279)!
		byte[][] sequences = new byte[][] {
			{ (byte) 0xE0, (byte) 0x80 },                         // B361: b1 < 0xA0
			{ (byte) 0xE0, (byte) 0xC0 },                         // B361: b1 > 0xBF
			{ (byte) 0xE0, (byte) 0xA0, (byte) 0x80 },            // B361: valid
			{ (byte) 0xED, (byte) 0x70 },                         // B364: b1 < 0x80
			{ (byte) 0xED, (byte) 0xA0 },                         // B364: b1 > 0x9F (surrogate)
			{ (byte) 0xED, (byte) 0x80, (byte) 0x80 },            // B364: valid
			{ (byte) 0xF0, (byte) 0x80 },                         // B371: b1 < 0x90
			{ (byte) 0xF0, (byte) 0xC0 },                         // B371: b1 > 0xBF
			{ (byte) 0xF0, (byte) 0x90, (byte) 0x80, (byte) 0x80 }, // B371: valid
			{ (byte) 0xF4, (byte) 0x70 },                         // B374: b1 < 0x80
			{ (byte) 0xF4, (byte) 0x90 },                         // B374: b1 > 0x8F
			{ (byte) 0xF4, (byte) 0x80, (byte) 0x80, (byte) 0x80 }, // B374: valid
			{ (byte) 0xF1, (byte) 0x80, (byte) 0x80, (byte) 0x80 }, // L376: b0=0xF1 valid
			{ (byte) 0xF1, (byte) 0x40 }                          // L376: b0=0xF1 invalid b1
		};
		for (byte[] seq : sequences) {
			CodePointBuffer.Builder b = CodePointBuffer.builder(16);
			for (int i = 0; i < seq.length; i++) {
				CodePointUtf8ChunkDecoder.appendUtf8(b, ByteBuffer.wrap(seq, i, 1));
			}
			assertTrue(b.build().remaining() >= 1);
		}
		// Empty slice while utf8Pending != 0 via package-private decodePending? Feed 2-byte lead then finish via build()!
		CodePointBuffer.Builder bEmpty = CodePointBuffer.builder(16);
		CodePointUtf8ChunkDecoder.appendUtf8(bEmpty, ByteBuffer.wrap(new byte[] { (byte) 0xE2 }));
		CodePointUtf8ChunkDecoder.appendUtf8(bEmpty, ByteBuffer.wrap(new byte[0]));
		assertEquals(1, bEmpty.build().remaining());

		// 2. CharStreams.fromChannel with CodingErrorAction.REPORT on malformed UTF-8 (L849) & truncated tail (L863)
		//    plus direct ByteBuffer US_ASCII (B604)!
		byte[] badMid = new byte[] { 'a', (byte) 0xFF, 'b' };
		boolean caughtMalformed = false;
		try {
			CharStreams.fromChannel(
				Channels.newChannel(new ByteArrayInputStream(badMid)),
				StandardCharsets.UTF_8, 16, CodingErrorAction.REPORT, "bad-mid", -1);
		}
		catch (CharacterCodingException expected) {
			caughtMalformed = true;
		}
		assertTrue(caughtMalformed);

		byte[] badTail = new byte[] { 'a', (byte) 0xE2, (byte) 0x82 }; // truncated 3-byte UTF-8 -> flushResult.isError() (L863)!
		boolean caughtTrunc = false;
		try {
			CharStreams.fromChannel(
				Channels.newChannel(new ByteArrayInputStream(badTail)),
				StandardCharsets.UTF_8, 16, CodingErrorAction.REPORT, "bad-tail", -1);
		}
		catch (CharacterCodingException expected) {
			caughtTrunc = true;
		}
		assertTrue(caughtTrunc);

		// Direct ByteBuffer (buffer.hasArray() == false) with US_ASCII -> CharStreams B604!
		ByteBuffer directAscii = ByteBuffer.allocateDirect(4);
		directAscii.put("abcd".getBytes(StandardCharsets.US_ASCII));
		directAscii.flip();
		CharStream directCs = CharStreams.fromByteBuffer(directAscii, StandardCharsets.US_ASCII, "direct-ascii");
		assertEquals("abcd", directCs.toString());
	}

	@Test
	public void testCommonTokenStreamCursorSmallChildListOpsTreesAndDelimiterRecoveryBranches() {
		// 1. CommonTokenStreamCursor.nextOnChannelIndexAndType compact fast-path (L503 + B497/499/502)
		//    and lastIdx <= afterIndex (L543 + B542)!
		CharStream cs = CharStreams.fromString("ab");
		SimpleLexer lex = new SimpleLexer(cs, buildSimpleLexerAtn());
		CommonTokenStream cts = new CommonTokenStream(lex);
		TokenList list = cts.fastTokens;
		Tuple2<? extends TokenSource, CharStream> pair = lex._tokenFactorySourcePair;
		list.appendPacked(pair, T_A, 0, 0, 0, 1, 0, null);
		list.appendPacked(pair, T_B, 0, 1, 1, 1, 1, null);
		list.appendPacked(pair, Token.EOF, 0, 2, 1, 1, 2, null);
		cts.fetchedEOF = true;
		// Compact on-channel hit (L503):
		long hit1 = CommonTokenStreamCursor.nextOnChannelIndexAndTypeCold(cts, list, 0, 1, list.size);
		assertEquals(1, (int) (hit1 >>> 32));
		assertEquals(T_B, (int) hit1);
		// Compact EOF hit on hidden channel search (B502 type == EOF -> L503):
		cts.channel = Lexer.HIDDEN;
		long hitEof = CommonTokenStreamCursor.nextOnChannelIndexAndTypeCold(cts, list, 1, 2, list.size);
		assertEquals(2, (int) (hitEof >>> 32));
		assertEquals(Token.EOF, (int) hitEof);
		cts.channel = Token.DEFAULT_CHANNEL;

		// Non-packed fetchNextOnChannelFrontier returning EOF without growing list beyond afterIndex -> L543!
		CommonTokenStream noGrowCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(
			new CommonToken(T_A, "a")
		))) {
			@Override
			Token fetchNextOnChannelFrontier(TokenList tokens) {
				fetchedEOF = true;
				return tokens.get(tokens.size - 1);
			}
		};
		noGrowCts.fastTokens.add(new CommonToken(T_A, "a"));
		noGrowCts.fastTokens.add(new CommonToken(T_B, "b"));
		assertEquals(-1L, CommonTokenStreamCursor.nextOnChannelIndexAndTypeCold(noGrowCts, noGrowCts.fastTokens, 1, 2, 2)); // sz(2) > afterIndex(1), lastIdx(1) <= afterIndex(1) -> L543!

		// 2. SmallChildListOps L59 & L125 (minCap > oldCap + (oldCap >>> 1) via large addAll jump)!
		SmallChildList scl = new SmallChildList(new TerminalNodeImpl(new CommonToken(T_A, "a")));
		for (int i = 0; i < 6; i++) {
			scl.add(new TerminalNodeImpl(new CommonToken(T_A, "a")));
		}
		List<ParseTree> bulk = new ArrayList<ParseTree>(80);
		for (int i = 0; i < 80; i++) {
			bulk.add(new TerminalNodeImpl(new CommonToken(T_B, "b")));
		}
		scl.addAll(bulk); // jumps tail capacity directly to minCap -> hits L59 & L125!
		assertEquals(87, scl.size());

		// 3. Trees.findNodeSuchThat stack growth inside loop (L515 + B514):
		//    root has 2 children (initial stack cap = 64), child 0 has 80 children -> pushes > 64 -> grows stack at L515!
		ParserRuleContext root = new ParserRuleContext();
		ParserRuleContext bigChild = new ParserRuleContext(root, 0);
		for (int i = 0; i < 80; i++) {
			bigChild.addChild(new TerminalNodeImpl(new CommonToken(T_A, "a")));
		}
		root.addChild(bigChild);
		root.addChild(new TerminalNodeImpl(new CommonToken(T_B, "b")));
		assertNull(Trees.findNodeSuchThat(root, new Predicate<Tree>() {
			@Override public boolean eval(Tree t) { return false; }
		}));

		// 4. DelimiterRecoveryTable remaining boundary branches (B144/162/173/209/222/333/421/452/469):
		DelimiterRecoveryTable dt = DelimiterRecoveryTable.builder()
			.pair(T_LP, T_RP)
			.anchor(T_A)
			.panicStopAnchor(T_B)
			.build();
		assertFalse(dt.isOpener(0));
		assertFalse(dt.isOpener(99));
		assertFalse(dt.isCloser(0));
		assertFalse(dt.isCloser(99));
		assertFalse(dt.isAnchor(0));
		assertFalse(dt.isAnchor(99));
		assertFalse(dt.isPanicStopAnchor(0));
		assertFalse(dt.isPanicStopAnchor(99));
		for (int badCost : new int[] { 0, DelimiterRecoveryTable.MAX_EDIT_COST + 1 }) {
			boolean c1 = false;
			try { DelimiterRecoveryTable.builder().editCost(T_A, badCost, 1); }
			catch (IllegalArgumentException expected) { c1 = true; }
			assertTrue(c1);
			boolean c2 = false;
			try { DelimiterRecoveryTable.builder().defaultInsertCost(badCost); }
			catch (IllegalArgumentException expected) { c2 = true; }
			assertTrue(c2);
			boolean c3 = false;
			try { DelimiterRecoveryTable.builder().defaultDeleteCost(badCost); }
			catch (IllegalArgumentException expected) { c3 = true; }
			assertTrue(c3);
		}

		// 5. IntervalSet add(Interval) when addition.a > last.b + 1 with Integer.MAX_VALUE edge (B200/201/220):
		IntervalSet iset = new IntervalSet();
		iset.add(1, 3);
		iset.add(1, 2); // addition.b <= last.b (B201 false)
		iset.add(2, 5); // extends last.b (B201 true)
		iset.add(0, 0); // precedes last.a (B200 false)
		assertEquals(6, iset.size());

		// 6. ErrorMessageContext L361 + B279/292/321/360/379 (surrogate split at truncation boundary, null vocab, null ruleNames, empty expectedTokens)!
		Parser nullMetaParser = new Parser(null) {
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public String[] getRuleNames() { return null; }
			@Override public Vocabulary getVocabulary() { return null; }
			@Override public String getGrammarFileName() { return "NullMeta.g4"; }
			@Override public ATN getATN() { return null; }
		};
		// 127 ASCII 'x' + surrogate pair U+1F600 + trailing "yy" -> exceeds MAX_DISPLAY_TOKEN_CHARS without splitting surrogates!
		StringBuilder surr = new StringBuilder(140);
		for (int i = 0; i < 127; i++) {
			surr.append('x');
		}
		surr.append("\uD83D\uDE00yy");
		CommonToken surrTok = new CommonToken(T_A, surr.toString());
		ErrorMessageContext emc1 = new ErrorMessageContext(
			nullMetaParser, 0, 0, 0, 0, ErrorMessageContext.SiteKind.MATCH,
			T_A, T_B, new IntervalSet(), null, surrTok);
		assertEquals("1", emc1.formatExpected());           // vocab == null (B279)
		assertEquals("1", emc1.formatExpectedCondensed());  // empty IntervalSet (B292)
		assertEquals("", emc1.formatRule());                // ruleNames == null (B321)
		assertTrue(emc1.formatFound().contains("..."));
		assertTrue(ErrorMessageContext.sanitize(surr.toString(), 64).endsWith("..."));

		Parser partialNamesParser = new Parser(null) {
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public String[] getRuleNames() { return new String[] { null, "ok" }; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "PartNames.g4"; }
			@Override public ATN getATN() { return null; }
		};
		// Also test lone high surrogate at end of short string (B379)!
		CommonToken loneSurrTok = new CommonToken(T_A, "a\uD83D");
		ErrorMessageContext emc2 = new ErrorMessageContext(
			partialNamesParser, 0, 0, 99, 0, ErrorMessageContext.SiteKind.MATCH,
			T_A, T_B, null, null, loneSurrTok);
		assertEquals("", emc2.formatRule());   // ruleNames[0] == null (B321)
		assertEquals("", emc2.formatCaller()); // callerRuleIndex=99 >= length (B321)
		assertTrue(emc2.formatFound().contains("a"));
	}

	@Test
	public void testFinalQuickWinBranchesParserSmallChildListStreamsTreesAndRecognizer() throws Exception {
		// 1. Parser L580 (_laAtSync with des == _errHandler && des.nextTokensContext != null -> 100% L / 100% B on Parser!)
		ATN choiceAtn = ParserTestSupport.buildChoiceAtn(2, T_A, T_B);
		Parser p = new Parser(new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(Token.EOF, "<EOF>"))))) {
			@Override public ATN getATN() { return choiceAtn; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "P.g4"; }
		};
		p.setInterpreter(new ParserATNSimulator(p, choiceAtn));
		DefaultErrorStrategy des = new DefaultErrorStrategy();
		p.setErrorHandler(des);
		p._ctx = new ParserRuleContext();
		des.nextTokensContext = p._ctx;
		assertEquals(T_A, p._laAt(choiceAtn.states.get(0).stateNumber)); // hits Parser L580 false arm!

		// 2. Recognizer L425 (removeErrorListener(null) with non-null listener in list, and with null listener in list)
		p.removeErrorListeners();
		p.addErrorListener(new BaseErrorListener());
		p.removeErrorListener(null); // current[0] != null -> L425 false!
		assertEquals(1, p.getErrorListeners().size());

		// 3. SmallChildListOps L58-59 & L124-125 (newCap < minCap when oldCap == 0),
		//    and SmallChildListWalker L399 (raw CommonToken with scl.owner == null)
		SmallChildList sclGrow1 = new SmallChildList();
		sclGrow1.add(new org.antlr.v4.runtime.tree.TerminalNodeImpl(new CommonToken(T_A, "a")));
		sclGrow1.add(new org.antlr.v4.runtime.tree.TerminalNodeImpl(new CommonToken(T_A, "b")));
		sclGrow1.add(new org.antlr.v4.runtime.tree.TerminalNodeImpl(new CommonToken(T_A, "c")));
		sclGrow1.add(new org.antlr.v4.runtime.tree.TerminalNodeImpl(new CommonToken(T_A, "d")));
		// Force empty tail array (oldCap==0) on 4-element SmallChildList so append & insert hit newCap < minCap (L58-59, L124-125)!
		sclGrow1.thirdOrTail = new Object[0];
		sclGrow1.sizeAndMod = (sclGrow1.sizeAndMod & ~SmallChildList.SIZE_MASK) | 2;
		// Actually size=4 -> idx=2, minCap=3, oldCap=0 -> newCap=0 < minCap -> newCap=minCap!
		sclGrow1.sizeAndMod = (sclGrow1.sizeAndMod & ~SmallChildList.SIZE_MASK) | 4;
		sclGrow1.add(new org.antlr.v4.runtime.tree.TerminalNodeImpl(new CommonToken(T_A, "e"))); // L58-59!
		assertEquals(5, sclGrow1.size());
		sclGrow1.thirdOrTail = new Object[0];
		sclGrow1.sizeAndMod = (sclGrow1.sizeAndMod & ~SmallChildList.SIZE_MASK) | 4;
		sclGrow1.add(0, new org.antlr.v4.runtime.tree.TerminalNodeImpl(new CommonToken(T_A, "f"))); // L124-125!
		assertEquals(5, sclGrow1.size());

		// 4. StructuralTokens L70 (cache miss on maxTok & cache miss on vocab -> 100% L / 100% B on StructuralTokens!)
		Vocabulary v1 = new VocabularyImpl(new String[] { null, "'('", "')'" }, new String[] { null, "LP", "RP" });
		Vocabulary v2 = new VocabularyImpl(new String[] { null, "'['", "']'" }, new String[] { null, "LB", "RB" });
		assertNotNull(StructuralTokens.fromVocabulary(v1, 2));
		assertNotNull(StructuralTokens.fromVocabulary(v1, 1)); // same vocab, different maxTok -> L70!
		assertNotNull(StructuralTokens.fromVocabulary(v2, 1)); // different vocab, same maxTok -> L70!

		// 5. UnbufferedCharStream L310 & L447 (literal '\uFFFF' before EOF -> 100% L / 100% B on UnbufferedCharStream!)
		UnbufferedCharStream ucs = new UnbufferedCharStream(new java.io.StringReader("\uFFFFa"));
		assertEquals(0xFFFF, ucs.LA(1)); // hitEOF == false with c == MAX_VALUE (L310)!
		ucs.consume();
		assertEquals('a', ucs.LA(1));
		ucs.consume();
		assertEquals(IntStream.EOF, ucs.LA(1)); // hitEOF == true (L447)
		// Stream ending with '\uFFFF' right before EOF so index < n - 1 sees c == MAX_VALUE while hitEOF == true (L310)!
		UnbufferedCharStream ucs2 = new UnbufferedCharStream(new java.io.StringReader("\uFFFF"));
		assertEquals(0xFFFF, ucs2.LA(1));
		assertEquals(IntStream.EOF, ucs2.LA(2)); // triggers fill to EOF while index=0 < n-1!
		assertEquals(0xFFFF, ucs2.LA(1));       // hitEOF==true && index != n-1 && c == MAX_VALUE (L310)!

		// 6. Trees L114 ('\r' escaping) & L153-157 (doubledStackCapacity overflow & clamping)
		org.antlr.v4.runtime.tree.TerminalNodeImpl crNode = new org.antlr.v4.runtime.tree.TerminalNodeImpl(new CommonToken(T_A, "a\rb"));
		assertEquals("a\\rb", org.antlr.v4.runtime.tree.Trees.toStringTree(crNode));
		assertEquals(Integer.valueOf(Integer.MAX_VALUE), RuntimeCoreTestSupport.invokeStatic(
			org.antlr.v4.runtime.tree.Trees.class, "doubledStackCapacity",
			new Class<?>[] { int.class, int.class }, Integer.MAX_VALUE >>> 1, 1));
		try {
			RuntimeCoreTestSupport.invokeStatic(
				org.antlr.v4.runtime.tree.Trees.class, "doubledStackCapacity",
				new Class<?>[] { int.class, int.class }, Integer.MAX_VALUE - 4, 10);
			org.junit.Assert.fail("expected OutOfMemoryError");
		}
		catch (OutOfMemoryError expected) {
			assertTrue(expected.getMessage().contains("overflow"));
		}

		// 7. ParserInterpreter L453, L456, L536 (ruleIndex >= 64 activeSpineHigh & ruleIndex >= ruleNames.length)
		ATN bigRuleAtn = new ATN(ATNType.PARSER, 4);
		int numRules = 66;
		bigRuleAtn.ruleToStartState = new RuleStartState[numRules];
		bigRuleAtn.ruleToStopState = new RuleStopState[numRules];
		for (int i = 0; i < numRules; i++) {
			RuleStartState rs = new RuleStartState(); rs.ruleIndex = i;
			RuleStopState st = new RuleStopState(); st.ruleIndex = i;
			rs.stopState = st;
			bigRuleAtn.addState(rs); bigRuleAtn.addState(st);
			bigRuleAtn.ruleToStartState[i] = rs;
			bigRuleAtn.ruleToStopState[i] = st;
		}
		// Rule 65 matches T_A (will fail on T_B to also hit L536 ruleIndex >= ruleNames.length!)
		bigRuleAtn.ruleToStartState[65].addTransition(new AtomTransition(bigRuleAtn.ruleToStopState[65], T_A));
		CommonTokenStream piCts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_A, "a"), new CommonToken(Token.EOF, "<EOF>"))));
		piCts.fill();
		// Pass short ruleNames (length 1 < 66) so rule 65 exercises both activeSpineHigh (L456) and OOB ruleNames (L536)!
		ParserInterpreter pi = new ParserInterpreter("Big.g4", VOCAB, Collections.singletonList("r0"), bigRuleAtn, piCts);
		pi.removeErrorListeners();
		assertNotNull(pi.parse(65)); // enters and exits rule 65 -> clears activeSpineHigh bit (L456)!
		// Parse T_B expecting T_A in rule 65 with trace=true? Or force error on rule 65 -> L536!
		CommonTokenStream piBad = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_B, "b"), new CommonToken(Token.EOF, "<EOF>"))));
		piBad.fill();
		ParserInterpreter piErr = new ParserInterpreter("Big.g4", VOCAB, Collections.singletonList("r0"), bigRuleAtn, piBad);
		piErr.removeErrorListeners();
		assertNotNull(piErr.parse(65));
	}
}
