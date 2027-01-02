/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Utils;

import java.io.InvalidClassException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Writes an {@link ATN} as the integer list consumed by {@link ATNDeserializer}.
 */
public class ATNSerializer {
	/**
	 * ATN being serialized.
	 */
	public ATN atn;
	private final List<String> ruleNames;
	private List<String> tokenNames;

	private interface CodePointSerializer {
		void serializeCodePoint(IntegerList data, int cp);
	}

	private static final CodePointSerializer BMP_SERIALIZER = new CodePointSerializer() {
		@Override
		public void serializeCodePoint(IntegerList data, int cp) {
			data.add(cp);
		}
	};

	private static final CodePointSerializer SMP_SERIALIZER = new CodePointSerializer() {
		@Override
		public void serializeCodePoint(IntegerList data, int cp) {
			serializeInt(data, cp);
		}
	};

	/**
	 * Unified open-addressed {@link IntervalSet} deduplication and index table
	 * replacing the previous two-map ({@code LinkedHashMap<IntervalSet, Boolean>}
	 * + {@code HashMap<IntervalSet, Integer>}) pipeline. Packs each slot's cached
	 * hash code (upper 32 bits) and encoded BMP/SMP index (lower 32 bits) into a
	 * single {@code long[] meta} array and returns the encoded index during Pass 1
	 * so Pass 2 requires zero hash recomputation or table probes.
	 */
	static final class SetIndexTable {
		final List<IntervalSet> bmpSets = new ArrayList<>();
		final List<IntervalSet> smpSets;
		private IntervalSet[] keys;
		private long[] meta;
		private int mask;
		private int resizeAt;
		private int size;

		SetIndexTable() {
			this(true);
		}

		SetIndexTable(boolean splitBmpSmp) {
			this.smpSets = splitBmpSmp ? new ArrayList<IntervalSet>() : null;
			int cap = 32;
			this.keys = new IntervalSet[cap];
			this.meta = new long[cap];
			this.mask = cap - 1;
			this.resizeAt = cap >>> 1;
		}

		private static int spread(int h) {
			return h ^ (h >>> 16);
		}

		int add(IntervalSet set) {
			int h = set.hashCode();
			int mixed = spread(h);
			IntervalSet[] ks = this.keys;
			long[] ms = this.meta;
			int m = this.mask;
			int slot = mixed & m;
			while (true) {
				IntervalSet existing = ks[slot];
				if (existing == null) {
					break;
				}
				long entry = ms[slot];
				if ((int) (entry >>> 32) == h && (existing == set || existing.equals(set))) {
					return (int) entry;
				}
				slot = (slot + 1) & m;
			}
			if (size >= resizeAt) {
				rehash();
				ks = this.keys;
				ms = this.meta;
				m = this.mask;
				slot = mixed & m;
				while (ks[slot] != null) {
					slot = (slot + 1) & m;
				}
			}
			int encoded;
			if (smpSets == null || (!set.isNil() && set.getMaxElement() <= Character.MAX_VALUE)) {
				encoded = bmpSets.size();
				bmpSets.add(set);
			}
			else {
				encoded = ~smpSets.size();
				smpSets.add(set);
			}
			ks[slot] = set;
			ms[slot] = (((long) h) << 32) | (encoded & 0xFFFFFFFFL);
			size++;
			return encoded;
		}

		private void rehash() {
			IntervalSet[] oldKeys = this.keys;
			long[] oldMeta = this.meta;
			int oldCap = oldKeys.length;
			if (oldCap >= (1 << 30)) {
				throw new OutOfMemoryError("ATNSerializer SetIndexTable capacity overflow");
			}
			int newCap = oldCap << 1;
			int newMask = newCap - 1;
			IntervalSet[] newKeys = new IntervalSet[newCap];
			long[] newMeta = new long[newCap];
			for (int i = 0; i < oldCap; i++) {
				IntervalSet k = oldKeys[i];
				if (k != null) {
					long entry = oldMeta[i];
					int slot = spread((int) (entry >>> 32)) & newMask;
					while (newKeys[slot] != null) {
						slot = (slot + 1) & newMask;
					}
					newKeys[slot] = k;
					newMeta[slot] = entry;
				}
			}
			this.keys = newKeys;
			this.meta = newMeta;
			this.mask = newMask;
			this.resizeAt = newCap >>> 1;
		}
	}

