/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Utils;
import org.junit.Test;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.TestATNStatesAndTransitions.altBlock;
import static org.junit.Assert.*;

/**
 * Coverage for {@link ATNDeserializer}, historical serialized UUID formats,
 * {@code verifyATN}, {@code markPrecedenceDecisions}, payload validation guards,
 * and {@link ATNSimulator} factory/deserialization wrappers.
 */
public class TestATNDeserializerAndLegacyUuids {

	static ATNDeserializationOptions opts(boolean verify, boolean optimize, boolean bypass) {
		ATNDeserializationOptions o = new ATNDeserializationOptions();
		o.setVerifyATN(verify);
		o.setOptimize(optimize);
		o.setGenerateRuleBypassTransitions(bypass);
		return o;
	}

	static char[] ser(ATN atn, String... ruleNames) {
		return ATNSerializer.getSerializedAsChars(atn, Arrays.asList(ruleNames));
	}

	private static UUID uuidField(String name) {
		return (UUID) ReflectTestSupport.getStaticField(ATNDeserializer.class, name);
	}

	private static char[] shiftDelta(char[] src, int delta) {
		char[] out = src.clone();
		for (int i = 1; i < out.length; i++) {
			out[i] = (char) (out[i] + delta);
		}
		return out;
	}

	private static int[] stateOffsets(char[] decoded, int statesPos, int[] afterStatesOut) {
		int nstates = decoded[statesPos];
		int[] offsets = new int[nstates];
		int pos = statesPos + 1;
		for (int i = 0; i < nstates; i++) {
			offsets[i] = pos;
			int stype = decoded[pos++];
			if (stype == ATNState.INVALID_TYPE) {
				continue;
			}
			pos++;
			if (stype == ATNState.LOOP_END || stype == ATNState.BLOCK_START
				|| stype == ATNState.PLUS_BLOCK_START || stype == ATNState.STAR_BLOCK_START
				|| stype == ATNState.STAR_LOOP_ENTRY) {
				pos++;
			}
		}
		afterStatesOut[0] = pos;
		return offsets;
	}

	/** Compact raw-buffer builder for legacy-UUID serialized ATN payloads. */
	private static final class RawBuf {
		final IntegerList raw = new IntegerList();

		RawBuf header(UUID uuid, ATNType type, int maxTok) {
			raw.add(ATNDeserializer.SERIALIZED_VERSION);
			addLong(uuid.getLeastSignificantBits());
			addLong(uuid.getMostSignificantBits());
			return add(type.ordinal(), maxTok);
		}

		RawBuf add(int... values) {
			for (int v : values) {
				raw.add(v);
			}
			return this;
		}

		RawBuf states(int... typeRulePairs) {
			raw.add(typeRulePairs.length / 2);
			return add(typeRulePairs);
		}

		private void addLong(long v) {
			add((char) v, (char) (v >> 16), (char) (v >> 32), (char) (v >> 48));
		}

		char[] shift() {
			IntegerList data = new IntegerList();
			data.add(raw.get(0));
			for (int i = 1; i < raw.size(); i++) {
				data.add((raw.get(i) + 2) & 0xFFFF);
			}
			return Utils.toCharArray(data);
		}
	}

	private static ATN buildBmpLexer(boolean withAction) {
		AtnBuilder b = AtnBuilder.lexer(127);
		TokensStartState ts = b.mode("DEFAULT_MODE");
		RuleStartState r0 = b.lexerRule(0, 1);
		BasicState mid = b.basic(0);
		eps(ts, r0);
		atom(r0, mid, 'a');
		if (withAction) {
			action(mid, r0.stopState, 0, 0, false);
			b.lexerActions(LexerSkipAction.INSTANCE);
		}
		else {
			eps(mid, r0.stopState);
		}
		return b.build();
	}

