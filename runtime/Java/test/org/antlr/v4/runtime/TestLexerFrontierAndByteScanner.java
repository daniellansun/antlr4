/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.antlr.v4.runtime.LexerTestSupport.AtnBuilder;
import static org.antlr.v4.runtime.LexerTestSupport.ExplicitOptOutSim;
import static org.antlr.v4.runtime.LexerTestSupport.PredFn;
import static org.antlr.v4.runtime.LexerTestSupport.TestLexer;
import static org.antlr.v4.runtime.LexerTestSupport.assertTokenListParity;
import static org.antlr.v4.runtime.LexerTestSupport.buildJavaLikeAtn;
import static org.antlr.v4.runtime.LexerTestSupport.chars16Stream;
import static org.antlr.v4.runtime.LexerTestSupport.formatTok;
import static org.antlr.v4.runtime.LexerTestSupport.newInterpreter;
import static org.antlr.v4.runtime.LexerTestSupport.setOf;
import static org.antlr.v4.runtime.LexerTestSupport.warmDfa;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link CodePointFrontierScanner}, {@code FlatLexerByteScanner},
 * {@code FlatLexerTableSupport}, cold-DFA in-place edge resolution, atomic
 * bailout invariants, and non-ASCII BMP predicate-edge caching.
 */
public class TestLexerFrontierAndByteScanner {

	private static ATN buildIter1Atn(boolean blockSkip, boolean wsHidden) {
		IntervalSet idChars = IntervalSet.of('a', 'z');
		idChars.add('A', 'Z');
		idChars.add('0', '9');
		idChars.add('_');
		AtnBuilder b = new AtnBuilder().actions(LexerSkipAction.INSTANCE, new LexerChannelAction(Lexer.HIDDEN))
			.atom(1, ';')
			.plus(2, idChars);
		if (blockSkip) {
			b.delimited(3, "[", IntervalSet.of(']'), "]", 0);
		}
		else {
			b.delimited(3, "[", IntervalSet.of(']'), "]");
		}
		b.plus(4, setOf(' ', '\t', '\r', '\n', '\f'), wsHidden ? 1 : 0);
		b.delimited(5, "#", setOf('\r', '\n'), "", 1);
		return b.build();
	}

	private static ATN buildLargeCompressedAtn() {
		AtnBuilder b = new AtnBuilder().actions(LexerSkipAction.INSTANCE, new LexerChannelAction(Lexer.HIDDEN));
		for (int i = 0; i < 47; i++) {
			b.literal(i + 1, "k" + (char) ('0' + (i / 10)) + (char) ('0' + (i % 10)));
		}
		b.atom(48, ';');
		b.delimited(49, "~", IntervalSet.of('\n'), "", 1);
		IntervalSet idChars = IntervalSet.of('a', 'z');
		idChars.add('A', 'Z');
		idChars.add('0', '9');
		idChars.add('_');
		idChars.add(0xE9);
		b.plus(50, idChars);
		b.plus(51, setOf(' ', '\t', '\r', '\n'), 0);
		b.atom(52, '\r');
		return b.build();
	}

	private static List<String> referenceFormatted(ATN atn, String text, boolean discardHidden) {
		TestLexer lex = new TestLexer(atn, CharStreams.fromString(text));
		List<String> out = new ArrayList<String>();
		while (true) {
			Token t = lex.nextToken();
			if (discardHidden && t.getType() != Token.EOF && t.getChannel() != Token.DEFAULT_CHANNEL) {
				continue;
			}
			out.add(formatTok(t));
			if (t.getType() == Token.EOF) {
				break;
			}
		}
		return out;
	}

	@Test
	public void testFrontierStringMatcherAndFlatByteScannerCrlfAndCompressedParity() {
		String input = "alpha ;   beta; [line1\r\nline2\r\nline3\rline4\nline5]  gamma  # comment\r\n  delta ;   ";
		ATN atnSkip = buildIter1Atn(true, false);
		List<String> expAll = referenceFormatted(atnSkip, input, false);
		List<String> expOn = referenceFormatted(atnSkip, input, true);

		for (int pass = 0; pass < 3; pass++) {
			CommonTokenStream cts = new CommonTokenStream(new TestLexer(atnSkip, CharStreams.fromString(input)));
			List<String> actualOn = new ArrayList<String>();
			while (true) {
				Token lt1 = cts.LT(1);
				if (lt1.getType() != Token.EOF) {
					assertTrue(cts.nextOnChannelIndexAndType(lt1.getTokenIndex()) >= 0L);
				}
				actualOn.add(formatTok(lt1));
				if (lt1.getType() == Token.EOF) break;
				cts.consume();
			}
			assertEquals(expOn, actualOn);
			List<String> actualAll = new ArrayList<String>();
			for (Token t : cts.getTokens()) actualAll.add(formatTok(t));
			assertEquals(expAll, actualAll);
		}

		ATN atnBlock = buildIter1Atn(false, true);
		List<String> expDisc = referenceFormatted(atnBlock, input, true);
		for (int pass = 0; pass < 3; pass++) {
			CommonTokenStream cts = new CommonTokenStream(new TestLexer(atnBlock, CharStreams.fromString(input)));
			cts.setDiscardOffChannelTokens(true);
			List<String> actual = new ArrayList<String>();
			while (true) {
				Token lt1 = cts.LT(1);
				actual.add(formatTok(lt1));
				if (lt1.getType() == Token.EOF) break;
				cts.consume();
			}
			assertEquals(expDisc, actual);
		}

		// Oversized 8-bit byte[] (array.length > limit) + FlatLexerByteScanner warmup & non-ASCII bailout
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < 400; i++) {
			sb.append("ident").append(i).append(" ; [c1\r\nc2\rc3\nc4] # note\r\n   foo_bar ;\t\f\r\n");
		}
		sb.append("tail ; [caf\u00e9\r\nok] end ;");
		String text = sb.toString();
		byte[] raw = text.getBytes(StandardCharsets.ISO_8859_1);
		byte[] padded = new byte[raw.length + 64];
		System.arraycopy(raw, 0, padded, 0, raw.length);
		for (int i = raw.length; i < padded.length; i++) padded[i] = ';';

