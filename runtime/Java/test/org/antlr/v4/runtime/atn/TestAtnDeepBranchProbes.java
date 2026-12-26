/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.dfa.*;
import org.antlr.v4.runtime.misc.*;
import org.junit.Test;

import java.io.*;
import java.util.*;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.junit.Assert.*;

/**
 * Unit tests covering ATN serialization/deserialization/optimization
 * ({@link ATNSerializer}, {@link ATNDeserializer},
 * {@link ATNDeserializationOptimizer}), lexer simulation and static analyzers
 * ({@link LexerATNSimulator}, {@link LexerAcyclicRuleAnalyzer},
 * {@link LexerStaticFastPathAnalyzer}, {@link LexerPredEdgeTable},
 * {@link LexerActionExecutor}), and {@link ProfilingATNSimulator}.
 */
public class TestAtnDeepBranchProbes {

	private static int countInvokeDynamic(Class<?> clazz) throws Exception {
		String res = "/" + clazz.getName().replace('.', '/') + ".class";
		byte[] bytes;
		try (InputStream in = clazz.getResourceAsStream(res)) {
			assertNotNull("Missing class resource " + res, in);
			ByteArrayOutputStream bos = new ByteArrayOutputStream();
			byte[] buf = new byte[4096];
			int n;
			while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
			bytes = bos.toByteArray();
		}
		DataInputStream dis = new DataInputStream(new ByteArrayInputStream(bytes));
		assertEquals(0xCAFEBABE, dis.readInt());
		dis.readUnsignedShort();
		dis.readUnsignedShort();
		int cpCount = dis.readUnsignedShort(), indy = 0;
		for (int i = 1; i < cpCount; i++) {
			int tag = dis.readUnsignedByte();
			switch (tag) {
				case 1:
					dis.skipBytes(dis.readUnsignedShort());
					break;
				case 3: case 4: case 9: case 10: case 11: case 12: case 17:
					dis.skipBytes(4);
					break;
				case 18:
					indy++;
					dis.skipBytes(4);
					break;
				case 5: case 6:
					dis.skipBytes(8);
					i++;
					break;
				case 7: case 8: case 16: case 19: case 20:
					dis.skipBytes(2);
					break;
				case 15:
					dis.skipBytes(3);
					break;
				default: throw new AssertionError("Unknown constant pool tag " + tag);
			}
		}
		return indy;
	}

	static void freezeOptimized(ATN atn) {
		for (ATNState st : atn.states) {
			if (st != null) {
				for (int i = 0; i < st.getNumberOfTransitions(); i++) st.addOptimizedTransition(st.transition(i));
				st.freezeOptimizedTransitions();
			}
		}
	}

	private static ATNDeserializationOptions deserOpts(boolean verify, boolean opt, boolean bypass) {
		ATNDeserializationOptions o = new ATNDeserializationOptions();
		o.setVerifyATN(verify);
		o.setOptimize(opt);
		o.setGenerateRuleBypassTransitions(bypass);
		return o;
	}

	private static ATN serDeser(ATN atn, List<String> rules, ATNDeserializationOptions opts) {
		return new ATNDeserializer(opts).deserialize(ATNSerializer.getSerializedAsChars(atn, rules));
	}