	@Test
	public void isFeatureSupportedAcrossHistoricalUuids() {
		UUID base = uuidField("BASE_SERIALIZED_UUID");
		UUID lexerActions = uuidField("ADDED_LEXER_ACTIONS");
		UUID smp = uuidField("ADDED_UNICODE_SMP");
		ATNDeserializer d = new ATNDeserializer();
		Class<?>[] sig = new Class<?>[] { UUID.class, UUID.class };

		for (UUID[] pair : new UUID[][] { { lexerActions, base }, { smp, base }, { smp, lexerActions },
			{ UUID.randomUUID(), smp }, { UUID.randomUUID(), UUID.randomUUID() } }) {
			assertEquals(Boolean.FALSE, ReflectTestSupport.invoke(d, "isFeatureSupported", sig, pair[0], pair[1]));
		}
		for (UUID[] pair : new UUID[][] { { base, base }, { base, lexerActions }, { lexerActions, smp } }) {
			assertEquals(Boolean.TRUE, ReflectTestSupport.invoke(d, "isFeatureSupported", sig, pair[0], pair[1]));
		}
	}

	@Test
	public void legacyBaseAndLexerActionsUuidsDeserializeFromCharsAndString() {
		UUID base = uuidField("BASE_SERIALIZED_UUID");
		ATNDeserializationOptions rawOpts = opts(false, false, false);

		char[] baseChars = new RawBuf()
			.header(base, ATNType.LEXER, 2)
			.states(ATNState.TOKEN_START, 0xFFFF, ATNState.RULE_START, 0, ATNState.BASIC, 0,
				ATNState.BASIC, 0, ATNState.RULE_STOP, 0, ATNState.RULE_START, 1, ATNState.RULE_STOP, 1)
			.add(0, 0, 0, 2, 1, 0, 1, 0xFFFF, 5, 1, 0xFFFF, 3, 1, 0, 0, 5)
			.add(0, 1, Transition.EPSILON, 0, 0, 0, 0, 5, Transition.EPSILON, 0, 0, 0)
			.add(1, 2, Transition.ATOM, 'a', 0, 0, 2, 3, Transition.ACTION, 0, 7, 0)
			.add(3, 4, Transition.EPSILON, 0, 0, 0, 0)
			.shift();
		ATN baseAtn = new ATNDeserializer(rawOpts).deserialize(baseChars);
		assertTrue(baseAtn.grammarType == ATNType.LEXER && baseAtn.ruleToStartState.length == 2
			&& baseAtn.ruleToTokenType[0] == 1 && baseAtn.ruleToTokenType[1] == Token.EOF
			&& baseAtn.ruleToStartState[1].leftFactored);
		LexerCustomAction lca = (LexerCustomAction) baseAtn.lexerActions[0];
		assertTrue(lca.getRuleIndex() == 0 && lca.getActionIndex() == 7);

		char[] minBase = new RawBuf()
			.header(base, ATNType.LEXER, 1)
			.states(ATNState.TOKEN_START, 0xFFFF, ATNState.RULE_START, 0, ATNState.BASIC, 0, ATNState.RULE_STOP, 0)
			.add(0, 0, 0, 1, 1, 0, 1, 0xFFFF, 1, 0, 0, 3)
			.add(0, 1, Transition.EPSILON, 0, 0, 0, 1, 2, Transition.ATOM, 'a', 0, 0, 2, 3, Transition.EPSILON, 0, 0, 0, 0)
			.shift();
		ATN fromStr = new ATNDeserializer(rawOpts).deserialize(new String(minBase));
		assertTrue(fromStr.grammarType == ATNType.LEXER && fromStr.ruleToStartState.length == 1);

		char[] lexActChars = new RawBuf()
			.header(uuidField("ADDED_LEXER_ACTIONS"), ATNType.LEXER, 1)
			.states(ATNState.TOKEN_START, 0xFFFF, ATNState.RULE_START, 0, ATNState.BASIC, 0, ATNState.RULE_STOP, 0)
			.add(0, 0, 0, 1, 1, 0, 1, 1, 0, 0, 3)
			.add(0, 1, Transition.EPSILON, 0, 0, 0, 1, 2, Transition.ATOM, 'x', 0, 0, 2, 3, Transition.EPSILON, 0, 0, 0, 0, 2)
			.add(LexerActionType.CHANNEL.ordinal(), 0xFFFF, 0, LexerActionType.CUSTOM.ordinal(), 0xFFFF, 0xFFFF)
			.shift();
		ATN laAtn = new ATNDeserializer(rawOpts).deserialize(lexActChars);
		assertEquals(2, laAtn.lexerActions.length);
		assertEquals(-1, ((LexerChannelAction) laAtn.lexerActions[0]).getChannel());
		LexerCustomAction customSentinel = (LexerCustomAction) laAtn.lexerActions[1];
		assertTrue(customSentinel.getRuleIndex() == -1 && customSentinel.getActionIndex() == -1);
	}