	/**
	 * Creates a serializer for {@code atn}. {@code atn.grammarType} must not be {@code null}.
	 *
	 * @param atn ATN to serialize
	 * @param ruleNames rule names used when a left-factored variant is detected, or {@code null}
	 */
	public ATNSerializer(ATN atn, List<String> ruleNames) {
		assert atn.grammarType != null;
		this.atn = atn;
		this.ruleNames = ruleNames;
	}

	/**
	 * Creates a serializer that can name tokens while decoding.
	 *
	 * @param atn ATN to serialize
	 * @param ruleNames rule names, or {@code null}
	 * @param tokenNames token names used by {@link #getTokenName(int)}, or {@code null}
	 */
	public ATNSerializer(ATN atn, List<String> ruleNames, List<String> tokenNames) {
		assert atn.grammarType != null;
		this.atn = atn;
		this.ruleNames = ruleNames;
		this.tokenNames = tokenNames;
	}

	/**
	 * Serializes state descriptors, edge descriptors, and the decision&rarr;state map
	 * into a list of unsigned 16-bit integers suitable for packing into a Java string.
	 *
	 * <p>When the ATN fits within legacy 16-bit ATN v3 bounds (including sentinel-aliased
	 * fields {@code <= 0xFFFE}), this method emits the standard {@link ATNDeserializer#SERIALIZED_UUID}
	 * ({@code ADDED_UNICODE_SMP}) stream with {@code +2} value shifting. When any table count,
	 * state/edge/set count, token type, or sentinel-aliased field exceeds legacy 16-bit limits,
	 * this method automatically promotes to {@link ATNDeserializer#ADDED_VARINT32_ENCODING}
	 * using the zero-NUL Scheme B-31 varint32 encoding.</p>
	 *
	 * @return the serialized integers, starting with {@link ATNDeserializer#SERIALIZED_VERSION}
	 * @throws UnsupportedOperationException if a negative or out-of-range ATN value cannot be encoded
	 * @throws IllegalStateException if a transition targets a removed ({@code null}) state
	 */
	public IntegerList serialize() {
		if (atn.maxTokenType < 0) {
			throw new UnsupportedOperationException("Serialized ATN maxTokenType cannot be negative: " + atn.maxTokenType);
		}
		final List<ATNState> states = atn.states;
		final int numStates = states.size();
		final int nrules = atn.ruleToStartState.length;
		final int nmodes = atn.modeToStartState.size();
		final int ndecisions = atn.decisionToState.size();
		if (needsEarlyVarint32Promotion(numStates, nrules, nmodes, ndecisions)) {
			return ATNVarint32Serializer.serialize(atn, ruleNames);
		}

		IntegerList data = new IntegerList(Math.max(64, numStates * 10));
		data.add(ATNDeserializer.SERIALIZED_VERSION);
		serializeUUID(data, ATNDeserializer.SERIALIZED_UUID);

		// convert grammar type to ATN const to avoid dependence on ANTLRParser
		data.add(atn.grammarType.ordinal());
		data.add(atn.maxTokenType);
		long nedges = 0L;
		boolean promoteVarint32 = false;

		SetIndexTable setTable = new SetIndexTable(true);
		IntegerList setEdgeEncoded = new IntegerList();

		// dump states, count edges and collect sets while doing so
		IntegerList nonGreedyStates = new IntegerList();
		IntegerList sllStates = new IntegerList();
		IntegerList precedenceStates = new IntegerList();
		data.add(numStates);
		for (int si = 0; si < numStates; si++) {
			ATNState s = states.get(si);
			if (s == null) { // might be optimized away
				data.add(ATNState.INVALID_TYPE);
				continue;
			}

			int stateType = s.getStateType();
			if (s instanceof DecisionState) {
				DecisionState decisionState = (DecisionState) s;
				if (decisionState.nonGreedy) {
					nonGreedyStates.add(s.stateNumber);
				}

				if (decisionState.sll) {
					sllStates.add(s.stateNumber);
				}
			}

			if (s instanceof RuleStartState && ((RuleStartState) s).isPrecedenceRule) {
				precedenceStates.add(s.stateNumber);
			}

			data.add(stateType);
			if (writeLegacySentinel(data, s.ruleIndex)) {
				promoteVarint32 = true;
			}

			if (stateType == ATNState.LOOP_END) {
				data.add(((LoopEndState) s).loopBackState.stateNumber);
			}
			else if (s instanceof BlockStartState) {
				data.add(((BlockStartState) s).endState.stateNumber);
			}

			boolean isRuleStop = stateType == ATNState.RULE_STOP;
			int nTrans = s.getNumberOfTransitions();
			for (int i = 0; i < nTrans; i++) {
				Transition t = s.transition(i);
				int edgeType = t.getSerializationType();
				if (edgeType == Transition.SET || edgeType == Transition.NOT_SET) {
					int encoded = setTable.add(((SetTransition) t).set);
					if (!isRuleStop) {
						setEdgeEncoded.add(encoded);
					}
				}
			}
			if (!isRuleStop) {
				nedges += nTrans;
			}
		}

		List<IntervalSet> bmpSets = setTable.bmpSets;
		List<IntervalSet> smpSets = setTable.smpSets;
		if (promoteVarint32
			|| nedges > 0xFFFFL
			|| bmpSets.size() > 0xFFFF
			|| smpSets.size() > 0xFFFF
			|| (long) bmpSets.size() + (long) smpSets.size() > 0x10000L) {
			return ATNVarint32Serializer.serialize(atn, ruleNames);
		}

		// non-greedy states
		data.add(nonGreedyStates.size());
		for (int i = 0; i < nonGreedyStates.size(); i++) {
			data.add(nonGreedyStates.get(i));
		}

		// SLL decisions
		data.add(sllStates.size());
		for (int i = 0; i < sllStates.size(); i++) {
			data.add(sllStates.get(i));
		}

		// precedence states
		data.add(precedenceStates.size());
		for (int i = 0; i < precedenceStates.size(); i++) {
			data.add(precedenceStates.get(i));
		}

		data.add(nrules);
		for (int r = 0; r < nrules; r++) {
			RuleStartState ruleStartState = atn.ruleToStartState[r];
			data.add(ruleStartState.stateNumber);
			int ruleIndex = ruleStartState.ruleIndex;
			String ruleName = (ruleNames != null && ruleIndex >= 0 && ruleIndex < ruleNames.size())
				? ruleNames.get(ruleIndex) : null;
			boolean leftFactored = ruleStartState.leftFactored
				|| (ruleName != null && ruleName.indexOf(ATNSimulator.RULE_VARIANT_DELIMITER) >= 0);
			data.add(leftFactored ? 1 : 0);
			if (atn.grammarType == ATNType.LEXER && writeLegacySentinel(data, atn.ruleToTokenType[r])) {
				promoteVarint32 = true;
			}
		}

		data.add(nmodes);
		for (int i = 0; i < nmodes; i++) {
			data.add(atn.modeToStartState.get(i).stateNumber);
		}
		serializeSets(data, bmpSets, BMP_SERIALIZER);
		serializeSets(data, smpSets, SMP_SERIALIZER);
		final int bmpCount = bmpSets.size();

		data.add((int) nedges);
		int setEdgePos = 0;
		int edgePromoteMask = 0;
		for (int si = 0; si < numStates; si++) {
			ATNState s = states.get(si);
			if (s == null || s.getStateType() == ATNState.RULE_STOP) {
				// might be optimized away or derived by deserializer
				continue;
			}

			int src = s.stateNumber;
			for (int i = 0, nTrans = s.getNumberOfTransitions(); i < nTrans; i++) {
				Transition t = s.transition(i);

				if (states.get(t.target.stateNumber) == null) {
					throw new IllegalStateException("Cannot serialize a transition to a removed state.");
				}

				int res = appendEdge(data, src, t, setEdgeEncoded, setEdgePos, bmpCount);
				edgePromoteMask |= res;
				setEdgePos = res & 0x7FFFFFFF;
			}
		}
		if (edgePromoteMask < 0) {
			promoteVarint32 = true;
		}

		data.add(ndecisions);
		for (int i = 0; i < ndecisions; i++) {
			data.add(atn.decisionToState.get(i).stateNumber);
		}

		//
		// LEXER ACTIONS
		//
		if (atn.grammarType == ATNType.LEXER && serializeLexerActions(data, atn.lexerActions)) {
			promoteVarint32 = true;
		}

		if (promoteVarint32) {
			return ATNVarint32Serializer.serialize(atn, ruleNames);
		}

		// Note: This value shifting loop is documented in ATNDeserializer.
		// don't adjust the first value since that's the version number
		for (int i = 1, n = data.size(); i < n; i++) {
			int raw = data.get(i);
			if ((raw & ~0xFFFF) != 0) {
				return handleOutOfRangeElement(raw, i);
			}
			data.set(i, (raw + 2) & 0xFFFF);
		}

		return data;
	}

