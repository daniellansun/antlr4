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
	private static final class SetIndexTable {
		final List<IntervalSet> bmpSets = new ArrayList<>();
		final List<IntervalSet> smpSets = new ArrayList<>();
		private IntervalSet[] keys;
		private long[] meta;
		private int mask;
		private int resizeAt;
		private int size;

		SetIndexTable() {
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
			if (!set.isNil() && set.getMaxElement() <= Character.MAX_VALUE) {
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

	/** Serialize state descriptors, edge descriptors, and decision&rarr;state map
	 *  into list of ints:
	 *
	 * 		grammar-type, (ANTLRParser.LEXER, ...)
	 *  	max token type,
	 *  	num states,
	 *  	state-0-type ruleIndex, state-1-type ruleIndex, ... state-i-type ruleIndex optional-arg ...
	 *  	num rules,
	 *  	rule-1-start-state rule-1-args, rule-2-start-state  rule-2-args, ...
	 *  	(args are token type,actionIndex in lexer else 0,0)
	 *      num modes,
	 *      mode-0-start-state, mode-1-start-state, ... (parser has 0 modes)
	 *      num unicode-bmp-sets
	 *      bmp-set-0-interval-count intervals, bmp-set-1-interval-count intervals, ...
	 *      num unicode-smp-sets
	 *      smp-set-0-interval-count intervals, smp-set-1-interval-count intervals, ...
	 *	num total edges,
	 *      src, trg, edge-type, edge arg1, optional edge arg2 (present always), ...
	 *      num decisions,
	 *      decision-0-start-state, decision-1-start-state, ...
	 *
	 *  Convenient to pack into unsigned shorts to make as Java string.
	 *
	 * @return the serialized integers, starting with {@link ATNDeserializer#SERIALIZED_VERSION}
	 */
	public IntegerList serialize() {
		final List<ATNState> states = atn.states;
		final int numStates = states.size();
		IntegerList data = new IntegerList(Math.max(64, numStates * 8));
		data.add(ATNDeserializer.SERIALIZED_VERSION);
		serializeUUID(data, ATNDeserializer.SERIALIZED_UUID);

		// convert grammar type to ATN const to avoid dependence on ANTLRParser
		data.add(atn.grammarType.ordinal());
		data.add(atn.maxTokenType);
		int nedges = 0;

		SetIndexTable setTable = new SetIndexTable();
		IntegerList setEdgeEncoded = new IntegerList();

		// dump states, count edges and collect sets while doing so
		IntegerList nonGreedyStates = new IntegerList();
		IntegerList sllStates = new IntegerList();
		IntegerList precedenceStates = new IntegerList();
		data.add(numStates);
		for (int si = 0; si < numStates; si++) {
			ATNState s = states.get(si);
			if ( s==null ) { // might be optimized away
				data.add(ATNState.INVALID_TYPE);
				continue;
			}

			int stateType = s.getStateType();
			if (s instanceof DecisionState) {
				DecisionState decisionState = (DecisionState)s;
				if (decisionState.nonGreedy) {
					nonGreedyStates.add(s.stateNumber);
				}

				if (decisionState.sll) {
					sllStates.add(s.stateNumber);
				}
			}

			if (s instanceof RuleStartState && ((RuleStartState)s).isPrecedenceRule) {
				precedenceStates.add(s.stateNumber);
			}

			data.add(stateType);

			if (s.ruleIndex == -1) {
				data.add(Character.MAX_VALUE);
			}
			else {
				data.add(s.ruleIndex);
			}

			if ( stateType == ATNState.LOOP_END ) {
				data.add(((LoopEndState)s).loopBackState.stateNumber);
			}
			else if ( s instanceof BlockStartState ) {
				data.add(((BlockStartState)s).endState.stateNumber);
			}

			boolean isRuleStop = stateType == ATNState.RULE_STOP;
			int nTrans = s.getNumberOfTransitions();
			if (!isRuleStop) {
				// the deserializer can trivially derive these edges, so there's no need to serialize them
				nedges += nTrans;
			}

			for (int i = 0; i < nTrans; i++) {
				Transition t = s.transition(i);
				int edgeType = t.getSerializationType();
				if ( edgeType == Transition.SET || edgeType == Transition.NOT_SET ) {
					int encoded = setTable.add(((SetTransition) t).set);
					if (!isRuleStop) {
						setEdgeEncoded.add(encoded);
					}
				}
			}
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

		int nrules = atn.ruleToStartState.length;
		data.add(nrules);
		for (int r=0; r<nrules; r++) {
			RuleStartState ruleStartState = atn.ruleToStartState[r];
			data.add(ruleStartState.stateNumber);
			int ruleIndex = ruleStartState.ruleIndex;
			String ruleName = (ruleNames != null && ruleIndex >= 0 && ruleIndex < ruleNames.size())
				? ruleNames.get(ruleIndex) : null;
			boolean leftFactored = ruleStartState.leftFactored
				|| (ruleName != null && ruleName.indexOf(ATNSimulator.RULE_VARIANT_DELIMITER) >= 0);
			data.add(leftFactored ? 1 : 0);
			if (atn.grammarType == ATNType.LEXER) {
				if (atn.ruleToTokenType[r] == Token.EOF) {
					data.add(Character.MAX_VALUE);
				}
				else {
					data.add(atn.ruleToTokenType[r]);
				}
			}
		}

		int nmodes = atn.modeToStartState.size();
		data.add(nmodes);
		for (int i = 0; i < nmodes; i++) {
			data.add(atn.modeToStartState.get(i).stateNumber);
		}
		List<IntervalSet> bmpSets = setTable.bmpSets;
		List<IntervalSet> smpSets = setTable.smpSets;
		serializeSets(
			data,
			bmpSets,
			BMP_SERIALIZER);
		serializeSets(
			data,
			smpSets,
			SMP_SERIALIZER);
		final int bmpCount = bmpSets.size();

		data.add(nedges);
		int setEdgePos = 0;
		for (int si = 0; si < numStates; si++) {
			ATNState s = states.get(si);
			if ( s==null || s.getStateType() == ATNState.RULE_STOP ) {
				// might be optimized away or derived by deserializer
				continue;
			}

			for (int i = 0, nTrans = s.getNumberOfTransitions(); i < nTrans; i++) {
				Transition t = s.transition(i);

				if (states.get(t.target.stateNumber) == null) {
					throw new IllegalStateException("Cannot serialize a transition to a removed state.");
				}

				int src = s.stateNumber;
				int trg = t.target.stateNumber;
				int edgeType = t.getSerializationType();
				int arg1 = 0;
				int arg2 = 0;
				int arg3 = 0;
				switch ( edgeType ) {
					case Transition.RULE :
						trg = ((RuleTransition)t).followState.stateNumber;
						arg1 = ((RuleTransition)t).target.stateNumber;
						arg2 = ((RuleTransition)t).ruleIndex;
						arg3 = ((RuleTransition)t).precedence;
						break;
					case Transition.PRECEDENCE:
						PrecedencePredicateTransition ppt = (PrecedencePredicateTransition)t;
						arg1 = ppt.precedence;
						break;
					case Transition.PREDICATE :
						PredicateTransition pt = (PredicateTransition)t;
						arg1 = pt.ruleIndex;
						arg2 = pt.predIndex;
						arg3 = pt.isCtxDependent ? 1 : 0 ;
						break;
					case Transition.RANGE :
						arg1 = ((RangeTransition)t).from;
						arg2 = ((RangeTransition)t).to;
						if (arg1 == Token.EOF) {
							arg1 = 0;
							arg3 = 1;
						}

						break;
					case Transition.ATOM :
						arg1 = ((AtomTransition)t).label;
						if (arg1 == Token.EOF) {
							arg1 = 0;
							arg3 = 1;
						}

						break;
					case Transition.ACTION :
						ActionTransition at = (ActionTransition)t;
						arg1 = at.ruleIndex;
						arg2 = at.actionIndex;
						if (arg2 == -1) {
							arg2 = 0xFFFF;
						}

						arg3 = at.isCtxDependent ? 1 : 0 ;
						break;
					case Transition.SET :
					case Transition.NOT_SET :
						int encoded = setEdgeEncoded.get(setEdgePos++);
						arg1 = encoded >= 0 ? encoded : (bmpCount + ~encoded);
						break;
					case Transition.WILDCARD :
						break;
				}

				data.add(src);
				data.add(trg);
				data.add(edgeType);
				data.add(arg1);
				data.add(arg2);
				data.add(arg3);
			}
		}

		int ndecisions = atn.decisionToState.size();
		data.add(ndecisions);
		for (int i = 0; i < ndecisions; i++) {
			data.add(atn.decisionToState.get(i).stateNumber);
		}

		//
		// LEXER ACTIONS
		//
		if (atn.grammarType == ATNType.LEXER) {
			data.add(atn.lexerActions.length);
			for (LexerAction action : atn.lexerActions) {
				data.add(action.getActionType().ordinal());
				switch (action.getActionType()) {
				case CHANNEL:
					int channel = ((LexerChannelAction)action).getChannel();
					data.add(channel != -1 ? channel : 0xFFFF);
					data.add(0);
					break;

				case CUSTOM:
					int ruleIndex = ((LexerCustomAction)action).getRuleIndex();
					int actionIndex = ((LexerCustomAction)action).getActionIndex();
					data.add(ruleIndex != -1 ? ruleIndex : 0xFFFF);
					data.add(actionIndex != -1 ? actionIndex : 0xFFFF);
					break;

				case MODE:
					int mode = ((LexerModeAction)action).getMode();
					data.add(mode != -1 ? mode : 0xFFFF);
					data.add(0);
					break;

				case MORE:
					data.add(0);
					data.add(0);
					break;

				case POP_MODE:
					data.add(0);
					data.add(0);
					break;

				case PUSH_MODE:
					mode = ((LexerPushModeAction)action).getMode();
					data.add(mode != -1 ? mode : 0xFFFF);
					data.add(0);
					break;

				case SKIP:
					data.add(0);
					data.add(0);
					break;

				case TYPE:
					int type = ((LexerTypeAction)action).getType();
					data.add(type != -1 ? type : 0xFFFF);
					data.add(0);
					break;

				default:
					String message = String.format(Locale.getDefault(), "The specified lexer action type %s is not valid.", action.getActionType());
					throw new IllegalArgumentException(message);
				}
			}
		}

		// Note: This value shifting loop is documented in ATNDeserializer.
		// don't adjust the first value since that's the version number
		for (int i = 1, n = data.size(); i < n; i++) {
			int raw = data.get(i);
			if (raw < Character.MIN_VALUE || raw > Character.MAX_VALUE) {
				throw new UnsupportedOperationException("Serialized ATN data element "+
					                                        raw+
					                                        " element "+i+" out of range "+
					                                        (int)Character.MIN_VALUE+
					                                        ".."+
					                                        (int)Character.MAX_VALUE);
			}

			data.set(i, (raw + 2) & 0xFFFF);
		}

		return data;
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
			boolean containsEof = set.contains(Token.EOF);
			if (containsEof && ivals.get(0).b == Token.EOF) {
				data.add(nIvals - 1);
			}
			else {
				data.add(nIvals);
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
	 * @param data serialized characters; the array is cloned before it is adjusted
	 * @return the decoded text
	 * @throws UnsupportedOperationException if the version is not {@link ATNDeserializer#SERIALIZED_VERSION}
	 */
	public String decode(char[] data) {
		data = data.clone();
		// don't adjust the first value since that's the version number
		for (int i = 1; i < data.length; i++) {
			data[i] = (char)(data[i] - 2);
		}

		StringBuilder buf = new StringBuilder();
		int p = 0;
		int version = ATNDeserializer.toInt(data[p++]);
		if (version != ATNDeserializer.SERIALIZED_VERSION) {
			String reason = String.format("Could not deserialize ATN with version %d (expected %d).", version, ATNDeserializer.SERIALIZED_VERSION);
			throw new UnsupportedOperationException(new InvalidClassException(ATN.class.getName(), reason));
		}

		UUID uuid = ATNDeserializer.toUUID(data, p);
		p += 8;
		if (!uuid.equals(ATNDeserializer.SERIALIZED_UUID)) {
			String reason = String.format(Locale.getDefault(), "Could not deserialize ATN with UUID %s (expected %s).", uuid, ATNDeserializer.SERIALIZED_UUID);
			throw new UnsupportedOperationException(new InvalidClassException(ATN.class.getName(), reason));
		}

		p++; // skip grammarType
		int maxType = ATNDeserializer.toInt(data[p++]);
		buf.append("max type ").append(maxType).append("\n");
		int nstates = ATNDeserializer.toInt(data[p++]);
		for (int i=0; i<nstates; i++) {
			int stype = ATNDeserializer.toInt(data[p++]);
            if ( stype==ATNState.INVALID_TYPE ) continue; // ignore bad type of states
			int ruleIndex = ATNDeserializer.toInt(data[p++]);
			if (ruleIndex == Character.MAX_VALUE) {
				ruleIndex = -1;
			}

			String arg = "";
			if ( stype == ATNState.LOOP_END ) {
				int loopBackStateNumber = ATNDeserializer.toInt(data[p++]);
				arg = " "+loopBackStateNumber;
			}
			else if ( stype == ATNState.PLUS_BLOCK_START || stype == ATNState.STAR_BLOCK_START || stype == ATNState.BLOCK_START ) {
				int endStateNumber = ATNDeserializer.toInt(data[p++]);
				arg = " "+endStateNumber;
			}
			buf.append(i).append(":")
				.append(ATNState.serializationNames.get(stype)).append(" ")
				.append(ruleIndex).append(arg).append("\n");
		}

		// this code is meant to model the form of ATNDeserializer.deserialize,
		// since both need to be updated together whenever a change is made to
		// the serialization format. The "dead" code is only used in debugging
		// and testing scenarios, so the form you see here was kept for
		// improved maintainability.
		// start
		int numNonGreedyStates = ATNDeserializer.toInt(data[p++]);
		for (int i = 0; i < numNonGreedyStates; i++) {
			int stateNumber = ATNDeserializer.toInt(data[p++]);
		}

		int numSllStates = ATNDeserializer.toInt(data[p++]);
		for (int i = 0; i < numSllStates; i++) {
			int stateNumber = ATNDeserializer.toInt(data[p++]);
		}

		int numPrecedenceStates = ATNDeserializer.toInt(data[p++]);
		for (int i = 0; i < numPrecedenceStates; i++) {
			int stateNumber = ATNDeserializer.toInt(data[p++]);
		}
		// finish

		int nrules = ATNDeserializer.toInt(data[p++]);
		for (int i=0; i<nrules; i++) {
			int s = ATNDeserializer.toInt(data[p++]);
			@SuppressWarnings("unused")
			boolean leftFactored = ATNDeserializer.toInt(data[p++]) != 0;
            if (atn.grammarType == ATNType.LEXER) {
                int arg1 = ATNDeserializer.toInt(data[p++]);
                buf.append("rule ").append(i).append(":").append(s).append(" ").append(arg1).append('\n');
            }
            else {
                buf.append("rule ").append(i).append(":").append(s).append('\n');
            }
		}
		int nmodes = ATNDeserializer.toInt(data[p++]);
		for (int i=0; i<nmodes; i++) {
			int s = ATNDeserializer.toInt(data[p++]);
			buf.append("mode ").append(i).append(":").append(s).append('\n');
		}
		int numBMPSets = ATNDeserializer.toInt(data[p++]);
		p = appendSets(buf, data, p, numBMPSets, 0, ATNDeserializer.getUnicodeDeserializer(ATNDeserializer.UnicodeDeserializingMode.UNICODE_BMP));
		int numSMPSets = ATNDeserializer.toInt(data[p++]);
		p = appendSets(buf, data, p, numSMPSets, numBMPSets, ATNDeserializer.getUnicodeDeserializer(ATNDeserializer.UnicodeDeserializingMode.UNICODE_SMP));
		int nedges = ATNDeserializer.toInt(data[p++]);
		for (int i=0; i<nedges; i++) {
			int src = ATNDeserializer.toInt(data[p]);
			int trg = ATNDeserializer.toInt(data[p + 1]);
			int ttype = ATNDeserializer.toInt(data[p + 2]);
			int arg1 = ATNDeserializer.toInt(data[p + 3]);
			int arg2 = ATNDeserializer.toInt(data[p + 4]);
			int arg3 = ATNDeserializer.toInt(data[p + 5]);
			buf.append(src).append("->").append(trg)
				.append(" ").append(Transition.serializationNames.get(ttype))
				.append(" ").append(arg1).append(",").append(arg2).append(",").append(arg3)
				.append("\n");
			p += 6;
		}
		int ndecisions = ATNDeserializer.toInt(data[p++]);
		for (int i=0; i<ndecisions; i++) {
			int s = ATNDeserializer.toInt(data[p++]);
			buf.append(i).append(":").append(s).append("\n");
		}
		if (atn.grammarType == ATNType.LEXER) {
			// this code is meant to model the form of ATNDeserializer.deserialize,
			// since both need to be updated together whenever a change is made to
			// the serialization format. The "dead" code is only used in debugging
			// and testing scenarios, so the form you see here was kept for
			// improved maintainability.
			int lexerActionCount = ATNDeserializer.toInt(data[p++]);
			for (int i = 0; i < lexerActionCount; i++) {
				LexerActionType actionType = LexerActionType.values()[ATNDeserializer.toInt(data[p++])];
				int data1 = ATNDeserializer.toInt(data[p++]);
				int data2 = ATNDeserializer.toInt(data[p++]);
			}
		}
		return buf.toString();
	}

	private int appendSets(StringBuilder buf, char[] data, int p, int nsets, int setIndexOffset, ATNDeserializer.UnicodeDeserializer unicodeDeserializer) {
		for (int i=0; i<nsets; i++) {
			int nintervals = ATNDeserializer.toInt(data[p++]);
			buf.append(i+setIndexOffset).append(":");
			boolean containsEof = data[p++] != 0;
			if (containsEof) {
				buf.append(getTokenName(Token.EOF));
			}

			for (int j=0; j<nintervals; j++) {
				if ( containsEof || j>0 ) {
					buf.append(", ");
				}

				int a = unicodeDeserializer.readUnicode(data, p);
				p += unicodeDeserializer.size();
				int b = unicodeDeserializer.readUnicode(data, p);
				p += unicodeDeserializer.size();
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
				String hex = Integer.toHexString(t|0x10000).toUpperCase().substring(1,5);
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

	private void serializeUUID(IntegerList data, UUID uuid) {
		serializeLong(data, uuid.getLeastSignificantBits());
		serializeLong(data, uuid.getMostSignificantBits());
	}

	private void serializeLong(IntegerList data, long value) {
		serializeInt(data, (int)value);
		serializeInt(data, (int)(value >> 32));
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