	@Test
	public void lexerAndParserRoundTripsFlagsStringOverloadAndNullOptions() {
		// Complex lexer with set/range/wildcard/action/atom + all 8 lexer actions (optimize=true & false)
		AtnBuilder lb = AtnBuilder.lexer(0xFFFF);
		TokensStartState ts = lb.mode("DEFAULT_MODE");
		RuleStartState r0 = lb.lexerRule(0, 1);
		RuleStartState r1 = lb.lexerRule(1, 2);
		RuleStartState r2 = lb.lexerRule(2, 3);
		RuleStartState r3 = lb.lexerRule(3, 4);
		BasicState mid3 = lb.basic(3);
		set(r0, r0.stopState, IntervalSet.of('a', 'c'));
		range(r1, r1.stopState, 'd', 'f');
		wild(r2, r2.stopState);
		atom(r3, mid3, 'z');
		action(mid3, r3.stopState, 3, 0, false);
		for (RuleStartState rs : new RuleStartState[] { r0, r1, r2, r3 }) {
			eps(ts, rs);
		}
		lb.lexerActions(
			LexerSkipAction.INSTANCE, LexerMoreAction.INSTANCE, LexerPopModeAction.INSTANCE,
			new LexerTypeAction(9), new LexerChannelAction(1), new LexerModeAction(0),
			new LexerPushModeAction(0), new LexerCustomAction(0, 1));
		char[] lexData = ser(lb.build(), "S", "R", "W", "A");
		ATN restoredOpt = new ATNDeserializer(opts(false, true, false)).deserialize(lexData);
		assertTrue(restoredOpt.grammarType == ATNType.LEXER && restoredOpt.ruleToStartState.length == 4
			&& restoredOpt.lexerActions.length == 8 && restoredOpt.modeToStartState.size() >= 1);
		assertEquals(ATNType.LEXER, new ATNDeserializer(opts(false, false, false)).deserialize(lexData).grammarType);
		assertNotNull(new ATNDeserializer(opts(true, true, true)).deserialize(ser(buildBmpLexer(false))));

		// deserialize(String) parity with deserialize(char[]), null options, decision flags, loops, null state, BlockEnd
		ATN optAtn = buildParserOptionalAthenB();
		char[] optData = ser(optAtn, "s");
		ATN fromChars = new ATNDeserializer().deserialize(optData.clone());
		ATN fromString = new ATNDeserializer().deserialize(new String(optData));
		assertTrue(fromChars.states.size() == fromString.states.size()
			&& fromChars.getNumberOfDecisions() == fromString.getNumberOfDecisions()
			&& fromChars.grammarType == fromString.grammarType
			&& fromChars.maxTokenType == fromString.maxTokenType
			&& fromChars.states.size() == new ATNDeserializer().deserialize(optData).states.size());
		assertNotNull(new ATNDeserializer(null).deserialize(ser(buildLexerMatchA(), "A")));

		DecisionState dec = optAtn.decisionToState.get(0);
		dec.nonGreedy = true;
		dec.sll = true;
		DecisionState rdec = new ATNDeserializer(opts(false, true, false)).deserialize(ser(optAtn, "s")).decisionToState.get(0);
		assertTrue(rdec.nonGreedy && rdec.sll);

		ATNDeserializationOptions verifyOnly = opts(true, false, false);
		ATN plus = new ATNDeserializer(verifyOnly).deserialize(ser(buildParserAPlus(), "s"));
		assertTrue(plus.states.stream().anyMatch(st -> st instanceof PlusBlockStartState && ((PlusBlockStartState) st).loopBackState != null));
		ATN star = new ATNDeserializer(verifyOnly).deserialize(ser(buildParserAStar(), "s"));
		StarLoopEntryState se = findStarEntry(star, false);
		assertTrue(se.getNumberOfTransitions() == 2 && !se.nonGreedy && se.transition(0).target instanceof StarBlockStartState);

		AtnBuilder nb = AtnBuilder.parser(2);
		RuleStartState nr0 = nb.rule(0);
		nb.atn.states.add(1, null);
		nr0.stopState.stateNumber = 2;
		atom(nr0, nr0.stopState, 1);
		assertEquals(3, new ATNDeserializer().deserialize(ser(nb.buildRaw())).states.size());

		ATN aorb = buildParserAorB();
		BlockStartState blk = (BlockStartState) aorb.decisionToState.get(0);
		blk.endState.startState = blk;
		assertNotNull(new ATNDeserializer(opts(false, false, false)).deserialize(ser(aorb, "s")));
	}