	private IntegerList handleOutOfRangeElement(int raw, int index) {
		if (raw < Character.MIN_VALUE) {
			throw new UnsupportedOperationException("Serialized ATN data element "
				+ raw + " element " + index + " out of range "
				+ (int) Character.MIN_VALUE + ".." + (int) Character.MAX_VALUE);
		}
		return ATNVarint32Serializer.serialize(atn, ruleNames);
	}

	private boolean needsEarlyVarint32Promotion(int numStates, int nrules, int nmodes, int ndecisions) {
		return atn.maxTokenType > 0xFFFF
			|| numStates > 0xFFFF
			|| nrules > 0xFFFF
			|| nmodes > 0xFFFF
			|| ndecisions > 0xFFFF
			|| (atn.grammarType == ATNType.LEXER && atn.lexerActions != null && atn.lexerActions.length > 0xFFFF);
	}

	/**
	 * Appends one 6-word serialized edge record to {@code out}. Kept well below
	 * HotSpot C2's 325-byte {@code FreqInlineSize} budget by outlining rare
	 * predicate/action transitions into {@link #appendRareEdge}.
	 */
	static int appendEdge(
		IntegerList out, int src, Transition t,
		IntegerList setEdgeEncoded, int setEdgePos, int bmpCount) {
		int edgeType = t.getSerializationType();
		int trg = t.target.stateNumber;
		int arg1 = 0;
		int arg2 = 0;
		int arg3 = 0;
		switch (edgeType) {
			case Transition.RULE:
				RuleTransition rt = (RuleTransition) t;
				trg = rt.followState.stateNumber;
				arg1 = rt.target.stateNumber;
				arg2 = rt.ruleIndex;
				arg3 = rt.precedence;
				break;
			case Transition.RANGE:
				arg1 = ((RangeTransition) t).from;
				arg2 = ((RangeTransition) t).to;
				if (arg1 == Token.EOF) {
					arg1 = 0;
					arg3 = 1;
				}
				break;
			case Transition.ATOM:
				arg1 = ((AtomTransition) t).label;
				if (arg1 == Token.EOF) {
					arg1 = 0;
					arg3 = 1;
				}
				break;
			case Transition.SET:
			case Transition.NOT_SET:
				int encoded = setEdgeEncoded.get(setEdgePos++);
				arg1 = encoded >= 0 ? encoded : (bmpCount + ~encoded);
				break;
			case Transition.PRECEDENCE:
			case Transition.PREDICATE:
			case Transition.ACTION:
				return appendRareEdge(out, src, t, edgeType, setEdgePos, bmpCount);
			default:
				break;
		}
		out.add(src);
		out.add(trg);
		out.add(edgeType);
		out.add(arg1);
		out.add(arg2);
		out.add(arg3);
		return setEdgePos;
	}