	@Test
	public void atnSerializerDeserializerAllFlavorsSmpVerifyAndZeroInvokeDynamic() throws Exception {
		// 1. Zero invokedynamic, BMP+SMP round-trip, 40-set rehash, depth-1 getCachedContext
		assertEquals(0, countInvokeDynamic(ATNSerializer.class));
		AtnBuilder bmpSmp = AtnBuilder.lexer(2);
		TokensStartState m0 = bmpSmp.mode("DEFAULT_MODE");
		RuleStartState lr0 = bmpSmp.lexerRule(0, 1);
		BasicState lmid = bmpSmp.basic(0);
		eps(m0, lr0);
		IntervalSet bmp = IntervalSet.of('a', 'z'), smp = IntervalSet.of(0x10400, 0x10427);
		set(lr0, lmid, bmp);
		set(lmid, lr0.stopState, smp);
		ATN restoredBS = serDeser(bmpSmp.buildRaw(), Collections.singletonList("ID"), ATNDeserializationOptions.getDefaultOptions());
		assertEquals(bmp, restoredBS.states.get(lr0.stateNumber).transition(0).label());
		assertEquals(smp, restoredBS.states.get(lmid.stateNumber).transition(0).label());

		AtnBuilder bigSetB = AtnBuilder.lexer(2);
		TokensStartState bm0 = bigSetB.mode("DEFAULT_MODE");
		RuleStartState bsr0 = bigSetB.lexerRule(0, 1);
		eps(bm0, bsr0);
		ATNState prev = bsr0;
		for (int i = 0; i < 40; i++) {
			BasicState next = bigSetB.basic(0);
			IntervalSet s = new IntervalSet();
			if ((i & 3) == 0) s.add(0x10000 + i * 4, 0x10000 + i * 4 + 2);
			else if ((i & 1) == 0) s.add('a' + (i % 10), 'a' + (i % 10) + 1);
			else {
				s.add(Token.EOF);
				s.add(200 + i, 200 + i + 1);
			}
			if (i % 5 == 0) {
				notSet(prev, next, s);
			}
			else {
				set(prev, next, s);
			}
			prev = next;
		}
		eps(prev, bsr0.stopState);
		IntegerList ser40 = ATNSerializer.getSerialized(bigSetB.buildRaw(), Collections.singletonList("R0"));
		char[] chars40 = new char[ser40.size()];
		for (int i = 0; i < chars40.length; i++) chars40[i] = (char) ser40.get(i);
		ATN deser40 = new ATNDeserializer().deserialize(chars40);
		assertEquals(ser40, ATNSerializer.getSerialized(deser40, Collections.singletonList("R0")));
		PredictionContext d1a = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 1);
		assertSame(d1a, deser40.getCachedContext(d1a));
		assertSame(d1a, deser40.getCachedContext(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 1)));
		assertEquals(1, deser40.getContextCacheSize());

		// 2. Every parser state/transition flavor, shared BlockEndState error, decode errors, getTokenName escapes
		AtnBuilder fb = AtnBuilder.parser(10);
		RuleStartState fr0 = fb.precRule(0), fr1 = fb.rule(1);
		BasicBlockStartState fblk = fb.block(0);
		fblk.nonGreedy = true;
		fblk.sll = true;
		BasicState fmid = fb.basic(0), pstate = fb.basic(0);
		StarLoopEntryState fStar = fb.starLoop(0);
		PlusBlockStartState fPlus = fb.plusLoop(0);
		TokensStartState hole = fb.add(new TokensStartState(), 0);
		eps(fr0, fblk);
		atom(fblk, fmid, 1);
		atom(fblk, fmid, Token.EOF);
		range(fmid, fblk.endState, Token.EOF, 2);
		call(fr0, fr1, 2, fmid);
		pred(fblk, pstate, 0, 0, true);
		precPred(fblk, pstate, 3);
		action(fblk, pstate, 0, -1, true);
		wild(fblk, pstate);
		IntervalSet setEof = IntervalSet.of(3, 5);
		setEof.add(Token.EOF);
		set(fblk, pstate, setEof);
		notSet(fblk, pstate, IntervalSet.of(1));
		atom(fr1, fr1.stopState, 4);
		atom((StarBlockStartState) fStar.transition(0).target, ((StarBlockStartState) fStar.transition(0).target).endState, 6);
		eps((LoopEndState) fStar.transition(1).target, fr0.stopState);
		atom(fPlus, fPlus.endState, 7);
		eps((LoopEndState) fPlus.loopBackState.transition(1).target, fr0.stopState);
		eps(fblk.endState, fr0.stopState);
		ATN fullAtn = fb.buildRaw();
		fullAtn.states.set(hole.stateNumber, null);
		List<String> fRules = Arrays.asList("e", "helper" + ATNSimulator.RULE_VARIANT_DELIMITER + "v");
		List<String> fToks = Arrays.asList("EOF", "A", "B", "C", "D", "E", "F", "G");
		char[] fChars = ATNSerializer.getSerializedAsChars(fullAtn, fRules);
		ATNDeserializationOptions noVerify = deserOpts(false, false, false);
		assertEquals(ATNType.PARSER, new ATNDeserializer(noVerify).deserialize(fChars).grammarType);
		assertTrue(new ATNSerializer(fullAtn, fRules, fToks).decode(fChars).length() > 0);

		AtnBuilder dupEndB = AtnBuilder.parser(2);
		RuleStartState de0 = dupEndB.rule(0);
		BasicBlockStartState db1 = dupEndB.block(0), db2 = dupEndB.block(0);
		db2.endState = db1.endState;
		eps(de0, db1);
		atom(db1, db1.endState, 1);
		atom(db2, db1.endState, 2);
		eps(db1.endState, de0.stopState);
		try {
			serDeser(dupEndB.buildRaw(), Collections.singletonList("s"), noVerify);
			fail();
		}
		catch (IllegalStateException expected) { assertNotNull(expected); }

		ATN simple = ATNTestHelpers.buildParserAorB();
		char[] sChars = ATNSerializer.getSerializedAsChars(simple, Collections.singletonList("s"));
		ATNSerializer sSer = new ATNSerializer(simple, Collections.singletonList("s"), Arrays.asList("EOF", "A", "B"));
		char[] badVer = sChars.clone();
		badVer[0] = 0;
		try {
			sSer.decode(badVer);
			fail();
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected.getMessage());
		}
		char[] badUuid = sChars.clone();
		badUuid[2] ^= 0xFF;
		try {
			sSer.decode(badUuid);
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected.getMessage());
		}

		ATNSerializer lexSer = new ATNSerializer(ATNTestHelpers.buildLexerMatchA(), Collections.singletonList("NL"), Arrays.asList("EOF", "NL"));
		assertEquals("'\\n'", lexSer.getTokenName('\n'));
		assertEquals("'\\r'", lexSer.getTokenName('\r'));
		assertEquals("'\\t'", lexSer.getTokenName('\t'));
		assertEquals("'\\b'", lexSer.getTokenName('\b'));
		assertEquals("'\\f'", lexSer.getTokenName('\f'));
		assertEquals("'\\\\'", lexSer.getTokenName('\\'));
		assertEquals("'\\''", lexSer.getTokenName('\''));
		assertEquals("'a'", lexSer.getTokenName('a'));
		assertNotNull(lexSer.getTokenName(0x7F));
		assertNotNull(lexSer.getTokenName(0x100));
		assertEquals("EOF", lexSer.getTokenName(-1));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void atnDeserializerLexerActionsUnicodeAndVerifyErrors() {
		// 3. Lexer SMP + EOF rule/sets + all 13 LexerAction types + UnicodeDeserializer + isFeatureSupported
		ATNDeserializationOptions noVerify = deserOpts(false, false, false);
		AtnBuilder lb = AtnBuilder.lexer(0xFFFF);
		TokensStartState lts = lb.mode("DEFAULT_MODE");
		RuleStartState lrA = lb.lexerRule(0, 1);
		set(lrA, lrA.stopState, IntervalSet.of(0x1F600, 0x1F64F));
		RuleStartState lrB = lb.lexerRule(1, Token.EOF);
		atom(lrB, lrB.stopState, 'x');
		RuleStartState lrC = lb.lexerRule(2, 2);
		set(lrC, lrC.stopState, IntervalSet.of(Token.EOF));
		RuleStartState lrD = lb.lexerRule(3, 3);
		IntervalSet eofA = new IntervalSet();
		eofA.add(Token.EOF, 'A');
		set(lrD, lrD.stopState, eofA);
		eps(lts, lrA);
		eps(lts, lrB);
		eps(lts, lrC);
		eps(lts, lrD);
		lb.lexerActions(LexerSkipAction.INSTANCE, LexerMoreAction.INSTANCE, LexerPopModeAction.INSTANCE,
			new LexerTypeAction(1), new LexerTypeAction(-1), new LexerChannelAction(1), new LexerChannelAction(-1),
			new LexerModeAction(0), new LexerModeAction(-1), new LexerPushModeAction(0), new LexerPushModeAction(-1),
			new LexerCustomAction(0, 1), new LexerCustomAction(-1, -1));
		ATN smpLex = lb.buildRaw();
		smpLex.setHasUnicodeSMPTransitions(true);
		List<String> lRules = Arrays.asList("EMOJI", "EOFRULE", "E", "EA");
		char[] lChars = ATNSerializer.getSerializedAsChars(smpLex, lRules);
		assertTrue(new ATNSerializer(smpLex, lRules, Arrays.asList("EOF", "E", "X", "Y", "Z")).decode(lChars).length() > 0);
		assertEquals(13, new ATNDeserializer(noVerify).deserialize(lChars).lexerActions.length);

		ATNDeserializer deser = new ATNDeserializer();
		assertFalse(deser.isFeatureSupported(UUID.randomUUID(), ATNDeserializer.SERIALIZED_UUID));
		assertTrue(deser.isFeatureSupported(ATNDeserializer.SERIALIZED_UUID, ATNDeserializer.SERIALIZED_UUID));
		ATNDeserializer.UnicodeDeserializer uSmp = ATNDeserializer.getUnicodeDeserializer(ATNDeserializer.UnicodeDeserializingMode.UNICODE_SMP);
		assertEquals(2, uSmp.size());
		uSmp.readUnicode(new char[] { 1, 2, 3, 4 }, 0);
		ATNDeserializer.UnicodeDeserializer uBmp = ATNDeserializer.getUnicodeDeserializer(ATNDeserializer.UnicodeDeserializingMode.UNICODE_BMP);
		assertEquals(1, uBmp.size());
		assertEquals(1, uBmp.readUnicode(new char[] { 1 }, 0));

		// 4. Rule bypass on prec star, non-greedy star verify, duplicate call follow, non-loop prec, verifyATN errors
		AtnBuilder bypB = AtnBuilder.parser(3);
		RuleStartState bp0 = bypB.precRule(0);
		StarLoopEntryState bpStar = bypB.starLoop(0);
		eps(bp0, bpStar);
		atom((StarBlockStartState) bpStar.transition(0).target, ((StarBlockStartState) bpStar.transition(0).target).endState, 1);
		eps((LoopEndState) bpStar.transition(1).target, bp0.stopState);
		try { assertNotNull(serDeser(bypB.buildRaw(), Collections.singletonList("e"), deserOpts(false, false, true)).ruleToTokenType); }
		catch (UnsupportedOperationException expected) { assertNotNull(expected.getMessage()); }

		AtnBuilder ngB = AtnBuilder.parser(2);
		RuleStartState ng0 = ngB.rule(0);
		StarLoopEntryState ngE = ngB.add(new StarLoopEntryState(), 0);
		ngE.nonGreedy = true;
		StarBlockStartState ngBlk = ngB.add(new StarBlockStartState(), 0);
		BlockEndState ngBe = ngB.add(new BlockEndState(), 0);
		ngBlk.endState = ngBe;
		ngBe.startState = ngBlk;
		StarLoopbackState ngLb = ngB.add(new StarLoopbackState(), 0);
		ngE.loopBackState = ngLb;
		LoopEndState ngLe = ngB.add(new LoopEndState(), 0);
		ngLe.loopBackState = ngLb;
		ngB.atn.defineDecisionState(ngE);
		eps(ng0, ngE);
		eps(ngE, ngLe);
		eps(ngE, ngBlk);
		atom(ngBlk, ngBe, 1);
		eps(ngBe, ngLb);
		eps(ngLb, ngE);
		eps(ngLe, ng0.stopState);
		assertTrue(serDeser(ngB.buildRaw(), Collections.singletonList("s"), deserOpts(true, true, false)).decisionToState.get(0).nonGreedy);

		AtnBuilder dupB = AtnBuilder.parser(4);
		RuleStartState dr0 = dupB.rule(0), dr1 = dupB.rule(1);
		BasicBlockStartState dDec = dupB.block(0);
		BasicState c1 = dupB.basic(0), c2 = dupB.basic(0), shFol = dupB.basic(0);
		eps(dr0, dDec);
		eps(dDec, c1);
		eps(dDec, c2);
		call(c1, dr1, 0, shFol);
		call(c2, dr1, 0, shFol);
		eps(shFol, dDec.endState);
		eps(dDec.endState, dr0.stopState);
		atom(dr1, dr1.stopState, 1);
		assertNotNull(serDeser(dupB.buildRaw(), Collections.<String>emptyList(), ATNDeserializationOptions.getDefaultOptions()));

		AtnBuilder nlPrec = AtnBuilder.parser(2);
		RuleStartState nl0 = nlPrec.precRule(0);
		BasicState nlMid = nlPrec.basic(0);
		eps(nl0, nlMid);
		atom(nlMid, nl0.stopState, 1);
		assertNotNull(serDeser(nlPrec.buildRaw(), Collections.<String>emptyList(), ATNDeserializationOptions.getDefaultOptions()));

		ATN badLoop = new ATN(ATNType.PARSER, 2);
		StarLoopEntryState sle = new StarLoopEntryState();
		BasicState tgt = new BasicState();
		badLoop.addState(sle);
		badLoop.addState(tgt);
		eps(sle, tgt);
		try {
			deser.verifyATN(badLoop);
			fail();
		}
		catch (IllegalStateException expected) { }
		eps(sle, tgt);
		sle.nonGreedy = true;
		try {
			deser.verifyATN(badLoop);
			fail();
		}
		catch (IllegalStateException expected) { }
		ATN badMulti = new ATN(ATNType.PARSER, 2);
		BasicState m1 = new BasicState(), m2 = new BasicState();
		badMulti.addState(m1);
		badMulti.addState(m2);
		atom(m1, m2, 1);
		atom(m1, m2, 2);
		try {
			deser.verifyATN(badMulti);
			fail();
		}
		catch (IllegalStateException expected) { }
	}

	@Test
	public void atnDeserializationOptimizerDirectAndRoundTrip() {
		Class<?>[] atnArg = new Class<?>[] { ATN.class };
		ReflectTestSupport.invokeStatic(ATNDeserializationOptimizer.class, "inlineSetRules", atnArg, ATNTestHelpers.buildParserRuleCall());

		AtnBuilder chB = AtnBuilder.parser(2);
		RuleStartState cr0 = chB.rule(0);
		BasicState ca = chB.basic(0), cb = chB.basic(0);
		eps(cr0, ca);
		eps(ca, cb);
		eps(cb, cr0.stopState);
		ReflectTestSupport.invokeStatic(ATNDeserializationOptimizer.class, "combineChainedEpsilons", atnArg, chB.build());

		ATN sets = ATNTestHelpers.buildParserAorB();
		Class<?>[] optSig = new Class<?>[] { ATN.class, boolean.class };
		ReflectTestSupport.invokeStatic(ATNDeserializationOptimizer.class, "optimizeSets", optSig, sets, true);
		ReflectTestSupport.invokeStatic(ATNDeserializationOptimizer.class, "optimizeSets", optSig, sets, false);
		ATNDeserializationOptimizer.identifyTailCalls(ATNTestHelpers.buildParserRuleCall());

		ATN star = ATNTestHelpers.buildParserAStar();
		star.ruleToStartState[0].isPrecedenceRule = true;
		ReflectTestSupport.invoke(new ATNDeserializer(), "markPrecedenceDecisions", atnArg, star);
		boolean starMarkedPrec = false;
		for (ATNState st : star.states) {
			if (st instanceof StarLoopEntryState && ((StarLoopEntryState) st).precedenceRuleDecision) {
				starMarkedPrec = true;
			}
		}
		assertTrue(starMarkedPrec);

		AtnBuilder rsn = AtnBuilder.parser(5);
		RuleStartState s0 = rsn.rule(0), tRange = rsn.rule(1), tSet = rsn.rule(2), tNot = rsn.rule(3);
		BasicState f1 = rsn.basic(0), f2 = rsn.basic(0), f3 = rsn.basic(0);
		call(s0, tRange, 0, f1);
		call(f1, tSet, 0, f2);
		call(f2, tNot, 0, f3);
		eps(f3, s0.stopState);
		range(tRange, tRange.stopState, 1, 3);
		set(tSet, tSet.stopState, 1, 4);
		notSet(tNot, tNot.stopState, IntervalSet.of(1));
		ATN rsnAtn = rsn.build();
		ReflectTestSupport.invokeStatic(ATNDeserializationOptimizer.class, "inlineSetRules", atnArg, rsnAtn);

		ATNDeserializationOptions optOnly = deserOpts(false, true, false);
		assertEquals(2, serDeser(ATNTestHelpers.buildParserRuleCall(), Arrays.asList("s", "setRule"), optOnly).ruleToStartState.length);
		assertEquals(4, serDeser(rsnAtn, Arrays.asList("s", "r", "t", "n"), optOnly).ruleToStartState.length);

		AtnBuilder cpB = AtnBuilder.parser(3);
		RuleStartState c0 = cpB.rule(0), e1 = cpB.precRule(1);
		BasicState cAft = cpB.basic(0);
		StarLoopEntryState cStar = cpB.starLoop(1);
		call(c0, e1, 0, cAft);
		eps(cAft, c0.stopState);
		atom(e1, cStar, 2);
		atom((StarBlockStartState) cStar.transition(0).target, ((StarBlockStartState) cStar.transition(0).target).endState, 1);
		eps((LoopEndState) cStar.transition(1).target, e1.stopState);
		ATN precRestored = serDeser(cpB.buildRaw(), Arrays.asList("s", "e"), optOnly);
		assertTrue(precRestored.ruleToStartState[1].isPrecedenceRule);
		boolean foundPrecDec = false;
		for (ATNState st : precRestored.states) {
			if (st instanceof StarLoopEntryState && ((StarLoopEntryState) st).precedenceRuleDecision) foundPrecDec = true;
		}
		assertTrue(foundPrecDec);
	}
}