	@Test
	public void precedenceRulesLoopbacksAndMarkPrecedenceGuards() {
		ATN star = buildParserAStar();
		star.ruleToStartState[0].isPrecedenceRule = true;
		findStarEntry(star, false).precedenceRuleDecision = true;
		assertTrue(new ATNDeserializer().deserialize(ser(star, "e")).ruleToStartState[0].isPrecedenceRule);

		ATN starLoop = buildParserAStar();
		starLoop.ruleToStartState[0].isPrecedenceRule = true;
		starLoop.ruleToStopState[0].addTransition(new EpsilonTransition(findStarEntry(starLoop, false), -1));
		assertNotNull(findStarEntry(new ATNDeserializer(opts(false, false, false))
			.deserialize(ser(starLoop, "e")), true).precedenceLoopbackStates);

		ATN starCaller = buildParserAStar();
		starCaller.ruleToStartState[0].isPrecedenceRule = true;
		StarLoopEntryState scEntry = findStarEntry(starCaller, false);
		scEntry.precedenceRuleDecision = true;
		scEntry.precedenceLoopbackStates = new BitSet();
		RuleStartState caller = new RuleStartState();
		BasicState follow = new BasicState();
		caller.stopState = new RuleStopState();
		caller.ruleIndex = follow.ruleIndex = caller.stopState.ruleIndex = 1;
		for (ATNState st : new ATNState[] { caller, follow, caller.stopState }) {
			starCaller.addState(st);
		}
		call(caller, starCaller.ruleToStartState[0], 1, follow);
		eps(follow, caller.stopState);
		starCaller.ruleToStartState = new RuleStartState[] { starCaller.ruleToStartState[0], caller };
		starCaller.ruleToStopState = new RuleStopState[] { starCaller.ruleToStopState[0], caller.stopState };
		starCaller.decisionToDFA = null;
		starCaller.clearDFA();
		assertTrue(findStarEntry(new ATNDeserializer(opts(false, false, false))
			.deserialize(ser(starCaller, "e", "s")), true).precedenceLoopbackStates.cardinality() >= 1);

		// markPrecedenceDecisions non-epsilon on precedence RuleStopState + all 7 validation guards
		ATNDeserializer des = new ATNDeserializer();
		AtnBuilder pb = AtnBuilder.parser(4);
		RuleStartState pdr0 = pb.precRule(0);
		StarLoopEntryState pdLoop = pb.starLoop(0);
		pdLoop.precedenceRuleDecision = true;
		atom(pdr0, pdLoop, 1);
		eps(pdLoop.transition(1).target, pdr0.stopState);
		atom(pdr0.stopState, pdLoop, 2);
		des.markPrecedenceDecisions(pb.buildRaw());

		AtnBuilder gb = AtnBuilder.parser(2);
		RuleStartState gr0 = gb.precRule(0);
		StarLoopEntryState sle = gb.add(new StarLoopEntryState(), -1);
		ATN badPrec = gb.buildRaw();
		assertThrows(IllegalArgumentException.class, () -> des.markPrecedenceDecisions(badPrec));
		sle.ruleIndex = 5;
		assertThrows(IllegalArgumentException.class, () -> des.markPrecedenceDecisions(badPrec));
		sle.ruleIndex = 0;
		badPrec.ruleToStartState[0] = null;
		assertThrows(IllegalArgumentException.class, () -> des.markPrecedenceDecisions(badPrec));
		badPrec.ruleToStartState[0] = gr0;
		assertThrows(IllegalArgumentException.class, () -> des.markPrecedenceDecisions(badPrec));

		LoopEndState emptyLe = gb.add(new LoopEndState(), 0);
		eps(sle, emptyLe);
		des.markPrecedenceDecisions(badPrec);
		boolean sleUnmarked = !sle.precedenceRuleDecision;
		eps(emptyLe, gr0.stopState);
		badPrec.ruleToStopState[0] = null;
		assertThrows(IllegalArgumentException.class, () -> des.markPrecedenceDecisions(badPrec));

		AtnBuilder gb2 = AtnBuilder.parser(2);
		gb2.precRule(0);
		StarLoopEntryState sle2 = gb2.add(new StarLoopEntryState(), 0);
		LoopEndState le2 = gb2.add(new LoopEndState(), 0);
		eps(sle2, le2);
		eps(le2, gb2.basic(0));
		des.markPrecedenceDecisions(gb2.buildRaw());
		assertTrue(sleUnmarked && !sle2.precedenceRuleDecision);
	}