	private static int appendRareEdge(
		IntegerList out, int src, Transition t, int edgeType, int setEdgePos, int bmpCount) {
		int arg1;
		int arg2 = 0;
		int arg3 = 0;
		int promoteBit = 0;
		if (edgeType == Transition.PRECEDENCE) {
			arg1 = ((PrecedencePredicateTransition) t).precedence;
		}
		else if (edgeType == Transition.PREDICATE) {
			PredicateTransition pt = (PredicateTransition) t;
			arg1 = pt.ruleIndex;
			arg2 = pt.predIndex;
			arg3 = pt.isCtxDependent ? 1 : 0;
		}
		else {
			ActionTransition at = (ActionTransition) t;
			arg1 = at.ruleIndex;
			arg2 = at.actionIndex;
			if (bmpCount >= 0) {
				if (arg2 == -1) {
					arg2 = Character.MAX_VALUE;
				}
				else if (arg2 >= Character.MAX_VALUE) {
					promoteBit = 0x80000000;
				}
			}
			arg3 = at.isCtxDependent ? 1 : 0;
		}
		out.add(src);
		out.add(t.target.stateNumber);
		out.add(edgeType);
		out.add(arg1);
		out.add(arg2);
		out.add(arg3);
		return setEdgePos | promoteBit;
	}

	private static boolean writeLegacySentinel(IntegerList data, int value) {
		data.add(value == -1 ? Character.MAX_VALUE : value);
		return value >= Character.MAX_VALUE;
	}