		for (boolean wsHidden : new boolean[] { false, true }) {
			for (boolean discardHidden : new boolean[] { false, true }) {
				ATN atn = buildIter1Atn(false, wsHidden);
				List<String> exp = referenceFormatted(atn, text, discardHidden);
				for (int pass = 0; pass < 6; pass++) {
					CodePointBuffer buf = CodePointBuffer.withBytes((ByteBuffer) ByteBuffer.wrap(padded).limit(raw.length));
					CommonTokenStream cts = new CommonTokenStream(new TestLexer(atn, CodePointCharStream.fromBuffer(buf, "bytes.txt")));
					cts.setDiscardOffChannelTokens(discardHidden);
					cts.fill();
					List<String> actual = new ArrayList<String>();
					for (Token t : cts.getTokens()) {
						if (discardHidden && t.getType() != Token.EOF && t.getChannel() != Token.DEFAULT_CHANNEL) continue;
						actual.add(formatTok(t));
					}
					assertEquals(exp, actual);
				}
			}
		}

		// 52-rule compressed FlatLexerTable + CR-only self-loop + scanFlatBytePage bounds guards
		ATN bigAtn = buildLargeCompressedAtn();
		StringBuilder longId = new StringBuilder();
		for (int i = 0; i < 270; i++) longId.append('a');
		StringBuilder longLine = new StringBuilder();
		for (int i = 0; i < 1040; i++) longLine.append(' ');
		String unit = "k01 k25 k45 ; \r\n~body\r\n~bare\rmore\n\r\r\n" + longId + " ;\n" + longLine + "k10 ;\ncaf\u00e9 k02 ;\n";
		StringBuilder rep = new StringBuilder();
		for (int r = 0; r < 12; r++) rep.append(unit);
		String bigInput = rep.toString();

		List<String> expAllBig = new ArrayList<String>();
		List<String> expDefBig = new ArrayList<String>();
		TestLexer ref16 = new TestLexer(bigAtn, chars16Stream(bigInput));
		for (Token t = ref16.nextToken(); t.getType() != Token.EOF; t = ref16.nextToken()) {
			expAllBig.add(formatTok(t));
			if (t.getChannel() == Token.DEFAULT_CHANNEL) expDefBig.add(formatTok(t));
		}