	@Test
	public void malformedTruncatedAndCorruptedPayloadsRejected() {
		ATNDeserializer des = new ATNDeserializer();
		assertTrue(assertThrows(IllegalArgumentException.class, () -> des.deserialize(new char[0])).getMessage().contains("empty")
			&& assertThrows(IllegalArgumentException.class,
				() -> des.deserialize(new char[] { (char) ATNDeserializer.SERIALIZED_VERSION })).getMessage().contains("truncated"));

		char[] lexData = ser(buildLexerMatchA(), "A");
		char[] badVer = lexData.clone();
		badVer[0] = 99;
		char[] badUuid = lexData.clone();
		badUuid[1] = 0;
		badUuid[2] = 0;
		IntegerList badType = ATNSerializer.getSerialized(buildLexerMatchA(), Collections.singletonList("A"));
		badType.set(9, (100 + 2) & 0xFFFF);
		assertTrue(assertThrows(UnsupportedOperationException.class, () -> des.deserialize(badVer)) != null
			&& assertThrows(UnsupportedOperationException.class, () -> des.deserialize(new String(new char[] { (char) 99 }))).getCause() != null
			&& assertThrows(RuntimeException.class, () -> des.deserialize(badUuid)) != null
			&& assertThrows(IllegalArgumentException.class, () -> des.deserialize(Utils.toCharArray(badType))).getMessage().contains("grammar type"));

		char[] valid = ser(buildParserAorB(), "s");
		for (int len : new int[] { 2, 10, 15, valid.length - 2 }) {
			if (len < valid.length) {
				assertThrows(IllegalArgumentException.class, () -> des.deserialize(Arrays.copyOf(valid, len)));
			}
		}

		char[] badAct = ser(buildBmpLexer(true));
		badAct[badAct.length - 3] = 999;
		assertThrows(IllegalArgumentException.class, () -> des.deserialize(badAct));

		// Two BlockStartStates sharing one BlockEndState
		AtnBuilder shB = AtnBuilder.parser(2);
		RuleStartState sr0 = shB.rule(0);
		eps(sr0, sr0.stopState);
		BlockEndState sharedEnd = shB.add(new BlockEndState(), 0);
		shB.add(new BasicBlockStartState(), 0).endState = sharedEnd;
		shB.add(new BasicBlockStartState(), 0).endState = sharedEnd;
		assertThrows(IllegalStateException.class,
			() -> new ATNDeserializer(opts(false, false, false)).deserialize(ser(shB.build(), "s")));

		// BlockStart pointing at null state slot
		AtnBuilder nb = AtnBuilder.parser(1);
		BasicBlockStartState nblk = altBlock(nb, nb.rule(0));
		atom(nblk, nblk.endState, 1);
		ATN nullEndAtn = nb.buildRaw();
		nullEndAtn.states.add(null);
		char[] nullEndDec = shiftDelta(ser(nullEndAtn, "s"), -2);
		int[] nOff = stateOffsets(nullEndDec, 11, new int[1]);
		nullEndDec[nOff[nblk.stateNumber] + 2] = (char) (nullEndAtn.states.size() - 1);
		assertThrows(IllegalStateException.class, () -> des.deserialize(shiftDelta(nullEndDec, 2)));

		// Corrupted 2-rule parser payload tampering
		AtnBuilder tb = AtnBuilder.parser(4);
		RuleStartState bs0 = tb.rule(0);
		BasicBlockStartState bBlk = altBlock(tb, bs0);
		RuleStartState bs1 = tb.rule(1);
		BasicState bSetSt = tb.basic(1);
		call(bBlk, bs1, 0, bBlk.endState);
		eps(bs1, bSetSt);
		set(bSetSt, bs1.stopState, IntervalSet.of(1, 2));
		char[] decoded = shiftDelta(ser(tb.buildRaw(), "r0", "r1"), -2);
		int[] afterStates = new int[1];
		int[] stOff = stateOffsets(decoded, 11, afterStates);
		int p = afterStates[0];
		p += 1 + decoded[p];
		p += 1 + decoded[p];
		p += 1 + decoded[p];
		p += 1 + decoded[p] * 2;
		p += 1 + decoded[p];
		int setCountPos = p + 1;

		for (int[] patch : new int[][] {
			{ stOff[bBlk.stateNumber] + 2, 0 },
			{ stOff[bs0.stopState.stateNumber] + 1, 99 },
			{ stOff[bs1.stateNumber] + 1, 99 },
			{ stOff[bs1.stopState.stateNumber], ATNState.BASIC },
			{ setCountPos, 5000 }
		}) {
			char[] bad = decoded.clone();
			bad[patch[0]] = (char) patch[1];
			assertThrows(IllegalArgumentException.class, () -> des.deserialize(shiftDelta(bad, 2)));
		}

		// requireStateOfType mismatch: numNonGreedy=1 pointing to RuleStartState
		int pAfter = afterStates[0];
		char[] badNonGreedy = new char[decoded.length + 1];
		System.arraycopy(decoded, 0, badNonGreedy, 0, pAfter);
		badNonGreedy[pAfter] = 1;
		badNonGreedy[pAfter + 1] = 0;
		System.arraycopy(decoded, pAfter + 1, badNonGreedy, pAfter + 2, decoded.length - (pAfter + 1));
		assertThrows(IllegalArgumentException.class, () -> des.deserialize(shiftDelta(badNonGreedy, 2)));
	}