	static long packLexerActionArgs(LexerAction action) {
		LexerActionType actionType = action.getActionType();
		int arg1 = 0;
		int arg2 = 0;
		if (actionType == LexerActionType.CHANNEL) {
			arg1 = ((LexerChannelAction) action).getChannel();
		}
		else if (actionType == LexerActionType.CUSTOM) {
			arg1 = ((LexerCustomAction) action).getRuleIndex();
			arg2 = ((LexerCustomAction) action).getActionIndex();
		}
		else if (actionType == LexerActionType.MODE) {
			arg1 = ((LexerModeAction) action).getMode();
		}
		else if (actionType == LexerActionType.PUSH_MODE) {
			arg1 = ((LexerPushModeAction) action).getMode();
		}
		else if (actionType == LexerActionType.TYPE) {
			arg1 = ((LexerTypeAction) action).getType();
		}
		else if (actionType != LexerActionType.MORE
			&& actionType != LexerActionType.POP_MODE
			&& actionType != LexerActionType.SKIP) {
			throw invalidLexerActionType(actionType);
		}
		return (((long) arg1) << 32) | (arg2 & 0xFFFFFFFFL);
	}

	private static boolean serializeLexerActions(IntegerList data, LexerAction[] lexerActions) {
		boolean promote = false;
		data.add(lexerActions.length);
		for (int i = 0; i < lexerActions.length; i++) {
			LexerAction action = lexerActions[i];
			data.add(action.getActionType().ordinal());
			long packed = packLexerActionArgs(action);
			if (writeLegacySentinel(data, (int) (packed >>> 32))) {
				promote = true;
			}
			if (writeLegacySentinel(data, (int) packed)) {
				promote = true;
			}
		}
		return promote;
	}

	private static IllegalArgumentException invalidLexerActionType(LexerActionType actionType) {
		return new IllegalArgumentException(
			String.format(Locale.ROOT, "The specified lexer action type %s is not valid.", actionType));
	}

	private static UnsupportedOperationException setBelowEof(int value) {
		return new UnsupportedOperationException("Serialized ATN set contains value below Token.EOF: " + value);
	}

	private static void serializeSets(
			IntegerList data,
			List<IntervalSet> sets,
			CodePointSerializer codePointSerializer)
	{
		int nSets = sets.size();
		data.add(nSets);

		for (int si = 0; si < nSets; si++) {
			IntervalSet set = sets.get(si);
			List<Interval> ivals = set.getIntervals();
			int nIvals = ivals.size();
			boolean containsEof;
			if (nIvals > 0) {
				Interval first = ivals.get(0);
				if (first.a < Token.EOF) {
					throw setBelowEof(first.a);
				}
				containsEof = first.a == Token.EOF;
				data.add(containsEof && first.b == Token.EOF ? nIvals - 1 : nIvals);
			}
			else {
				containsEof = false;
				data.add(0);
			}

			data.add(containsEof ? 1 : 0);
			for (int j = 0; j < nIvals; j++) {
				Interval I = ivals.get(j);
				if (I.a == Token.EOF) {
					if (I.b == Token.EOF) {
						continue;
					}
					else {
						codePointSerializer.serializeCodePoint(data, 0);
					}
				}
				else {
					codePointSerializer.serializeCodePoint(data, I.a);
				}

				codePointSerializer.serializeCodePoint(data, I.b);
			}
		}
	}

	/**
	 * Decodes a character serialization into a readable dump. Each character after the version is reduced by 2.
	 *
	 * @param data serialized characters; the array is never mutated
	 * @return the decoded text
	 * @throws UnsupportedOperationException if the version or UUID is unsupported
	 * @throws IllegalArgumentException if the serialized payload is empty, truncated, or malformed
	 */
	public String decode(char[] data) {
		if (data.length == 0) {
			throw new IllegalArgumentException("Serialized ATN data is empty.");
		}
		int version = ATNDeserializer.toInt(data[0]);
		if (version != ATNDeserializer.SERIALIZED_VERSION) {
			String reason = String.format(Locale.ROOT, "Could not deserialize ATN with version %d (expected %d).", version, ATNDeserializer.SERIALIZED_VERSION);
			throw new UnsupportedOperationException(new InvalidClassException(ATN.class.getName(), reason));
		}
		if (data.length < 12) {
			throw new IllegalArgumentException("Serialized ATN data is truncated (length " + data.length + ").");
		}

		char[] header = new char[8];
		for (int i = 0; i < 8; i++) {
			header[i] = (char) (data[i + 1] - 2);
		}
		UUID uuid = ATNDeserializer.toUUID(header, 0);
		if (ATNDeserializer.isVarint32Uuid(uuid)) {
			return ATNVarint32Serializer.decode(this, data);
		}
		if (!ATNDeserializer.SERIALIZED_UUID.equals(uuid)) {
			String reason = String.format(Locale.ROOT, "Could not deserialize ATN with UUID %s (expected %s).", uuid, ATNDeserializer.SERIALIZED_UUID);
			throw new UnsupportedOperationException(new InvalidClassException(ATN.class.getName(), reason));
		}

		char[] copy = data.clone();
		for (int i = 9; i < copy.length; i++) {
			copy[i] = (char) (copy[i] - 2);
		}
		return decodeLegacyBody(copy);
	}