		byte[] latin1 = bigInput.getBytes(StandardCharsets.ISO_8859_1);
		for (int pass = 0; pass < 8; pass++) {
			boolean disc = (pass % 2 == 0);
			CodePointCharStream cs8 = CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(latin1)), "b8");
			BufferedTokenStream bts = disc ? new CommonTokenStream(new TestLexer(bigAtn, cs8))
				: new BufferedTokenStream(new TestLexer(bigAtn, cs8));
			bts.fill();
			List<String> actual = new ArrayList<String>();
			for (Token t : bts.getTokens()) {
				if (t.getType() == Token.EOF) break;
				if (disc && t.getChannel() != Token.DEFAULT_CHANNEL) continue;
				actual.add(formatTok(t));
			}
			assertEquals(disc ? expDefBig : expAllBig, actual);
		}
		BufferedTokenStream strBts = new BufferedTokenStream(new TestLexer(bigAtn, CharStreams.fromString(bigInput)));
		strBts.fill();
		List<String> actualStr = new ArrayList<String>();
		for (Token t : strBts.getTokens()) {
			if (t.getType() == Token.EOF) break;
			actualStr.add(formatTok(t));
		}
		assertEquals(expAllBig, actualStr);

		DFA modeDfa = bigAtn.modeToDFA[0];
		TestLexer tinyLex = new TestLexer(bigAtn, CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(latin1))));
		long[] page = new long[256];
		assertEquals(3L, (modeDfa.scanFlatBytePage(latin1, (((long) latin1.length) << 32) | ((-1) & 0xFFFFFFFFL),
			page, tinyLex.getInterpreter(), (256 << 14) | 1) >>> 16) & 0xFL);
		assertEquals(3L, (modeDfa.scanFlatBytePage(latin1, ((long) (latin1.length + 10)) << 32,
			page, tinyLex.getInterpreter(), (256 << 14) | 1) >>> 16) & 0xFL);
		assertEquals(3L, (modeDfa.scanFlatBytePage(latin1, ((long) latin1.length) << 32,
			page, tinyLex.getInterpreter(), (256 << 14) | 3) >>> 16) & 0xFL);
	}

	@Test
	public void testWarmFrontierParityAtomicBailoutEofRuleAndPredEdgeCache() {
		// 1. Warm Java-like skip, hidden, hidden-discard & Groovy-like newline parity
		ATN skipAtn = buildJavaLikeAtn(false);
		ATN hiddenAtn = buildJavaLikeAtn(true);
		String warm = "alpha beta ( ) ; == // c1\n/* b1\n * b2\n */ \"hi\tthere\"\r\n   gamma";
		warmDfa(skipAtn, warm);
		warmDfa(hiddenAtn, warm);

		String[] inputs = {
			"alpha(beta); == gamma",
			"   alpha\n    beta\r\n\t\fgamma // note\twith\ttab\n/* multi\n * line\n */ (alpha);",
			"alpha // \u00a9 non-ascii\n\"str\twith\ttab \u4e2d\" beta",
			"alpha   ", "a", "/* trailing comment */", "alpha\rbeta\r\ngamma\ndelta"
		};
		for (String text : inputs) {
			assertFrontierParity(skipAtn, text, false, false);
			assertFrontierParity(hiddenAtn, text, false, false);
			assertFrontierParity(hiddenAtn, text, true, false);
		}

		ATN groovyAtn = new AtnBuilder().actions(LexerSkipAction.INSTANCE)
			.plusRange(1, 'a', 'z').atom(2, '(').atom(3, ')').atom(4, ';')
			.plus(5, IntervalSet.of('\n')).plus(6, setOf(' ', '\t'), 0).build();
		warmDfa(groovyAtn, "foo \t bar\n\nbaz();\n");
		assertFrontierParity(groovyAtn, "foo  bar\n\n\tbaz(qux)\nend", false, false);

		// 2. Atomic zero-mutation bailout (non-ASCII, non-default channel, EOF-only whitespace)
		String bailText = "   // comment\n\u00e9alpha";
		CodePointCharStream.CodePointStringCharStream in1 = asStr(bailText);
		LexerInterpreter lex1 = newInterpreter(skipAtn, in1);
		assertNull(CodePointFrontierScanner.nextStreamToken(lex1, in1, Token.DEFAULT_CHANNEL, false, 0, false));
		assertEquals(0, in1.position);
		assertEquals(1, lex1.getInterpreter().getLine());
		assertEquals(0, lex1.getInterpreter().getCharPositionInLine());

		CodePointCharStream.CodePointStringCharStream in2 = asStr("alpha;");
		assertNull(CodePointFrontierScanner.nextStreamToken(newInterpreter(skipAtn, in2), in2, 2, false, 0, false));
		assertEquals(0, in2.position);

		CodePointCharStream.CodePointStringCharStream in3 = asStr("   \n  ");
		assertNull(CodePointFrontierScanner.nextStreamToken(newInterpreter(skipAtn, in3), in3, Token.DEFAULT_CHANNEL, false, 0, false));
		assertEquals(0, in3.position);

		// 3. Final token sets _hitEOF parity (1-char terminal & multi-char sealed) + explicit EOF rule
		CodePointCharStream.CodePointStringCharStream semiIn = asStr(";");
		LexerInterpreter semiLex = newInterpreter(skipAtn, semiIn);
		CommonToken semiTok = CodePointFrontierScanner.nextStreamToken(semiLex, semiIn, Token.DEFAULT_CHANNEL, false, 0, false);
		assertEquals(4, semiTok.getType());
		assertEquals(1, semiIn.position);
		assertTrue(semiLex._hitEOF);

		CodePointCharStream.CodePointStringCharStream idIn = asStr("alpha");
		LexerInterpreter idLex = newInterpreter(skipAtn, idIn);
		CommonToken idTok = CodePointFrontierScanner.nextStreamToken(idLex, idIn, Token.DEFAULT_CHANNEL, false, 0, false);
		assertEquals(1, idTok.getType());
		assertEquals(5, idIn.position);
		assertTrue(idLex._hitEOF);

		ATN eofRuleAtn = new AtnBuilder().plusRange(1, 'a', 'z').atom(2, ';').atom(3, IntStream.EOF).build();
		warmDfa(eofRuleAtn, "alpha;");
		for (String s : new String[] { "", "alpha;", "alpha" }) {
			assertFrontierParity(eofRuleAtn, s, false, false);
		}

		// 4. Non-ASCII BMP predicate-edge cache + re-entrant pool + clearDFA invalidation
		AtnBuilder pb = new AtnBuilder();
		RuleStartState pr0 = pb.beginRule(1);
		BasicState p0 = pb.add(new BasicState(), 0);
		BasicState p1 = pb.add(new BasicState(), 0);
		pr0.addTransition(new RangeTransition(p0, 128, 0xFFFF));
		p0.addTransition(new PredicateTransition(p1, 0, 0, false));
		p1.addTransition(new EpsilonTransition(pr0.stopState));
		final ATN predAtn = pb.range(2, 128, 0xFFFF).build();

		final boolean[] allowPred = { true };
		final boolean[] reenterOnce = { true };
		PredFn predFn = new PredFn() {
			@Override public boolean test(TestLexer l, int r, int p) {
				if (reenterOnce[0]) {
					reenterOnce[0] = false;
					TestLexer nested = new TestLexer(predAtn, CharStreams.fromString("\u00a9"), null, new PredFn() {
						@Override public boolean test(TestLexer nl, int nr, int np) { return false; }
					});
					assertEquals(2, nested.nextToken().getType());
				}
				return allowPred[0];
			}
		};
		assertEquals(1, new TestLexer(predAtn, CharStreams.fromString("\u03bc\u00a9"), null, predFn).nextToken().getType());
		allowPred[0] = false;
		assertEquals(2, new TestLexer(predAtn, CharStreams.fromString("\u03bc"), null, predFn).nextToken().getType());
		allowPred[0] = true;
		assertEquals(1, new TestLexer(predAtn, CharStreams.fromString("\u03bc"), null, predFn).nextToken().getType());
		allowPred[0] = false;
		assertEquals(2, new TestLexer(predAtn, CharStreams.fromString("\u03bc"), null, predFn).nextToken().getType());
		predAtn.clearDFA();
		allowPred[0] = true;
		assertEquals(1, new TestLexer(predAtn, CharStreams.fromString("\u03bc"), null, predFn).nextToken().getType());
	}

	@Test
	public void testColdDfaResolutionIneligibleGuardsAtomicRollbackAndTabOnlySkip() {
		// 1. nextStringToken rejects cold s0 == null, non-default channel, _hitEOF, _token, _text, clearDFA
		ATN coldAtn = buildJavaLikeAtn(false);
		CodePointCharStream.CodePointStringCharStream cs = asStr("alpha;");
		LexerInterpreter lex = newInterpreter(coldAtn, cs);
		assertNull(CodePointFrontierScanner.nextStreamToken(lex, cs, Token.DEFAULT_CHANNEL, false, 0, false));
		assertEquals(0, cs.position);
		assertEquals(1, lex.nextToken().getType());
		assertNotNull(coldAtn.modeToDFA[0].s0.get());

		assertNull(CodePointFrontierScanner.nextStreamToken(lex, cs, 1, false, 0, false));
		lex._hitEOF = true;
		assertNull(CodePointFrontierScanner.nextStreamToken(lex, cs, Token.DEFAULT_CHANNEL, false, 0, false));
		lex._hitEOF = false;
		lex._token = new CommonToken(1);
		assertNull(CodePointFrontierScanner.nextStreamToken(lex, cs, Token.DEFAULT_CHANNEL, false, 0, false));
		lex._token = null;
		lex._text = "override";
		assertNull(CodePointFrontierScanner.nextStreamToken(lex, cs, Token.DEFAULT_CHANNEL, false, 0, false));
		lex._text = null;
		coldAtn.clearDFA();
		assertNull(CodePointFrontierScanner.nextStreamToken(lex, cs, Token.DEFAULT_CHANNEL, false, 0, false));

		// 2. Cold-start streaming & fill() parity for skip and hidden-discard
		String sample = "alpha beta (gamma); == \"hello\tworld\"\n    delta // line \u00a9\r\n/* multi\n * block */\n  omega";
		ATN skipAtn = buildJavaLikeAtn(false);
		ATN hidAtn = buildJavaLikeAtn(true);
		assertFrontierParity(skipAtn, sample, false, false);
		skipAtn.clearDFA();
		assertFrontierParity(skipAtn, sample, false, true);
		skipAtn.clearDFA();
		newInterpreter(skipAtn, CharStreams.fromString(";")).nextToken();
		assertFrontierParity(skipAtn, sample, false, false);
		assertFrontierParity(hidAtn, sample, true, false);
		hidAtn.clearDFA();
		assertFrontierParity(hidAtn, sample, true, true);

		// 3. Atomic rollback after cold edge '/' + '*' followed by non-ASCII + >=256-char compact page in cold fill()
		ATN rbAtn = buildJavaLikeAtn(false);
		newInterpreter(rbAtn, CharStreams.fromString(";")).nextToken();
		DFAState ds0 = rbAtn.modeToDFA[0].s0.get();
		assertNull(ds0.getLexerTarget('/'));
		String rbText = "   /* cold \u00e9 */ alpha";
		CodePointCharStream.CodePointStringCharStream rbIn = asStr(rbText);
		LexerInterpreter rbLex = newInterpreter(rbAtn, rbIn);
		assertNull(CodePointFrontierScanner.scanAsciiToken(rbLex, rbIn, ds0, -1, true));
		assertEquals(0, rbIn.position);
		assertEquals(1, rbLex.getInterpreter().getLine());
		assertEquals(0, rbLex.getInterpreter().getCharPositionInLine());
		assertNotNull(ds0.getLexerTarget('/'));
		assertFrontierParity(rbAtn, rbText, false, false);

		StringBuilder longId = new StringBuilder();
		for (int i = 0; i < 300; i++) longId.append('a');
		CommonTokenStream longFill = new CommonTokenStream(newInterpreter(rbAtn, CharStreams.fromString("alpha " + longId + " beta")));
		longFill.fill();
		assertTrue(longFill.fastTokens.isCompactPackedPage(0));
		assertEquals(300, longFill.get(1).getStopIndex() - longFill.get(1).getStartIndex() + 1);

		// 4. Cold-edge predicate sees exact token start coordinates & bails on mutation + space-then-CRLF skipLeadingRun
		AtnBuilder pb = new AtnBuilder().actions(LexerSkipAction.INSTANCE).atom(1, 'a');
		RuleStartState pr1 = pb.beginRule(2);
		BasicState p1 = pb.add(new BasicState(), 1);
		BasicState p2 = pb.add(new BasicState(), 1);
		pr1.addTransition(new AtomTransition(p1, 'p'));
		p1.addTransition(new PredicateTransition(p2, 1, 0, false));
		p2.addTransition(new AtomTransition(pr1.stopState, 'x'));
		ATN predAscii = pb.plus(3, setOf(' ', '\n'), 0).build();

		final int[] obs = { -1, -1, -1 };
		final boolean[] mut = { false };
		PredFn pf = new PredFn() {
			@Override public boolean test(TestLexer l, int r, int p) {
				obs[0] = l._tokenStartCharIndex;
				obs[1] = l._tokenStartLine;
				obs[2] = l._tokenStartCharPositionInLine;
				if (mut[0]) l._text = "mutated";
				return true;
			}
		};
		assertEquals(1, new TestLexer(predAscii, CharStreams.fromString("a"), null, pf).nextToken().getType());
		CommonTokenStream pCts = new CommonTokenStream(new TestLexer(predAscii, CharStreams.fromString("a\n   px"), null, pf));
		assertEquals(1, pCts.LT(1).getType());
		pCts.consume();
		assertEquals(2, pCts.LT(1).getType());
		assertEquals(5, obs[0]);
		assertEquals(2, obs[1]);
		assertEquals(3, obs[2]);

		predAscii.clearDFA();
		new TestLexer(predAscii, CharStreams.fromString("a"), null, pf).nextToken();
		mut[0] = true;
		CodePointCharStream.CodePointStringCharStream pIn2 = asStr("   px");
		assertNull(CodePointFrontierScanner.scanAsciiToken(new TestLexer(predAscii, pIn2, null, pf), pIn2,
			predAscii.modeToDFA[0].s0.get(), -1, true));
		assertEquals(0, pIn2.position);

		ATN javaAtn = buildJavaLikeAtn(false);
		warmDfa(javaAtn, "foo \r\n bar\n");
		CodePointCharStream.CodePointStringCharStream crlfIn = asStr("  \r\n\r\n    foo");
		CommonToken crlfTok = CodePointFrontierScanner.nextStreamToken(newInterpreter(javaAtn, crlfIn), crlfIn, Token.DEFAULT_CHANNEL, false, 0, false);
		assertEquals(1, crlfTok.getType());
		assertEquals(10, crlfTok.getStartIndex());
		assertEquals(3, crlfTok.getLine());
		assertEquals(4, crlfTok.getCharPositionInLine());
		assertFrontierParity(javaAtn, "  \r\n\r\n    foo  \r\n  bar", false, false);

		// 5. Tab-only skip grammar does not falsely skip significant spaces
		ATN tabOnly = new AtnBuilder().actions(LexerSkipAction.INSTANCE)
			.plusRange(1, 'a', 'z').atom(2, ' ').plus(3, IntervalSet.of('\t'), 0).build();
		warmDfa(tabOnly, "\tabc def\t");
		assertFrontierParity(tabOnly, "\t alpha beta \t\tgamma ", false, false);
		assertFrontierParity(tabOnly, "\t alpha beta \t\tgamma ", false, true);
	}

	@Test
	public void testFrontierScannerLeadingSkipGuardsExtendedSkipAndColdEdgeMutationMatrix() {
		// 1. scanAsciiToken early guards + nextStringToken discardOff true/false
		ATN spTabAtn = buildFrontierEdgeAtn(true, false, false);
		warmDfa(spTabAtn, " a\tb m x y");
		DFAState ds0 = spTabAtn.modeToDFA[0].s0.get();

		CodePointCharStream.CodePointStringCharStream strIn = asStr(" a b");
		TestLexer nstLex = new TestLexer(spTabAtn, strIn);
		assertEquals(1, CodePointFrontierScanner.nextStreamToken(nstLex, strIn, 0, true, 0, false).getType());
		assertEquals(6, CodePointFrontierScanner.nextStreamToken(nstLex, strIn, 0, false, 1, false).getType());

		CodePointCharStream.CodePointStringCharStream fIn = asStr("a b");
		TestLexer fLex = new TestLexer(spTabAtn, fIn);
		TestLexer slowLex = new TestLexer(spTabAtn, fIn);
		slowLex._interp = new ExplicitOptOutSim(slowLex, spTabAtn);
		assertNull(CodePointFrontierScanner.scanAsciiToken(slowLex, fIn, ds0, -1, true));
		DFAState acceptDs0 = new DFAState(spTabAtn.modeToDFA[0], new ATNConfigSet());
		acceptDs0.setAcceptState(new AcceptStateInfo(1));
		acceptDs0.markStaticLexerStart();
		assertNull(CodePointFrontierScanner.scanAsciiToken(fLex, fIn, acceptDs0, -1, true));
		assertNull(CodePointFrontierScanner.scanAsciiToken(fLex, fIn, new DFAState(spTabAtn.modeToDFA[0], new ATNConfigSet()), -1, true));

		// Pure space-tab skip: '\n' and !isDefaultSkipEligible
		ATN pureSpTab = new AtnBuilder().actions(LexerSkipAction.INSTANCE)
			.plus(1, IntervalSet.of('a')).plus(2, setOf(' ', '\t'), 0).build();
		warmDfa(pureSpTab, " \ta");
		DFAState stDs0 = pureSpTab.modeToDFA[0].s0.get();
		assertTrue(stDs0.hasFastSkipSpaceTabOnly());
		CodePointCharStream.CodePointStringCharStream sNl = asStr("\na");
		assertNull(CodePointFrontierScanner.scanAsciiToken(new TestLexer(pureSpTab, sNl), sNl, stDs0, -1, true));
		CodePointCharStream.CodePointStringCharStream sSp = asStr(" a");
		assertNull(CodePointFrontierScanner.scanAsciiToken(new TestLexer(pureSpTab, sSp) {
			@Override public void skip() { super.skip(); }
		}, sSp, stDs0, -1, true));

		// 2. Extended skip ([ \n] skip, [\t] hidden ch=1, multi-act 'm', custom-act 'x')
		ATN extAtn = buildFrontierEdgeAtn(true, true, false);
		warmDfa(extAtn, " \na\tb m x");
		DFAState extDs0 = extAtn.modeToDFA[0].s0.get();
		assertTrue(extDs0.hasFastSkipAny());

		CodePointCharStream.CodePointStringCharStream eIn = asStr(" a");
		assertNull(CodePointFrontierScanner.scanAsciiToken(new TestLexer(extAtn, eIn) {
			@Override public void skip() { super.skip(); }
		}, eIn, extDs0, 0, true));

		for (String inp : new String[] { " ", " \u00E9", " \r", " \n\u00E9", " \t", "ma", "xa", "\fa", "\t" }) {
			CodePointCharStream.CodePointStringCharStream ci = asStr(inp);
			assertNull("Expected bailout for: " + inp,
				CodePointFrontierScanner.scanAsciiToken(new TestLexer(extAtn, ci), ci, extDs0, 0, true));
		}
		CodePointCharStream.CodePointStringCharStream tabGood = asStr("\ta");
		CommonToken tabTok = CodePointFrontierScanner.scanAsciiToken(new TestLexer(extAtn, tabGood), tabGood, extDs0, 0, true);
		assertEquals(1, tabTok.getType());
		assertEquals(1, tabTok.getStartIndex());
		assertEquals(2, tabGood.index());
		CodePointCharStream.CodePointStringCharStream tabKeep1 = asStr("\ta");
		assertNull(CodePointFrontierScanner.scanAsciiToken(new TestLexer(extAtn, tabKeep1), tabKeep1, extDs0, 1, true));

		// 16385 newlines -> lineDelta >= (1 << 14)
		StringBuilder manyNl = new StringBuilder(16390);
		for (int i = 0; i < 16385; i++) manyNl.append('\n');
		manyNl.append('a');
		CodePointCharStream.CodePointStringCharStream nlIn = asStr(manyNl.toString());
		CommonToken nlTok = CodePointFrontierScanner.scanAsciiToken(new TestLexer(extAtn, nlIn), nlIn, extDs0, 0, true);
		assertEquals(16386, nlTok.getLine());

		// CR-only skip seeing '\r\n'
		ATN crOnlySkip = buildFrontierEdgeAtn(false, false, true);
		warmDfa(crOnlySkip, "\ra\tb");
		CodePointCharStream.CodePointStringCharStream crIn = asStr("\r\na");
		assertNull(CodePointFrontierScanner.scanAsciiToken(new TestLexer(crOnlySkip, crIn), crIn, crOnlySkip.modeToDFA[0].s0.get(), 0, true));
		assertEquals(0, crIn.index());

		// 3. EOF transition inside DFA loop + stale ds0 in resolveColdEdge
		AtnBuilder eofB = new AtnBuilder();
		RuleStartState sE = eofB.beginRule(1);
		BasicState m1 = eofB.add(new BasicState(), 0);
		BasicState m2 = eofB.add(new BasicState(), 0);
		sE.addTransition(new AtomTransition(m1, 'e'));
		m1.addTransition(new AtomTransition(m2, IntStream.EOF));
		m2.addTransition(new AtomTransition(sE.stopState, 'z'));
		ATN eofEdgeAtn = eofB.build();
		new TestLexer(eofEdgeAtn, CharStreams.fromString("e"), true).nextToken();
		CodePointCharStream.CodePointStringCharStream eOnly = asStr("e");
		assertNull(CodePointFrontierScanner.scanAsciiToken(new TestLexer(eofEdgeAtn, eOnly), eOnly, eofEdgeAtn.modeToDFA[0].s0.get(), -1, true));

		DFAState staleDs0 = new DFAState(extAtn.modeToDFA[0], new ATNConfigSet());
		staleDs0.markStaticLexerStart();
		CodePointCharStream.CodePointStringCharStream staleIn = asStr("a");
		assertNull(CodePointFrontierScanner.scanAsciiToken(new TestLexer(extAtn, staleIn), staleIn, staleDs0, -1, true));

		// 4. resolveColdEdge side-effect bailout matrix (all 8 mutation kinds) + in-loop cold-edge bailout
		for (int kind = 0; kind < 8; kind++) {
			final int mutKind = kind;
			AtnBuilder pB = new AtnBuilder();
			RuleStartState sP = pB.beginRule(1);
			BasicState pA = pB.add(new BasicState(), 0);
			BasicState pB2 = pB.add(new BasicState(), 0);
			sP.addTransition(new AtomTransition(pA, 'a'));
			pA.addTransition(new PredicateTransition(pB2, 0, 0, false));
			pB2.addTransition(new AtomTransition(sP.stopState, 'b'));
			ATN predAtn = pB.build();
			new TestLexer(predAtn, CharStreams.fromString("z"), true).nextToken();
			final CodePointCharStream.CodePointStringCharStream pIn = asStr("ab");
			TestLexer pLex = new TestLexer(predAtn, pIn, null, new PredFn() {
				@Override public boolean test(TestLexer l, int r, int p) {
					switch (mutKind) {
					case 0:
						l._input = CharStreams.fromString("other");
						break;
					case 1:
						l._mode = 1;
						break;
					case 2:
						l._token = new CommonToken(1, "t");
						break;
					case 3:
						l._text = "dirty";
						break;
					case 4:
						l._type = 9;
						break;
					case 5:
						l._channel = 2;
						break;
					case 6:
						l._hitEOF = true;
						break;
					case 7:
						pIn.position++;
						break;
					default: break;
					}
					return true;
				}
			});
			CommonToken res = CodePointFrontierScanner.scanAsciiToken(pLex, pIn, predAtn.modeToDFA[0].s0.get(), -1, true);
			if (mutKind < 7) assertNull(res);
			else assertEquals(1, res.getType());
		}

		// Cold-edge mutation inside DFA loop after step 1 ('a' -> 'b' -> {pred}? -> 'c')
		AtnBuilder lpB = new AtnBuilder();
		RuleStartState sLP = lpB.beginRule(1);
		BasicState lp1 = lpB.add(new BasicState(), 0);
		BasicState lp2 = lpB.add(new BasicState(), 0);
		BasicState lp3 = lpB.add(new BasicState(), 0);
		sLP.addTransition(new AtomTransition(lp1, 'a'));
		lp1.addTransition(new AtomTransition(lp2, 'b'));
		lp2.addTransition(new PredicateTransition(lp3, 0, 0, false));
		lp3.addTransition(new AtomTransition(sLP.stopState, 'c'));
		ATN lpAtn = lpB.build();
		new TestLexer(lpAtn, CharStreams.fromString("az"), true).nextToken();
		CodePointCharStream.CodePointStringCharStream lpIn = asStr("abc");
		TestLexer lpLex = new TestLexer(lpAtn, lpIn, null, new PredFn() {
			@Override public boolean test(TestLexer l, int r, int p) {
				l._text = "mutated-in-loop";
				return true;
			}
		});
		assertNull(CodePointFrontierScanner.scanAsciiToken(lpLex, lpIn, lpAtn.modeToDFA[0].s0.get(), -1, true));

		// 5. Frontier edge-mask probes: non-space skip, direct CR/non-ASCII, crFree '\n\r', CRLF +/- LF, bit-63 masks, 1<<20 spaces
		ATN lfOnly = new AtnBuilder().actions(LexerSkipAction.INSTANCE, new LexerChannelAction(1))
			.plus(1, IntervalSet.of('a')).plus(2, setOf('\t', '\n'), 0).plus(3, IntervalSet.of('\f'), 1).build();
		warmDfa(lfOnly, "\t\na\fa");
		DFA lfDfa = lfOnly.modeToDFA[0];
		DFAState lfDs0 = lfDfa.s0.get();
		lfDfa.initStaticFastSkipLo((1L << '\t') | (1L << '\n'));
		assertTrue(lfDs0.hasFastSkipAny());
		assertTrue(lfDfa.isFastSkipCrFree());
		for (String inp : new String[] { " a", "\u00E9a", "\ra", "\n\r" }) {
			CodePointCharStream.CodePointStringCharStream si = asStr(inp);
			assertNull(CodePointFrontierScanner.scanAsciiToken(new TestLexer(lfOnly, si), si, lfDs0, 0, true));
		}

		ATN crLfAtn = new AtnBuilder().actions(LexerSkipAction.INSTANCE)
			.plus(1, IntervalSet.of('a')).plus(2, setOf(' ', '\r', '\n'), 0).build();
		warmDfa(crLfAtn, "\r\na");
		DFA crLfDfa = crLfAtn.modeToDFA[0];
		DFAState crLfDs0 = crLfDfa.s0.get();
		crLfDfa.initStaticFastSkipLo((1L << ' ') | (1L << '\n'), true);
		CodePointCharStream.CodePointStringCharStream c1 = asStr("\r\na");
		CommonToken t1 = CodePointFrontierScanner.scanAsciiToken(new TestLexer(crLfAtn, c1), c1, crLfDs0, -1, true);
		assertEquals(2, t1.getLine());
		assertEquals(0, t1.getCharPositionInLine());
		crLfDfa.initStaticFastSkipLo(1L << ' ', true);
		CodePointCharStream.CodePointStringCharStream c2 = asStr("\r\na");
		CommonToken t2 = CodePointFrontierScanner.scanAsciiToken(new TestLexer(crLfAtn, c2), c2, crLfDs0, -1, true);
		assertEquals(2, t2.getLine());

		ATN negMaskAtn = new AtnBuilder().actions(LexerSkipAction.INSTANCE, new LexerChannelAction(1))
			.plus(1, IntervalSet.of('a')).plus(2, IntervalSet.of(' '), 0).plus(3, IntervalSet.of('\t'), 1).build();
		warmDfa(negMaskAtn, " a\ta");
		DFA negDfa = negMaskAtn.modeToDFA[0];
		negDfa.initStaticFastSkipLo((1L << ' ') | (1L << 63));
		negDfa.initStaticFastHiddenLo((1L << '\t') | (1L << 63), 1, false);
		CodePointCharStream.CodePointStringCharStream negIn = asStr(" a");
		assertEquals("a", CodePointFrontierScanner.scanAsciiToken(new TestLexer(negMaskAtn, negIn), negIn, negDfa.s0.get(), 0, true).getText());

		ATN bigRunAtn = new AtnBuilder().actions(LexerSkipAction.INSTANCE)
			.plus(1, IntervalSet.of('a')).plus(2, setOf(' ', '\n'), 0).build();
		warmDfa(bigRunAtn, " \na");
		char[] millionSp = new char[(1 << 20) + 1];
		java.util.Arrays.fill(millionSp, 0, 1 << 20, ' ');
		millionSp[1 << 20] = 'a';
		CodePointCharStream.CodePointStringCharStream bigIn = asStr(new String(millionSp));
		CommonToken bigTok = CodePointFrontierScanner.scanAsciiToken(new TestLexer(bigRunAtn, bigIn), bigIn, bigRunAtn.modeToDFA[0].s0.get(), -1, true);
		assertEquals(1 << 20, bigTok.getStartIndex());
	}

	private static ATN buildFrontierEdgeAtn(boolean skipSp, boolean skipLf, boolean skipCr) {
		IntervalSet skipSet = new IntervalSet();
		if (skipSp) skipSet.add(' ');
		if (skipLf) skipSet.add('\n');
		if (skipCr) skipSet.add('\r');
		if (skipSet.isNil()) skipSet.add('\f');
		return new AtnBuilder()
			.actions(LexerSkipAction.INSTANCE, new LexerChannelAction(1),
				new LexerCustomAction(3, 0), new LexerCustomAction(4, 1))
			.plus(1, IntervalSet.of('a'))
			.plus(2, skipSet, 0)
			.plus(3, IntervalSet.of('\t'), 1)
			.atom(4, 'x', 2)
			.atom(5, 'y', 3)
			.plus(6, IntervalSet.of('b'))
			.atom(7, 'm', 1, 2)
			.build();
	}

	private static void assertFrontierParity(ATN atn, String input, boolean discardOff, boolean useFill) {
		List<Token> ref = new ArrayList<Token>();
		LexerInterpreter refLex = newInterpreter(atn, CharStreams.fromString(input));
		Token t;
		do {
			t = refLex.nextToken();
			if (t.getType() == Token.EOF || t.getChannel() == Token.DEFAULT_CHANNEL) {
				ref.add(t);
			}
		} while (t.getType() != Token.EOF);

		CommonTokenStream cts = new CommonTokenStream(newInterpreter(atn, CharStreams.fromString(input)));
		if (discardOff) cts.setDiscardOffChannelTokens(true);
		if (useFill) cts.fill();
		List<Token> actual = new ArrayList<Token>();
		while (true) {
			Token lt1 = cts.LT(1);
			cts.LA(2);
			cts.LA(3);
			actual.add(lt1);
			if (lt1.getType() == Token.EOF) break;
			cts.consume();
		}
		assertTokenListParity(ref, actual);

		CommonTokenStream cts2 = new CommonTokenStream(newInterpreter(atn, CharStreams.fromString(input)));
		if (discardOff) cts2.setDiscardOffChannelTokens(true);
		int idx = -1;
		for (int i = 0; i < ref.size(); i++) {
			long packed = cts2.nextOnChannelIndexAndType(idx);
			assertTrue(packed >= 0L);
			assertEquals(ref.get(i).getType(), (int) packed);
			idx = (int) (packed >>> 32);
		}
	}

	private static CodePointCharStream.CodePointStringCharStream asStr(String s) {
		return (CodePointCharStream.CodePointStringCharStream) CharStreams.fromString(s);
	}

	private static CodePointCharStream.CodePoint8BitCharStream asBytes(String s) {
		byte[] b = s.getBytes(StandardCharsets.ISO_8859_1);
		CodePointBuffer buf = CodePointBuffer.withBytes(ByteBuffer.wrap(b));
		return (CodePointCharStream.CodePoint8BitCharStream) CodePointCharStream.fromBuffer(buf);
	}

	@Test
	public void testByteAndStringFrontierScannerEdgeBranches() {
		// 1. Byte scanner L58-59, L84, L89, L99-101, L123, L264, L281, L309
		// ATN with skip set {' ', '#', '\n'} (crFree=true, includes '#' in 33..63!), hidden set {'\t'}, and ID [a-z0-9]+
		IntervalSet skipSet = new IntervalSet();
		skipSet.add(' ');
		skipSet.add('#');
		skipSet.add('\n');
		ATN skipAndHid = new AtnBuilder()
			.actions(LexerSkipAction.INSTANCE, new LexerChannelAction(Token.HIDDEN_CHANNEL),
				new LexerChannelAction(2), new LexerCustomAction(4, 0))
			.plus(1, IntervalSet.of('a', 'z'))
			.plus(2, skipSet, 0)
			.plus(3, IntervalSet.of('\t'), 1)
			.atom(4, '!', 2, 3) // 2 actions -> isSimpleDiscardableAction length != 1 (L628)
			.plus(5, IntervalSet.of('0', '9'))
			.build();
		warmDfa(skipAndHid, "a  #\n\t0!");
		DFA dfa = skipAndHid.modeToDFA[0];
		DFAState ds0 = dfa.s0.get();
		assertNotNull(ds0);

		// L58: !interp.isFastStringReady()
		TestLexer optOutLex = new TestLexer(skipAndHid, asBytes("abc"));
		optOutLex.setInterpreter(new ExplicitOptOutSim(optOutLex, skipAndHid));
		assertNull(CodePointByteFrontierScanner.scanAsciiBytesToken(optOutLex, asBytes("abc"), ds0, 0, true));

		// L59: ds0.isAcceptState() == true & !ds0.isStaticLexerStart()
		DFAState syntheticAccept = new DFAState(dfa, new ATNConfigSet());
		syntheticAccept.setAcceptState(new AcceptStateInfo(1));
		TestLexer bLex = new TestLexer(skipAndHid, asBytes("abc"));
		assertNull(CodePointByteFrontierScanner.scanAsciiBytesToken(bLex, asBytes("abc"), syntheticAccept, 0, true));
		DFAState syntheticNonStatic = new DFAState(dfa, new ATNConfigSet());
		assertNull(CodePointByteFrontierScanner.scanAsciiBytesToken(bLex, asBytes("abc"), syntheticNonStatic, 0, true));

		// L84: ds0.hasFastSkipAny() && !recog.isDefaultSkipEligible()
		TestLexer customSkipLex = new TestLexer(skipAndHid, asBytes(" abc")) {
			@Override public void skip() { super.skip(); }
		};
		assertNull(CodePointByteFrontierScanner.scanAsciiBytesToken(customSkipLex, asBytes(" abc"), ds0, 0, true));

		// L89: ' ' at EOF (p == limit), ' ' + '#' (in skipLo < 64), ' ' + '0' (not in skipLo < 64), ' ' + 0xE9 (c < 0), ' ' + ' '
		String[] spaceCases = new String[] { " ", " #a", " 0", " \u00E9a", "  a", " a", "\ta", "\n\u00E9a", "\n\ra" };
		for (String sc : spaceCases) {
			CodePointCharStream.CodePoint8BitCharStream bs = asBytes(sc);
			TestLexer tl = new TestLexer(skipAndHid, bs);
			CodePointByteFrontierScanner.scanAsciiBytesToken(tl, bs, ds0, 0, true);
			CodePointByteFrontierScanner.scanAsciiBytesToken(tl, bs, ds0, -1, true);
		}
		// L99-101: skipLo without ' ' (skip ONLY '\n'), t == '\t' (hidden) with keepChannel >= 0 and -1
		ATN lfSkipOnly = buildFrontierEdgeAtn(false, true, false);
		warmDfa(lfSkipOnly, "a\n\tb");
		DFA dfaLf = lfSkipOnly.modeToDFA[0];
		DFAState ds0Lf = dfaLf.s0.get();
		for (String sc : new String[] { "\ta", " a", "\n\ta" }) {
			CodePointCharStream.CodePoint8BitCharStream bs = asBytes(sc);
			CodePointByteFrontierScanner.scanAsciiBytesToken(new TestLexer(lfSkipOnly, bs), bs, ds0Lf, 0, true);
			CodePointByteFrontierScanner.scanAsciiBytesToken(new TestLexer(lfSkipOnly, bs), bs, ds0Lf, -1, true);
		}

		// L281 & L309: skipSpaceTabRunBytes / skipLeadingRunBytes overflow (lineDelta >= 1<<14, c < 0)
		ATN spTabOnly = new AtnBuilder()
			.actions(LexerSkipAction.INSTANCE)
			.plus(1, IntervalSet.of('a', 'z'))
			.plus(2, setOf(' ', '\t'), 0)
			.build();
		warmDfa(spTabOnly, " \ta");
		DFA dfaSpTab = spTabOnly.modeToDFA[0];
		DFAState ds0SpTab = dfaSpTab.s0.get();
		// space-tab run followed by Latin-1 >= 0x80 (c < 0 at L281, c >= 128 at L516)
		CodePointCharStream.CodePoint8BitCharStream spNonAsciiB = asBytes(" \t\u00E9a");
		assertNull(CodePointByteFrontierScanner.scanAsciiBytesToken(new TestLexer(spTabOnly, spNonAsciiB), spNonAsciiB, ds0SpTab, 0, true));
		CodePointCharStream.CodePointStringCharStream spNonAsciiS = asStr(" \t\u0100a");
		assertNull(CodePointFrontierScanner.scanAsciiToken(new TestLexer(spTabOnly, spNonAsciiS), spNonAsciiS, ds0SpTab, 0, true));
		// lineDelta >= 16384 in skipLeadingRunBytes (L309)
		StringBuilder manyLf = new StringBuilder(16400);
		for (int i = 0; i < 16385; i++) {
			manyLf.append('\n');
		}
		manyLf.append('a');
		CodePointCharStream.CodePoint8BitCharStream manyLfBytes = asBytes(manyLf.toString());
		CommonToken afterManyLf = CodePointByteFrontierScanner.scanAsciiBytesToken(
			new TestLexer(lfSkipOnly, manyLfBytes), manyLfBytes, ds0Lf, 0, true);
		assertNotNull(afterManyLf);
		assertEquals(16386, afterManyLf.getLine());

		// L264 & L422: discardable skip/hidden token right at acceptIndex == limit (e.g., trailing '\t' hidden token)
		CodePointCharStream.CodePoint8BitCharStream endHidB = asBytes("\t");
		assertNull(CodePointByteFrontierScanner.scanAsciiBytesToken(new TestLexer(skipAndHid, endHidB), endHidB, ds0, 0, true));
		CodePointCharStream.CodePointStringCharStream endHidS = asStr("\t");
		assertNull(CodePointFrontierScanner.scanAsciiToken(new TestLexer(skipAndHid, endHidS), endHidS, ds0, 0, true));

		// 2. String scanner L603 (keepChannel>=0 && !isFastHiddenChannelEligible) & L628 (multi-action / same-channel)
		TestLexer customChLex = new TestLexer(skipAndHid, asStr("\ta")) {
			@Override public void setChannel(int c) { super.setChannel(c); }
		};
		assertEquals(0L, CodePointFrontierScanner.resolveLeadingMask(customChLex, dfa, ds0, 0, '\t'));
		// Trigger isSimpleDiscardableAction on multi-action '!' and same-channel hidden token (keepChannel == HIDDEN)
		CodePointCharStream.CodePointStringCharStream actStr = asStr("!a");
		assertNull(CodePointFrontierScanner.scanAsciiToken(new TestLexer(skipAndHid, actStr), actStr, ds0, 0, true));
		CodePointCharStream.CodePointStringCharStream sameChStr = asStr("\ta");
		assertNull(CodePointFrontierScanner.scanAsciiToken(new TestLexer(skipAndHid, sameChStr), sameChStr, ds0, Token.HIDDEN_CHANNEL, true));

		// L281, L309, L516: p >= (1 << 20) boundary in skipSpaceTabRunBytes, skipLeadingRunBytes, and skipSpaceTabRun
		int bigLen = (1 << 20) + 8;
		byte[] bigSpBytes = new byte[bigLen];
		java.util.Arrays.fill(bigSpBytes, 0, bigLen - 1, (byte) ' ');
		bigSpBytes[bigLen - 1] = (byte) 'a';
		CodePointCharStream.CodePoint8BitCharStream bigSpB =
			(CodePointCharStream.CodePoint8BitCharStream) CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(bigSpBytes)));
		CommonToken bigSpTokB = CodePointByteFrontierScanner.scanAsciiBytesToken(new TestLexer(spTabOnly, bigSpB), bigSpB, ds0SpTab, 0, true);
		assertNotNull(bigSpTokB);
		assertEquals(bigLen - 1, bigSpTokB.getStartIndex());
		// Also on skipAndHid (skipLeadingRunBytes p >= 1<<20)
		CodePointCharStream.CodePoint8BitCharStream bigSpB2 =
			(CodePointCharStream.CodePoint8BitCharStream) CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(bigSpBytes)));
		bigSpB2.position = 0;
		CommonToken bigLeadTok = CodePointByteFrontierScanner.scanAsciiBytesToken(new TestLexer(skipAndHid, bigSpB2), bigSpB2, ds0, 0, true);
		assertNotNull(bigLeadTok);
		assertEquals(bigLen - 1, bigLeadTok.getStartIndex());
		// String scanner skipSpaceTabRun p >= 1<<20 (L516)
		CodePointCharStream.CodePointStringCharStream bigSpS = asStr(new String(bigSpBytes, StandardCharsets.ISO_8859_1));
		CommonToken bigSpTokS = CodePointFrontierScanner.scanAsciiToken(new TestLexer(spTabOnly, bigSpS), bigSpS, ds0SpTab, 0, true);
		assertNotNull(bigSpTokS);
		assertEquals(bigLen - 1, bigSpTokS.getStartIndex());
	}
}