	@Test
	public void verifyAtnRejectsBrokenStatesAndSkipsNullSlots() {
		ATNDeserializer des = new ATNDeserializer();
		ATN validWithNull = buildParserAB();
		validWithNull.states.add(null);
		des.verifyATN(validWithNull);
		ATN nullOnly = new ATN(ATNType.PARSER, 1);
		nullOnly.states.add(null);
		des.verifyATN(nullOnly);
		assertThrows(IllegalStateException.class, () -> des.verifyATN(buildParserAorB()));

		for (ATNState st : new ATNState[] {
			new PlusBlockStartState(), new StarLoopEntryState(), new StarLoopbackState(),
			new LoopEndState(), new RuleStartState(), new BasicBlockStartState(), new BlockEndState()
		}) {
			ATN atn = new ATN(ATNType.PARSER, 2);
			atn.addState(st);
			assertThrows(IllegalStateException.class, () -> des.verifyATN(atn));
		}

		AtnBuilder sb = AtnBuilder.parser(2);
		StarLoopEntryState sle = sb.add(new StarLoopEntryState(), 0);
		sle.loopBackState = sb.add(new StarLoopbackState(), 0);
		BasicState junk = sb.basic(0);
		eps(sle, junk);
		eps(sle, junk);

		AtnBuilder db = AtnBuilder.parser(2);
		BasicBlockStartState dec = db.add(new BasicBlockStartState(), 0);
		dec.endState = new BlockEndState();
		dec.decision = -1;
		eps(dec, db.basic(0));
		eps(dec, db.basic(0));

		AtnBuilder nb = AtnBuilder.parser(2);
		BasicState multi = nb.basic(0);
		atom(multi, nb.basic(0), 1);
		atom(multi, nb.basic(0), 2);
		for (ATN bad : new ATN[] { sb.atn, db.atn, nb.atn }) {
			assertThrows(IllegalStateException.class, () -> des.verifyATN(bad));
		}
	}