	private String decodeLegacyBody(char[] copy) {
		StringBuilder buf = new StringBuilder();
		int p = 9;
		ATNType wireGrammarType = ATNDeserializer.resolveGrammarType(ATNDeserializer.toInt(copy[p++]));
		int maxType = ATNDeserializer.toInt(copy[p++]);
		buf.append("max type ").append(maxType).append("\n");

		ATNDeserializer.requireCountRemaining(copy.length, p, 1, 1, "states");
		int nstates = ATNDeserializer.toInt(copy[p++]);
		ATNDeserializer.requireCountRemaining(copy.length, p, nstates, 1, "states");
		p = decodeLegacyStates(buf, copy, p, nstates);

		p = skipLegacyStateList(copy, p, "non-greedy states");
		p = skipLegacyStateList(copy, p, "SLL states");
		p = skipLegacyStateList(copy, p, "precedence states");

		boolean isLexer = wireGrammarType == ATNType.LEXER;
		p = decodeLegacyRulesAndModes(buf, copy, p, isLexer);

		ATNDeserializer.requireCountRemaining(copy.length, p, 1, 1, "BMP sets");
		int numBMPSets = ATNDeserializer.toInt(copy[p++]);
		p = appendSets(buf, copy, p, numBMPSets, 0, ATNDeserializer.getUnicodeDeserializer(ATNDeserializer.UnicodeDeserializingMode.UNICODE_BMP));
		ATNDeserializer.requireCountRemaining(copy.length, p, 1, 1, "SMP sets");
		int numSMPSets = ATNDeserializer.toInt(copy[p++]);
		p = appendSets(buf, copy, p, numSMPSets, numBMPSets, ATNDeserializer.getUnicodeDeserializer(ATNDeserializer.UnicodeDeserializingMode.UNICODE_SMP));

		decodeLegacyEdgesDecisionsActions(buf, copy, p, isLexer);
		return buf.toString();
	}

	private static int decodeLegacyRulesAndModes(StringBuilder buf, char[] copy, int p, boolean isLexer) {
		ATNDeserializer.requireCountRemaining(copy.length, p, 1, 1, "rules");
		int nrules = ATNDeserializer.toInt(copy[p++]);
		ATNDeserializer.requireCountRemaining(copy.length, p, nrules, isLexer ? 3 : 2, "rules");
		for (int i = 0; i < nrules; i++) {
			int s = ATNDeserializer.toInt(copy[p++]);
			p++; // leftFactored
			int arg1 = isLexer ? ATNDeserializer.toInt(copy[p++]) : 0;
			appendRuleLine(buf, i, s, isLexer, arg1);
		}

		ATNDeserializer.requireCountRemaining(copy.length, p, 1, 1, "modes");
		int nmodes = ATNDeserializer.toInt(copy[p++]);
		ATNDeserializer.requireCountRemaining(copy.length, p, nmodes, 1, "modes");
		for (int i = 0; i < nmodes; i++) {
			int s = ATNDeserializer.toInt(copy[p++]);
			buf.append("mode ").append(i).append(":").append(s).append('\n');
		}
		return p;
	}

	private static void decodeLegacyEdgesDecisionsActions(StringBuilder buf, char[] copy, int p, boolean isLexer) {
		ATNDeserializer.requireCountRemaining(copy.length, p, 1, 1, "edges");
		int nedges = ATNDeserializer.toInt(copy[p++]);
		ATNDeserializer.requireCountRemaining(copy.length, p, nedges, 6, "edges");
		for (int i = 0; i < nedges; i++) {
			int src = ATNDeserializer.toInt(copy[p]);
			int trg = ATNDeserializer.toInt(copy[p + 1]);
			int ttype = ATNDeserializer.toInt(copy[p + 2]);
			int arg1 = ATNDeserializer.toInt(copy[p + 3]);
			int arg2 = ATNDeserializer.toInt(copy[p + 4]);
			int arg3 = ATNDeserializer.toInt(copy[p + 5]);
			appendEdgeLine(buf, src, trg, ttype, arg1, arg2, arg3);
			p += 6;
		}

		ATNDeserializer.requireCountRemaining(copy.length, p, 1, 1, "decisions");
		int ndecisions = ATNDeserializer.toInt(copy[p++]);
		ATNDeserializer.requireCountRemaining(copy.length, p, ndecisions, 1, "decisions");
		for (int i = 0; i < ndecisions; i++) {
			int s = ATNDeserializer.toInt(copy[p++]);
			buf.append(i).append(":").append(s).append("\n");
		}

		if (isLexer) {
			ATNDeserializer.requireCountRemaining(copy.length, p, 1, 1, "lexer actions");
			int lexerActionCount = ATNDeserializer.toInt(copy[p++]);
			ATNDeserializer.requireCountRemaining(copy.length, p, lexerActionCount, 3, "lexer actions");
			for (int i = 0; i < lexerActionCount; i++) {
				ATNDeserializer.resolveLexerActionType(ATNDeserializer.toInt(copy[p++]));
				p += 2;
			}
		}
	}

	private static int decodeLegacyStates(StringBuilder buf, char[] data, int p, int nstates) {
		for (int i = 0; i < nstates; i++) {
			ATNDeserializer.requireCountRemaining(data.length, p, 1, 1, "state type");
			int stype = ATNDeserializer.toInt(data[p++]);
			if (stype == ATNState.INVALID_TYPE) {
				continue;
			}
			ATNDeserializer.requireCountRemaining(data.length, p, 1, 1, "state ruleIndex");
			int ruleIndex = ATNDeserializer.toInt(data[p++]);
			if (ruleIndex == Character.MAX_VALUE) {
				ruleIndex = -1;
			}
			boolean hasArg = false;
			int arg = 0;
			if (stype == ATNState.LOOP_END
				|| stype == ATNState.PLUS_BLOCK_START
				|| stype == ATNState.STAR_BLOCK_START
				|| stype == ATNState.BLOCK_START) {
				ATNDeserializer.requireCountRemaining(data.length, p, 1, 1, "state arg");
				arg = ATNDeserializer.toInt(data[p++]);
				hasArg = true;
			}
			appendStateLine(buf, i, stype, ruleIndex, hasArg, arg);
		}
		return p;
	}

	private static int skipLegacyStateList(char[] data, int p, String section) {
		ATNDeserializer.requireCountRemaining(data.length, p, 1, 1, section);
		int count = ATNDeserializer.toInt(data[p++]);
		ATNDeserializer.requireCountRemaining(data.length, p, count, 1, section);
		return p + count;
	}

	static String stateSerializationName(int stype) {
		if (stype < 0 || stype >= ATNState.serializationNames.size()) {
			throw new IllegalArgumentException("Invalid ATN state type: " + stype);
		}
		return ATNState.serializationNames.get(stype);
	}

	static String transitionSerializationName(int ttype) {
		if (ttype < 0 || ttype >= Transition.serializationNames.size()) {
			throw new IllegalArgumentException("Invalid ATN transition type: " + ttype);
		}
		return Transition.serializationNames.get(ttype);
	}

	static void appendStateLine(StringBuilder buf, int stateIndex, int stype, int ruleIndex, boolean hasArg, int arg) {
		buf.append(stateIndex).append(":")
			.append(stateSerializationName(stype)).append(" ")
			.append(ruleIndex);
		if (hasArg) {
			buf.append(" ").append(arg);
		}
		buf.append("\n");
	}

	static void appendRuleLine(StringBuilder buf, int ruleIndex, int startState, boolean isLexer, int tokenType) {
		if (isLexer) {
			buf.append("rule ").append(ruleIndex).append(":").append(startState).append(" ").append(tokenType).append('\n');
		}
		else {
			buf.append("rule ").append(ruleIndex).append(":").append(startState).append('\n');
		}
	}

	static void appendEdgeLine(StringBuilder buf, int src, int trg, int ttype, int arg1, int arg2, int arg3) {
		buf.append(src).append("->").append(trg)
			.append(" ").append(transitionSerializationName(ttype))
			.append(" ").append(arg1).append(",").append(arg2).append(",").append(arg3)
			.append("\n");
	}

	private int appendSets(StringBuilder buf, char[] data, int p, int nsets, int setIndexOffset, ATNDeserializer.UnicodeDeserializer unicodeDeserializer) {
		ATNDeserializer.requireCountRemaining(data.length, p, nsets, 2, "sets");
		final int elemSize = unicodeDeserializer.size();
		for (int i = 0; i < nsets; i++) {
			ATNDeserializer.requireCountRemaining(data.length, p, 2, 1, "set header");
			int nintervals = ATNDeserializer.toInt(data[p++]);
			buf.append(i + setIndexOffset).append(":");
			boolean containsEof = data[p++] != 0;
			if (containsEof) {
				buf.append(getTokenName(Token.EOF));
			}

			ATNDeserializer.requireCountRemaining(data.length, p, nintervals, 2 * elemSize, "set intervals");
			for (int j = 0; j < nintervals; j++) {
				if (containsEof || j > 0) {
					buf.append(", ");
				}

				int a = unicodeDeserializer.readUnicode(data, p);
				p += elemSize;
				int b = unicodeDeserializer.readUnicode(data, p);
				p += elemSize;
				if (a < Token.EOF || b < a) {
					throw new IllegalArgumentException("Invalid ATN set interval: [" + a + ".." + b + "].");
				}
				buf.append(getTokenName(a)).append("..").append(getTokenName(b));
			}
			buf.append("\n");
		}
		return p;
	}