	@Test
	@SuppressWarnings("deprecation")
	public void factoriesAndATNSimulatorStaticHelpers() {
		ATNDeserializer des = new ATNDeserializer();
		assertTrue(des.stateFactory(ATNState.INVALID_TYPE, 0) == null && des.stateFactory(ATNState.BASIC, 0) != null
			&& assertThrows(IllegalArgumentException.class, () -> des.stateFactory(99, 0)).getMessage().contains("state type"));

		ATN efAtn = new ATN(ATNType.PARSER, 4);
		efAtn.addState(new BasicState());
		efAtn.addState(null);
		List<IntervalSet> oneSet = Collections.singletonList(IntervalSet.of(1));
		assertTrue(assertThrows(IllegalArgumentException.class,
			() -> des.edgeFactory(efAtn, 99, 0, 0, 0, 0, 0, oneSet)).getMessage().contains("transition type")
			&& des.edgeFactory(efAtn, Transition.RANGE, 0, 0, 1, 5, 1, oneSet) instanceof RangeTransition);
		for (int ttype : new int[] { Transition.SET, Transition.NOT_SET }) {
			for (int badSet : new int[] { -1, 5 }) {
				assertThrows(IllegalArgumentException.class, () -> des.edgeFactory(efAtn, ttype, 0, 0, badSet, 0, 0, oneSet));
			}
		}
		for (int badTrg : new int[] { -1, 99, 1 }) {
			assertThrows(IllegalArgumentException.class, () -> des.edgeFactory(efAtn, Transition.EPSILON, 0, badTrg, 0, 0, 0, oneSet));
		}

		Class<?>[] laSig = new Class<?>[] { LexerActionType.class, int.class, int.class };
		for (LexerActionType t : LexerActionType.values()) {
			assertNotNull(ReflectTestSupport.invoke(des, "lexerActionFactory", laSig, t, 1, 2));
		}
		for (LexerActionType t : new LexerActionType[] { LexerActionType.TYPE, LexerActionType.MODE, LexerActionType.PUSH_MODE }) {
			assertNotNull(ReflectTestSupport.invoke(des, "lexerActionFactory", laSig, t, 0xFFFF, 0));
		}

		ATNSimulator.checkCondition(true);
		assertTrue(ATNSimulator.ERROR.stateNumber == Integer.MAX_VALUE
			&& ATNSimulator.SERIALIZED_VERSION == ATNDeserializer.SERIALIZED_VERSION
			&& ATNSimulator.SERIALIZED_UUID.equals(ATNDeserializer.SERIALIZED_UUID)
			&& ATNSimulator.toInt((char) 3) == 3
			&& ATNSimulator.toInt32(new char[] { 1, 2, 3, 4 }, 0) == 0x00020001
			&& ATNSimulator.toLong(new char[] { 1, 2, 3, 4 }, 0) != 0L
			&& ATNSimulator.toUUID(new char[8], 0) != null
			&& assertThrows(IllegalStateException.class, () -> ATNSimulator.checkCondition(false)) != null
			&& assertThrows(IllegalStateException.class, () -> ATNSimulator.checkCondition(false, "msg")) != null);

		ATN lex = buildLexerMatchA();
		for (int type = ATNState.INVALID_TYPE; type <= ATNState.STAR_LOOP_ENTRY; type++) {
			assertEquals(type != ATNState.INVALID_TYPE, ATNSimulator.stateFactory(type, 0) != null);
		}
		List<IntervalSet> sets = Arrays.asList(IntervalSet.of(1), IntervalSet.of(2, 4), IntervalSet.of('a', 'z'));
		for (int et = Transition.EPSILON; et <= Transition.PRECEDENCE; et++) {
			assertNotNull(ATNSimulator.edgeFactory(lex, et, 0, 1, 1, 2, 0, sets));
		}
		assertThrows(IllegalArgumentException.class, () -> ATNSimulator.edgeFactory(lex, Transition.RULE, 0, 1, 0, 2, 0, sets));
		assertEquals(ATNType.LEXER, ATNSimulator.deserialize(ser(lex, "A")).grammarType);
	}