	/**
	 * Returns a display name for token type {@code t}. Lexer characters in the BMP are quoted; other types use {@code tokenNames} when present.
	 *
	 * @param t token type, or {@code -1} for EOF
	 * @return the display name
	 */
	public String getTokenName(int t) {
		if ( t==-1 ) return "EOF";

		if ( atn.grammarType == ATNType.LEXER &&
			 t >= Character.MIN_VALUE && t <= Character.MAX_VALUE )
		{
			switch (t) {
			case '\n':
				return "'\\n'";
			case '\r':
				return "'\\r'";
			case '\t':
				return "'\\t'";
			case '\b':
				return "'\\b'";
			case '\f':
				return "'\\f'";
			case '\\':
				return "'\\\\'";
			case '\'':
				return "'\\''";
			default:
				if ( Character.UnicodeBlock.of((char)t)==Character.UnicodeBlock.BASIC_LATIN &&
					 !Character.isISOControl((char)t) ) {
					return '\''+Character.toString((char)t)+'\'';
				}
				// turn on the bit above max "\uFFFF" value so that we pad with zeros
				// then only take last 4 digits
				String hex = Integer.toHexString(t|0x10000).toUpperCase(Locale.ROOT).substring(1,5);
				String unicodeStr = "'\\u"+hex+"'";
				return unicodeStr;
			}
		}

		if (tokenNames != null && t >= 0 && t < tokenNames.size()) {
			return tokenNames.get(t);
		}

		return String.valueOf(t);
	}

	/**
	 * Used by Java target to encode short/int array as chars in string.
	 *
	 * @param atn ATN to serialize
	 * @param ruleNames rule names passed to the serializer, or {@code null}
	 * @return the serialization as a string of encoded characters
	 */
	public static String getSerializedAsString(ATN atn, List<String> ruleNames) {
		return new String(getSerializedAsChars(atn, ruleNames));
	}

	/**
	 * Serializes {@code atn}.
	 *
	 * @param atn ATN to serialize
	 * @param ruleNames rule names, or {@code null}
	 * @return the integer serialization
	 */
	public static IntegerList getSerialized(ATN atn, List<String> ruleNames) {
		return new ATNSerializer(atn, ruleNames).serialize();
	}

	/**
	 * Serializes {@code atn} as the character array consumed by {@link ATNDeserializer}.
	 *
	 * @param atn ATN to serialize
	 * @param ruleNames rule names, or {@code null}
	 * @return the encoded characters
	 */
	public static char[] getSerializedAsChars(ATN atn, List<String> ruleNames) {
		return Utils.toCharArray(getSerialized(atn, ruleNames));
	}

	/**
	 * Serializes {@code atn} and returns the readable dump from {@link #decode(char[])}.
	 *
	 * @param atn ATN to serialize
	 * @param ruleNames rule names, or {@code null}
	 * @param tokenNames token names used in the dump, or {@code null}
	 * @return the decoded text
	 */
	public static String getDecoded(ATN atn, List<String> ruleNames, List<String> tokenNames) {
		IntegerList serialized = getSerialized(atn, ruleNames);
		char[] data = Utils.toCharArray(serialized);
		return new ATNSerializer(atn, ruleNames, tokenNames).decode(data);
	}

	static void serializeUUID(IntegerList data, UUID uuid) {
		serializeLong(data, uuid.getLeastSignificantBits());
		serializeLong(data, uuid.getMostSignificantBits());
	}

	static void serializeLong(IntegerList data, long value) {
		serializeInt(data, (int) value);
		serializeInt(data, (int) (value >> 32));
	}

	/**
	 * Appends {@code value} as two characters, low 16 bits first.
	 *
	 * @param data list that receives the characters
	 * @param value integer to encode
	 */
	static void serializeInt(IntegerList data, int value) {
		data.add((char)value);
		data.add((char)(value >> 16));
	}
}