	private static StarLoopEntryState findStarEntry(ATN atn, boolean precOnly) {
		for (ATNState s : atn.states) {
			if (s instanceof StarLoopEntryState && (!precOnly || ((StarLoopEntryState) s).precedenceRuleDecision)) {
				return (StarLoopEntryState) s;
			}
		}
		fail("Missing StarLoopEntryState");
		return null;
	}

	@Test
	public void deserializerGuardsVerifyAtnNonGreedyStarAndInvalidLexerActionIndex() throws Exception {
		// L595: resolveLexerActionType negative & >= length
		assertThrows(IllegalArgumentException.class, () -> ATNDeserializer.resolveLexerActionType(-1));
		assertThrows(IllegalArgumentException.class, () -> ATNDeserializer.resolveLexerActionType(999));

		// L602: requireCountRemaining count < 0, p < 0, p > dataLen
		assertThrows(IllegalArgumentException.class, () -> ATNDeserializer.requireCountRemaining(10, 0, -1, 1, "x"));
		assertThrows(IllegalArgumentException.class, () -> ATNDeserializer.requireCountRemaining(10, -1, 1, 1, "x"));
		assertThrows(IllegalArgumentException.class, () -> ATNDeserializer.requireCountRemaining(10, 11, 0, 1, "x"));

		// L609: requireRemaining count < 0, p < 0
		Class<?>[] rrSig = new Class<?>[] { char[].class, int.class, int.class };
		assertThrows(IllegalArgumentException.class, () -> ReflectTestSupport.invokeStatic(
			ATNDeserializer.class, "requireRemaining", rrSig, new char[4], 0, -1));
		assertThrows(IllegalArgumentException.class, () -> ReflectTestSupport.invokeStatic(
			ATNDeserializer.class, "requireRemaining", rrSig, new char[4], -1, 1));

		// L691: verifyATN on LEXER with lexerActions == null; L711: nonGreedy StarLoopEntryState with StarBlockStartState first;
		// L763: ActionTransition with actionIndex < 0 and >= lexerActionCount
		ATNDeserializer des = new ATNDeserializer();
		ATN lex = buildLexerMatchA();
		lex.lexerActions = null;
		des.verifyATN(lex); // L691 false branch

		lex.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		BasicState actState = new BasicState();
		actState.ruleIndex = 0;
		lex.addState(actState);
		actState.addTransition(new ActionTransition(lex.states.get(1), 0, -1, false));
		assertThrows(IllegalStateException.class, () -> des.verifyATN(lex)); // L763 actionIndex < 0
		actState.setTransition(0, new ActionTransition(lex.states.get(1), 0, 5, false));
		assertThrows(IllegalStateException.class, () -> des.verifyATN(lex)); // L763 actionIndex >= count

		ATN ngStarAtn = new ATN(ATNType.PARSER, 4);
		StarLoopEntryState sle = new StarLoopEntryState(); sle.ruleIndex = 0; sle.decision = 0; sle.nonGreedy = true;
		StarBlockStartState sbs = new StarBlockStartState(); sbs.ruleIndex = 0;
		BlockEndState bes = new BlockEndState(); bes.ruleIndex = 0; sbs.endState = bes; bes.startState = sbs;
		LoopEndState les = new LoopEndState(); les.ruleIndex = 0;
		StarLoopbackState slb = new StarLoopbackState(); slb.ruleIndex = 0;
		sle.loopBackState = slb; les.loopBackState = slb;
		ngStarAtn.addState(sle); ngStarAtn.addState(sbs); ngStarAtn.addState(bes); ngStarAtn.addState(les); ngStarAtn.addState(slb);
		sle.addTransition(new EpsilonTransition(sbs));
		sle.addTransition(new EpsilonTransition(les));
		slb.addTransition(new EpsilonTransition(sle));
		assertThrows(IllegalStateException.class, () -> des.verifyATN(ngStarAtn)); // L711 !nonGreedy fails!
	}
}
