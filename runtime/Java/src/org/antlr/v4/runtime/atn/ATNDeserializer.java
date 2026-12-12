/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import com.carrotsearch.hppc.LongHashSet;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;

import java.io.InvalidClassException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 *
 * @author Sam Harwell
 */
public class ATNDeserializer {
	public static final int SERIALIZED_VERSION;
	static {
		/* This value should never change. Updates following this version are
		 * reflected as change in the unique ID SERIALIZED_UUID.
		 */
		SERIALIZED_VERSION = 3;
	}

	/**
	 * This is the earliest supported serialized UUID.
	 */
	private static final UUID BASE_SERIALIZED_UUID;
	/**
	 * This UUID indicates an extension of {@link #ADDED_PRECEDENCE_TRANSITIONS}
	 * for the addition of lexer actions encoded as a sequence of
	 * {@link LexerAction} instances.
	 */
	private static final UUID ADDED_LEXER_ACTIONS;
	/**
	 * This UUID indicates the serialized ATN contains two sets of
	 * IntervalSets, where the second set's values are encoded as
	 * 32-bit integers to support the full Unicode SMP range up to U+10FFFF.
	 */
	private static final UUID ADDED_UNICODE_SMP;
	/**
	 * This list contains all of the currently supported UUIDs, ordered by when
	 * the feature first appeared in this branch.
	 */
	private static final List<UUID> SUPPORTED_UUIDS;

	/**
	 * This is the current serialized UUID.
	 */
	public static final UUID SERIALIZED_UUID;
	static {
		/* WARNING: DO NOT MERGE THESE LINES. If UUIDs differ during a merge,
		 * resolve the conflict by generating a new ID!
		 */
		BASE_SERIALIZED_UUID = UUID.fromString("E4178468-DF95-44D0-AD87-F22A5D5FB6D3");
		ADDED_LEXER_ACTIONS = UUID.fromString("AB35191A-1603-487E-B75A-479B831EAF6D");
		ADDED_UNICODE_SMP = UUID.fromString("C23FEA89-0605-4f51-AFB8-058BCAB8C91B");

		SUPPORTED_UUIDS = new ArrayList<>();
		SUPPORTED_UUIDS.add(BASE_SERIALIZED_UUID);
		SUPPORTED_UUIDS.add(ADDED_LEXER_ACTIONS);
		SUPPORTED_UUIDS.add(ADDED_UNICODE_SMP);

		SERIALIZED_UUID = ADDED_UNICODE_SMP;
	}

	private static final ATNType[] ATN_TYPES = ATNType.values();
	private static final LexerActionType[] LEXER_ACTION_TYPES = LexerActionType.values();

	interface UnicodeDeserializer {
		// Wrapper for readInt() or readInt32()
		int readUnicode(char[] data, int p);

		// Work around Java not allowing mutation of captured variables
		// by returning amount by which to increment p after each read
		int size();
	}

	enum UnicodeDeserializingMode {
		UNICODE_BMP,
		UNICODE_SMP
	}

	private static final UnicodeDeserializer BMP_DESERIALIZER = new UnicodeDeserializer() {
		@Override
		public int readUnicode(char[] data, int p) {
			return toInt(data[p]);
		}

		@Override
		public int size() {
			return 1;
		}
	};

	private static final UnicodeDeserializer SMP_DESERIALIZER = new UnicodeDeserializer() {
		@Override
		public int readUnicode(char[] data, int p) {
			return toInt32(data, p);
		}

		@Override
		public int size() {
			return 2;
		}
	};

	static UnicodeDeserializer getUnicodeDeserializer(UnicodeDeserializingMode mode) {
		return mode == UnicodeDeserializingMode.UNICODE_BMP ? BMP_DESERIALIZER : SMP_DESERIALIZER;
	}

	@NotNull
	private final ATNDeserializationOptions deserializationOptions;

	public ATNDeserializer() {
		this(ATNDeserializationOptions.getDefaultOptions());
	}

	public ATNDeserializer(@Nullable ATNDeserializationOptions deserializationOptions) {
		if (deserializationOptions == null) {
			deserializationOptions = ATNDeserializationOptions.getDefaultOptions();
		}

		this.deserializationOptions = deserializationOptions;
	}

	/**
	 * Determines if a particular serialized representation of an ATN supports
	 * a particular feature, identified by the {@link UUID} used for serializing
	 * the ATN at the time the feature was first introduced.
	 *
	 * @param feature The {@link UUID} marking the first time the feature was
	 * supported in the serialized ATN.
	 * @param actualUuid The {@link UUID} of the actual serialized ATN which is
	 * currently being deserialized.
	 * @return {@code true} if the {@code actualUuid} value represents a
	 * serialized ATN at or after the feature identified by {@code feature} was
	 * introduced; otherwise, {@code false}.
	 */
	protected boolean isFeatureSupported(UUID feature, UUID actualUuid) {
		int featureIndex = SUPPORTED_UUIDS.indexOf(feature);
		if (featureIndex < 0) {
			return false;
		}

		return SUPPORTED_UUIDS.indexOf(actualUuid) >= featureIndex;
	}

	/**
	 * Deserializes an ATN from its serialized {@link String} form.
	 *
	 * <p>This path is preferred for generated recognizers: {@link String#toCharArray()}
	 * produces a private buffer that is mutated in place for the historical
	 * {@code +2} encoding shift, avoiding a second defensive {@code clone()} that
	 * the {@link #deserialize(char[])} overload must perform for caller safety.</p>
	 *
	 * @param data the serialized ATN (tool-encoded string literal)
	 * @return the reconstructed ATN
	 */
	@NotNull
	public ATN deserialize(@NotNull String data) {
		// Single allocation: toCharArray() is private to us and safe to mutate.
		return deserializeMutating(data.toCharArray());
	}

	/**
	 * Deserializes an ATN from a char array.
	 *
	 * <p>The input array is defensively cloned before the decoding shift is
	 * applied so callers may reuse {@code data} afterward. Prefer
	 * {@link #deserialize(String)} when the source is a string constant to
	 * avoid the clone.</p>
	 *
	 * @param data the serialized ATN characters
	 * @return the reconstructed ATN
	 */
	@NotNull
	@SuppressWarnings("deprecation")
	public ATN deserialize(@NotNull char[] data) {
		return deserializeMutating(data.clone());
	}

	/**
	 * Internal deserialize that mutates {@code data} in place (decoding shift).
	 * Callers must pass a buffer they exclusively own.
	 */
	@SuppressWarnings("deprecation")
	private ATN deserializeMutating(@NotNull char[] data) {
		// Each char value in data is shifted by +2 at the entry to this method.
		// This is an encoding optimization targeting the serialized values 0
		// and -1 (serialized to 0xFFFF), each of which are very common in the
		// serialized form of the ATN. In the modified UTF-8 that Java uses for
		// compiled string literals, these two character values have multi-byte
		// forms. By shifting each value by +2, they become characters 2 and 1
		// prior to writing the string, each of which have single-byte
		// representations. Since the shift occurs in the tool during ATN
		// serialization, each target is responsible for adjusting the values
		// during deserialization.
		//
		// As a special case, note that the first element of data is not
		// adjusted because it contains the major version number of the
		// serialized ATN, which was fixed at 3 at the time the value shifting
		// was implemented.
		if (data.length == 0) {
			throw new IllegalArgumentException("Serialized ATN data is empty.");
		}
		for (int i = 1; i < data.length; i++) {
			data[i] = (char)(data[i] - 2);
		}

		int p = 0;
		int version = toInt(data[p++]);
		if (version != SERIALIZED_VERSION) {
			String reason = String.format(Locale.getDefault(), "Could not deserialize ATN with version %d (expected %d).", version, SERIALIZED_VERSION);
			throw new UnsupportedOperationException(new InvalidClassException(ATN.class.getName(), reason));
		}

		if (data.length < 12) {
			throw new IllegalArgumentException("Serialized ATN data is truncated (length " + data.length + ").");
		}
		UUID uuid = toUUID(data, p);
		p += 8;
		if (!SUPPORTED_UUIDS.contains(uuid)) {
			String reason = String.format(Locale.getDefault(), "Could not deserialize ATN with UUID %s (expected %s or a legacy UUID).", uuid, SERIALIZED_UUID);
			throw new UnsupportedOperationException(new InvalidClassException(ATN.class.getName(), reason));
		}

		boolean supportsLexerActions = isFeatureSupported(ADDED_LEXER_ACTIONS, uuid);

		int grammarTypeOrdinal = toInt(data[p++]);
		if (grammarTypeOrdinal >= ATN_TYPES.length) {
			throw new IllegalArgumentException("Invalid ATN grammar type ordinal: " + grammarTypeOrdinal);
		}
		ATNType grammarType = ATN_TYPES[grammarTypeOrdinal];
		int maxTokenType = toInt(data[p++]);
		ATN atn = new ATN(grammarType, maxTokenType);

		//
		// STATES
		//
		List<Tuple2<LoopEndState, Integer>> loopBackStateNumbers = new ArrayList<>();
		List<Tuple2<BlockStartState, Integer>> endStateNumbers = new ArrayList<>();
		requireRemaining(data, p, 1);
		int nstates = toInt(data[p++]);
		if (atn.states instanceof ArrayList) {
			((ArrayList<ATNState>) atn.states).ensureCapacity(nstates);
		}
		for (int i=0; i<nstates; i++) {
			requireRemaining(data, p, 1);
			int stype = toInt(data[p++]);
			// ignore bad type of states
			if ( stype==ATNState.INVALID_TYPE ) {
				atn.addState(null);
				continue;
			}

			requireRemaining(data, p, 1);
			int ruleIndex = toInt(data[p++]);
			if (ruleIndex == Character.MAX_VALUE) {
				ruleIndex = -1;
			}

			ATNState s = stateFactory(stype, ruleIndex);
			if ( stype == ATNState.LOOP_END ) { // special case
				requireRemaining(data, p, 1);
				int loopBackStateNumber = toInt(data[p++]);
				loopBackStateNumbers.add(Tuple.create((LoopEndState)s, loopBackStateNumber));
			}
			else if (s instanceof BlockStartState) {
				requireRemaining(data, p, 1);
				int endStateNumber = toInt(data[p++]);
				endStateNumbers.add(Tuple.create((BlockStartState)s, endStateNumber));
			}
			atn.addState(s);
		}

		// delay the assignment of loop back and end states until we know all the state instances have been initialized
		for (Tuple2<LoopEndState, Integer> pair : loopBackStateNumbers) {
			pair.getItem1().loopBackState = requireStateAllowNull(atn, pair.getItem2());
		}

		for (Tuple2<BlockStartState, Integer> pair : endStateNumbers) {
			ATNState endState = requireStateAllowNull(atn, pair.getItem2());
			if (endState != null && !(endState instanceof BlockEndState)) {
				throw new IllegalArgumentException("ATN state " + pair.getItem2() + " is not a BlockEndState.");
			}
			pair.getItem1().endState = (BlockEndState) endState;
		}

		requireRemaining(data, p, 1);
		int numNonGreedyStates = toInt(data[p++]);
		requireRemaining(data, p, numNonGreedyStates);
		for (int i = 0; i < numNonGreedyStates; i++) {
			int stateNumber = toInt(data[p++]);
			requireStateOfType(atn, stateNumber, DecisionState.class).nonGreedy = true;
		}

		requireRemaining(data, p, 1);
		int numSllDecisions = toInt(data[p++]);
		requireRemaining(data, p, numSllDecisions);
		for (int i = 0; i < numSllDecisions; i++) {
			int stateNumber = toInt(data[p++]);
			requireStateOfType(atn, stateNumber, DecisionState.class).sll = true;
		}

		requireRemaining(data, p, 1);
		int numPrecedenceStates = toInt(data[p++]);
		requireRemaining(data, p, numPrecedenceStates);
		for (int i = 0; i < numPrecedenceStates; i++) {
			int stateNumber = toInt(data[p++]);
			requireStateOfType(atn, stateNumber, RuleStartState.class).isPrecedenceRule = true;
		}

		//
		// RULES
		//
		requireRemaining(data, p, 1);
		int nrules = toInt(data[p++]);
		if ( atn.grammarType == ATNType.LEXER ) {
			atn.ruleToTokenType = new int[nrules];
		}

		atn.ruleToStartState = new RuleStartState[nrules];
		for (int i=0; i<nrules; i++) {
			requireRemaining(data, p, 2);
			int s = toInt(data[p++]);
			RuleStartState startState = requireStateOfType(atn, s, RuleStartState.class);
			startState.leftFactored = toInt(data[p++]) != 0;
			atn.ruleToStartState[i] = startState;
			if ( atn.grammarType == ATNType.LEXER ) {
				requireRemaining(data, p, 1);
				int tokenType = toInt(data[p++]);
				if (tokenType == 0xFFFF) {
					tokenType = Token.EOF;
				}

				atn.ruleToTokenType[i] = tokenType;

				if (!isFeatureSupported(ADDED_LEXER_ACTIONS, uuid)) {
					// this piece of unused metadata was serialized prior to the
					// addition of LexerAction
					requireRemaining(data, p, 1);
					int actionIndexIgnored = toInt(data[p++]);
					if (actionIndexIgnored == 0xFFFF) {
						actionIndexIgnored = -1;
					}
				}
			}
		}

		atn.ruleToStopState = new RuleStopState[nrules];
		for (ATNState state : atn.states) {
			if (!(state instanceof RuleStopState)) {
				continue;
			}
			if (state.ruleIndex < 0 || state.ruleIndex >= nrules) {
				throw new IllegalArgumentException("Invalid rule index on RuleStopState: " + state.ruleIndex);
			}

			RuleStopState stopState = (RuleStopState)state;
			atn.ruleToStopState[state.ruleIndex] = stopState;
			atn.ruleToStartState[state.ruleIndex].stopState = stopState;
		}

		//
		// MODES
		//
		requireRemaining(data, p, 1);
		int nmodes = toInt(data[p++]);
		requireRemaining(data, p, nmodes);
		for (int i=0; i<nmodes; i++) {
			int s = toInt(data[p++]);
			atn.modeToStartState.add(requireStateOfType(atn, s, TokensStartState.class));
		}

		atn.modeToDFA = new DFA[nmodes];
		for (int i = 0; i < nmodes; i++) {
			atn.modeToDFA[i] = new DFA(atn.modeToStartState.get(i));
		}

		//
		// SETS
		//
		List<IntervalSet> sets = new ArrayList<>();

		// First, read all sets with 16-bit Unicode code points <= U+FFFF.
		p = deserializeSets(data, p, sets, getUnicodeDeserializer(UnicodeDeserializingMode.UNICODE_BMP));

		// Next, if the ATN was serialized with the Unicode SMP feature,
		// deserialize sets with 32-bit arguments <= U+10FFFF.
		if (isFeatureSupported(ADDED_UNICODE_SMP, uuid)) {
			int previousSetCount = sets.size();
			p = deserializeSets(data, p, sets, getUnicodeDeserializer(UnicodeDeserializingMode.UNICODE_SMP));
			atn.setHasUnicodeSMPTransitions(sets.size() > previousSetCount);
		}

		//
		// EDGES
		//
		requireRemaining(data, p, 1);
		int nedges = toInt(data[p++]);
		requireRemaining(data, p, nedges * 6);
		for (int i=0; i<nedges; i++) {
			int src = toInt(data[p]);
			int trg = toInt(data[p+1]);
			int ttype = toInt(data[p+2]);
			int arg1 = toInt(data[p+3]);
			int arg2 = toInt(data[p+4]);
			int arg3 = toInt(data[p+5]);
			Transition trans = edgeFactory(atn, ttype, src, trg, arg1, arg2, arg3, sets);
			ATNState srcState = requireState(atn, src);
			srcState.addTransition(trans);
			p += 6;
		}

		// edges for rule stop states can be derived, so they aren't serialized
		// Deduplicate (targetRuleIndex, followStateNumber, outermostPrecedenceReturnFlag)
		// using private primitive HPPC LongHashSet while preserving discovery order.
		LongHashSet seenReturnTransitions = new LongHashSet();
		for (ATNState state : atn.states) {
			if (state == null) {
				continue;
			}
			boolean returningToLeftFactored = state.ruleIndex >= 0
				&& state.ruleIndex < atn.ruleToStartState.length
				&& atn.ruleToStartState[state.ruleIndex].leftFactored;
			for (int i = 0; i < state.getNumberOfTransitions(); i++) {
				Transition t = state.transition(i);
				if (!(t instanceof RuleTransition)) {
					continue;
				}

				RuleTransition ruleTransition = (RuleTransition)t;
				int targetRuleIndex = ruleTransition.target.ruleIndex;
				if (targetRuleIndex < 0 || targetRuleIndex >= atn.ruleToStartState.length) {
					throw new IllegalArgumentException("Invalid target rule index: " + targetRuleIndex);
				}
				boolean returningFromLeftFactored = atn.ruleToStartState[targetRuleIndex].leftFactored;
				if (!returningFromLeftFactored && returningToLeftFactored) {
					continue;
				}

				int outermostPrecedenceReturn = -1;
				if (atn.ruleToStartState[targetRuleIndex].isPrecedenceRule && ruleTransition.precedence == 0) {
					outermostPrecedenceReturn = targetRuleIndex;
				}

				int followStateNumber = ruleTransition.followState.stateNumber;
				long key = (((long) targetRuleIndex) << 33)
					| (((long) followStateNumber & 0xFFFFFFFFL) << 1)
					| (outermostPrecedenceReturn >= 0 ? 1L : 0L);
				if (seenReturnTransitions.add(key)) {
					RuleStopState stopState = atn.ruleToStopState[targetRuleIndex];
					if (stopState == null) {
						throw new IllegalArgumentException("Missing stop state for rule " + targetRuleIndex);
					}
					EpsilonTransition transition = new EpsilonTransition(ruleTransition.followState, outermostPrecedenceReturn);
					stopState.addTransition(transition);
				}
			}
		}

		for (ATNState state : atn.states) {
			if (state == null) {
				continue;
			}
			if (state instanceof BlockStartState) {
				// we need to know the end state to set its start state
				if (((BlockStartState)state).endState == null) {
					throw new IllegalStateException();
				}

				// block end states can only be associated to a single block start state
				if (((BlockStartState)state).endState.startState != null) {
					throw new IllegalStateException();
				}

				((BlockStartState)state).endState.startState = (BlockStartState)state;
			}

			if (state instanceof PlusLoopbackState) {
				PlusLoopbackState loopbackState = (PlusLoopbackState)state;
				for (int i = 0; i < loopbackState.getNumberOfTransitions(); i++) {
					ATNState target = loopbackState.transition(i).target;
					if (target instanceof PlusBlockStartState) {
						((PlusBlockStartState)target).loopBackState = loopbackState;
					}
				}
			}
			else if (state instanceof StarLoopbackState) {
				StarLoopbackState loopbackState = (StarLoopbackState)state;
				for (int i = 0; i < loopbackState.getNumberOfTransitions(); i++) {
					ATNState target = loopbackState.transition(i).target;
					if (target instanceof StarLoopEntryState) {
						((StarLoopEntryState)target).loopBackState = loopbackState;
					}
				}
			}
		}

		//
		// DECISIONS
		//
		requireRemaining(data, p, 1);
		int ndecisions = toInt(data[p++]);
		requireRemaining(data, p, ndecisions);
		for (int i=1; i<=ndecisions; i++) {
			int s = toInt(data[p++]);
			DecisionState decState = requireStateOfType(atn, s, DecisionState.class);
			atn.decisionToState.add(decState);
			decState.decision = i-1;
		}

		//
		// LEXER ACTIONS
		//
		if (atn.grammarType == ATNType.LEXER) {
			if (supportsLexerActions) {
				requireRemaining(data, p, 1);
				int nlexerActions = toInt(data[p++]);
				requireRemaining(data, p, nlexerActions * 3);
				atn.lexerActions = new LexerAction[nlexerActions];
				for (int i = 0; i < atn.lexerActions.length; i++) {
					int actionOrdinal = toInt(data[p++]);
					if (actionOrdinal >= LEXER_ACTION_TYPES.length) {
						throw new IllegalArgumentException("Invalid LexerActionType ordinal: " + actionOrdinal);
					}
					LexerActionType actionType = LEXER_ACTION_TYPES[actionOrdinal];
					int data1 = toInt(data[p++]);
					if (data1 == 0xFFFF) {
						data1 = -1;
					}

					int data2 = toInt(data[p++]);
					if (data2 == 0xFFFF) {
						data2 = -1;
					}

					LexerAction lexerAction = lexerActionFactory(actionType, data1, data2);

					atn.lexerActions[i] = lexerAction;
				}
			}
			else {
				// for compatibility with older serialized ATNs, convert the old
				// serialized action index for action transitions to the new
				// form, which is the index of a LexerCustomAction
				List<LexerAction> legacyLexerActions = new ArrayList<>();
				for (ATNState state : atn.states) {
					if (state == null) {
						continue;
					}
					for (int i = 0; i < state.getNumberOfTransitions(); i++) {
						Transition transition = state.transition(i);
						if (!(transition instanceof ActionTransition)) {
							continue;
						}

						int ruleIndex = ((ActionTransition)transition).ruleIndex;
						int actionIndex = ((ActionTransition)transition).actionIndex;
						LexerCustomAction lexerAction = new LexerCustomAction(ruleIndex, actionIndex);
						state.setTransition(i, new ActionTransition(transition.target, ruleIndex, legacyLexerActions.size(), false));
						legacyLexerActions.add(lexerAction);
					}
				}

				atn.lexerActions = legacyLexerActions.toArray(new LexerAction[0]);
			}
		}

		markPrecedenceDecisions(atn);

		atn.decisionToDFA = new DFA[ndecisions];
		for (int i = 0; i < ndecisions; i++) {
			atn.decisionToDFA[i] = new DFA(atn.decisionToState.get(i), i);
		}
		atn.ensureLl1Dense(ndecisions);

		if (deserializationOptions.isVerifyATN()) {
			verifyATN(atn);
		}

		if (deserializationOptions.isGenerateRuleBypassTransitions() && atn.grammarType == ATNType.PARSER) {
			atn.ruleToTokenType = new int[atn.ruleToStartState.length];
			for (int i = 0; i < atn.ruleToStartState.length; i++) {
				atn.ruleToTokenType[i] = atn.maxTokenType + i + 1;
			}

			for (int i = 0; i < atn.ruleToStartState.length; i++) {
				BasicBlockStartState bypassStart = new BasicBlockStartState();
				bypassStart.ruleIndex = i;
				atn.addState(bypassStart);

				BlockEndState bypassStop = new BlockEndState();
				bypassStop.ruleIndex = i;
				atn.addState(bypassStop);

				bypassStart.endState = bypassStop;
				atn.defineDecisionState(bypassStart);

				bypassStop.startState = bypassStart;

				ATNState endState;
				Transition excludeTransition = null;
				if (atn.ruleToStartState[i].isPrecedenceRule) {
					// wrap from the beginning of the rule to the StarLoopEntryState
					endState = null;
					for (ATNState state : atn.states) {
						if (state == null || state.ruleIndex != i) {
							continue;
						}

						if (!(state instanceof StarLoopEntryState)) {
							continue;
						}

						ATNState maybeLoopEndState = state.transition(state.getNumberOfTransitions() - 1).target;
						if (!(maybeLoopEndState instanceof LoopEndState)) {
							continue;
						}

						if (maybeLoopEndState.epsilonOnlyTransitions && maybeLoopEndState.transition(0).target instanceof RuleStopState) {
							endState = state;
							break;
						}
					}

					if (endState == null) {
						throw new UnsupportedOperationException("Couldn't identify final state of the precedence rule prefix section.");
					}

					excludeTransition = ((StarLoopEntryState)endState).loopBackState.transition(0);
				}
				else {
					endState = atn.ruleToStopState[i];
				}

				// all non-excluded transitions that currently target end state need to target blockEnd instead
				for (ATNState state : atn.states) {
					if (state == null) {
						continue;
					}
					for (Transition transition : state.transitions) {
						if (transition == excludeTransition) {
							continue;
						}

						if (transition.target == endState) {
							transition.target = bypassStop;
						}
					}
				}

				// all transitions leaving the rule start state need to leave blockStart instead
				while (atn.ruleToStartState[i].getNumberOfTransitions() > 0) {
					Transition transition = atn.ruleToStartState[i].removeTransition(atn.ruleToStartState[i].getNumberOfTransitions() - 1);
					bypassStart.addTransition(transition);
				}

				// link the new states
				atn.ruleToStartState[i].addTransition(new EpsilonTransition(bypassStart));
				bypassStop.addTransition(new EpsilonTransition(endState));

				ATNState matchState = new BasicState();
				atn.addState(matchState);
				matchState.addTransition(new AtomTransition(bypassStop, atn.ruleToTokenType[i]));
				bypassStart.addTransition(new EpsilonTransition(matchState));
			}

			if (deserializationOptions.isVerifyATN()) {
				// reverify after modification
				verifyATN(atn);
			}
			atn.ensureLl1Dense(atn.decisionToState.size());
		}

		if (deserializationOptions.isOptimize()) {
			boolean converged = false;
			for (int pass = 0; pass < MAX_OPTIMIZATION_PASSES; pass++) {
				int optimizationCount = 0;
				optimizationCount += inlineSetRules(atn);
				optimizationCount += combineChainedEpsilons(atn);
				boolean preserveOrder = atn.grammarType == ATNType.LEXER;
				optimizationCount += optimizeSets(atn, preserveOrder);
				if (optimizationCount == 0) {
					converged = true;
					break;
				}
			}
			if (!converged) {
				throw new IllegalStateException(
					"ATN optimization did not converge within " + MAX_OPTIMIZATION_PASSES + " passes.");
			}

			if (deserializationOptions.isVerifyATN()) {
				// reverify after modification
				verifyATN(atn);
			}
		}

		identifyTailCalls(atn);

		// PERF: Freeze optimized transition lists into arrays and mark all
		// SetTransition IntervalSets read-only so IntervalSet.fastBits O(1)
		// bitmask lookup is active on prediction hot paths.
		for (int i = 0, n = atn.states.size(); i < n; i++) {
			ATNState state = atn.states.get(i);
			if (state != null) {
				state.freezeOptimizedTransitions();
				Transition[] frozen = state.frozenOptimizedTransitions();
				for (int j = 0; j < frozen.length; j++) {
					Transition t = frozen[j];
					if (t instanceof SetTransition) {
						((SetTransition) t).set.setReadonly(true);
					}
				}
			}
		}
		atn.freezeStatesSnapshot();
		atn.buildAndPublishStaticSummary();

		return atn;
	}

	private static final int MAX_OPTIMIZATION_PASSES = 64;
	private static final int MAX_COMBINED_EPSILON_TRANSITIONS = 1024;

	private static void requireRemaining(char[] data, int p, int count) {
		if (count < 0 || p < 0 || p > data.length - count) {
			throw new IllegalArgumentException("Serialized ATN data is truncated at offset " + p + ".");
		}
	}

	@Nullable
	private static ATNState requireStateAllowNull(ATN atn, int stateNumber) {
		if (stateNumber < 0 || stateNumber >= atn.states.size()) {
			throw new IllegalArgumentException("Invalid ATN state number: " + stateNumber);
		}
		return atn.states.get(stateNumber);
	}

	@NotNull
	private static ATNState requireState(ATN atn, int stateNumber) {
		ATNState state = requireStateAllowNull(atn, stateNumber);
		if (state == null) {
			throw new IllegalArgumentException("Referenced ATN state is null: " + stateNumber);
		}
		return state;
	}

	@NotNull
	private static <T extends ATNState> T requireStateOfType(ATN atn, int stateNumber, Class<T> type) {
		ATNState state = requireState(atn, stateNumber);
		if (!type.isInstance(state)) {
			throw new IllegalArgumentException("ATN state " + stateNumber + " is not a " + type.getSimpleName() + ".");
		}
		return type.cast(state);
	}

	private int deserializeSets(char[] data, int p, List<IntervalSet> sets, UnicodeDeserializer unicodeDeserializer) {
		requireRemaining(data, p, 1);
		int nsets = toInt(data[p++]);
		final int elemSize = unicodeDeserializer.size();
		for (int i=0; i<nsets; i++) {
			requireRemaining(data, p, 2);
			int nintervals = toInt(data[p]);
			p++;
			IntervalSet set = new IntervalSet();
			sets.add(set);

			boolean containsEof = toInt(data[p++]) != 0;
			if (containsEof) {
				set.add(-1);
			}

			long needChars = (long) nintervals * 2L * elemSize;
			if (needChars > data.length - p) {
				throw new IllegalArgumentException("Serialized ATN set data is truncated at offset " + p + ".");
			}
			for (int j=0; j<nintervals; j++) {
				int a = unicodeDeserializer.readUnicode(data, p);
				p += elemSize;
				int b = unicodeDeserializer.readUnicode(data, p);
				p += elemSize;
				set.add(a, b);
			}
			set.setReadonly(true);
		}
		return p;
	}

	/**
	 * Analyze the {@link StarLoopEntryState} states in the specified ATN to set
	 * the {@link StarLoopEntryState#precedenceRuleDecision} field to the
	 * correct value.
	 *
	 * @param atn The ATN.
	 */
	protected void markPrecedenceDecisions(@NotNull ATN atn) {
		StarLoopEntryState[] rulePrecedenceDecisions = new StarLoopEntryState[atn.ruleToStartState.length];

		for (ATNState state : atn.states) {
			if (!(state instanceof StarLoopEntryState)) {
				continue;
			}

			/* We analyze the ATN to determine if this ATN decision state is the
			 * decision for the closure block that determines whether a
			 * precedence rule should continue or complete.
			 */
			if (state.ruleIndex < 0 || state.ruleIndex >= atn.ruleToStartState.length
				|| atn.ruleToStartState[state.ruleIndex] == null) {
				throw new IllegalArgumentException("Invalid rule index " + state.ruleIndex + " on StarLoopEntryState");
			}
			if (atn.ruleToStartState[state.ruleIndex].isPrecedenceRule) {
				int numTransitions = state.getNumberOfTransitions();
				if (numTransitions <= 0) {
					throw new IllegalArgumentException("Precedence StarLoopEntryState has no outgoing transitions");
				}
				ATNState maybeLoopEndState = state.transition(numTransitions - 1).target;
				if (maybeLoopEndState instanceof LoopEndState) {
					if (maybeLoopEndState.epsilonOnlyTransitions
						&& maybeLoopEndState.getNumberOfTransitions() > 0
						&& maybeLoopEndState.transition(0).target instanceof RuleStopState) {
						StarLoopEntryState loopEntry = (StarLoopEntryState) state;
						rulePrecedenceDecisions[state.ruleIndex] = loopEntry;
						loopEntry.precedenceRuleDecision = true;
						loopEntry.precedenceLoopbackStates = new BitSet(atn.states.size());
					}
				}
			}
		}

		// After marking precedence decisions, we go back through and fill in
		// StarLoopEntryState.precedenceLoopbackStates.
		for (int ruleIndex = 0; ruleIndex < rulePrecedenceDecisions.length; ruleIndex++) {
			StarLoopEntryState loopEntry = rulePrecedenceDecisions[ruleIndex];
			if (loopEntry == null) {
				continue;
			}
			RuleStopState stopState = atn.ruleToStopState[ruleIndex];
			if (stopState == null) {
				throw new IllegalArgumentException("Missing stop state for precedence rule " + ruleIndex);
			}
			for (Transition transition : stopState.transitions) {
				if (transition.getSerializationType() != Transition.EPSILON) {
					continue;
				}

				EpsilonTransition epsilonTransition = (EpsilonTransition)transition;
				if (epsilonTransition.outermostPrecedenceReturn() != -1) {
					continue;
				}

				loopEntry.precedenceLoopbackStates.set(transition.target.stateNumber);
			}
		}
	}

	protected void verifyATN(ATN atn) {
		// verify assumptions
		for (ATNState state : atn.states) {
			if (state == null) {
				continue;
			}

			checkCondition(state.onlyHasEpsilonTransitions() || state.getNumberOfTransitions() <= 1);

			if (state instanceof PlusBlockStartState) {
				checkCondition(((PlusBlockStartState)state).loopBackState != null);
			}

			if (state instanceof StarLoopEntryState) {
				StarLoopEntryState starLoopEntryState = (StarLoopEntryState)state;
				checkCondition(starLoopEntryState.loopBackState != null);
				checkCondition(starLoopEntryState.getNumberOfTransitions() == 2);

				if (starLoopEntryState.transition(0).target instanceof StarBlockStartState) {
					checkCondition(starLoopEntryState.transition(1).target instanceof LoopEndState);
					checkCondition(!starLoopEntryState.nonGreedy);
				}
				else if (starLoopEntryState.transition(0).target instanceof LoopEndState) {
					checkCondition(starLoopEntryState.transition(1).target instanceof StarBlockStartState);
					checkCondition(starLoopEntryState.nonGreedy);
				}
				else {
					throw new IllegalStateException();
				}
			}

			if (state instanceof StarLoopbackState) {
				checkCondition(state.getNumberOfTransitions() == 1);
				checkCondition(state.transition(0).target instanceof StarLoopEntryState);
			}

			if (state instanceof LoopEndState) {
				checkCondition(((LoopEndState)state).loopBackState != null);
			}

			if (state instanceof RuleStartState) {
				checkCondition(((RuleStartState)state).stopState != null);
			}

			if (state instanceof BlockStartState) {
				checkCondition(((BlockStartState)state).endState != null);
			}

			if (state instanceof BlockEndState) {
				checkCondition(((BlockEndState)state).startState != null);
			}

			if (state instanceof DecisionState) {
				DecisionState decisionState = (DecisionState)state;
				checkCondition(decisionState.getNumberOfTransitions() <= 1 || decisionState.decision >= 0);
			}
			else {
				checkCondition(state.getNumberOfTransitions() <= 1 || state instanceof RuleStopState);
			}
		}
	}

	protected void checkCondition(boolean condition) {
		checkCondition(condition, null);
	}

	protected void checkCondition(boolean condition, String message) {
		if (!condition) {
			throw new IllegalStateException(message);
		}
	}

	private static void replaceOptimizedTransitions(ATNState state, List<Transition> optimizedTransitions) {
		if (state.isOptimized()) {
			while (state.getNumberOfOptimizedTransitions() > 0) {
				state.removeOptimizedTransition(state.getNumberOfOptimizedTransitions() - 1);
			}
		}
		for (int i = 0, n = optimizedTransitions.size(); i < n; i++) {
			state.addOptimizedTransition(optimizedTransitions.get(i));
		}
	}

	private static int inlineSetRules(ATN atn) {
		int inlinedCalls = 0;
		final int maxSteps = atn.states.size();

		Transition[] ruleToInlineTransition = new Transition[atn.ruleToStartState.length];
		for (int i = 0; i < atn.ruleToStartState.length; i++) {
			RuleStartState startState = atn.ruleToStartState[i];
			ATNState middleState = startState;
			int steps = 0;
			while (middleState != null
				&& middleState.onlyHasEpsilonTransitions()
				&& middleState.getNumberOfOptimizedTransitions() == 1
				&& middleState.getOptimizedTransition(0).getSerializationType() == Transition.EPSILON
				&& ++steps <= maxSteps)
			{
				middleState = middleState.getOptimizedTransition(0).target;
			}

			if (middleState == null || steps > maxSteps || middleState.getNumberOfOptimizedTransitions() != 1) {
				continue;
			}

			Transition matchTransition = middleState.getOptimizedTransition(0);
			ATNState matchTarget = matchTransition.target;
			if (matchTransition.isEpsilon()
				|| !matchTarget.onlyHasEpsilonTransitions()
				|| matchTarget.getNumberOfOptimizedTransitions() != 1
				|| !(matchTarget.getOptimizedTransition(0).target instanceof RuleStopState))
			{
				continue;
			}

			switch (matchTransition.getSerializationType()) {
			case Transition.ATOM:
			case Transition.RANGE:
			case Transition.SET:
				ruleToInlineTransition[i] = matchTransition;
				break;

			case Transition.NOT_SET:
			case Transition.WILDCARD:
				// not implemented yet
				continue;

			default:
				continue;
			}
		}

		for (int stateNumber = 0; stateNumber < atn.states.size(); stateNumber++) {
			ATNState state = atn.states.get(stateNumber);
			if (state == null || state.ruleIndex < 0) {
				continue;
			}

			List<Transition> optimizedTransitions = null;
			for (int i = 0; i < state.getNumberOfOptimizedTransitions(); i++) {
				Transition transition = state.getOptimizedTransition(i);
				if (!(transition instanceof RuleTransition)) {
					if (optimizedTransitions != null) {
						optimizedTransitions.add(transition);
					}

					continue;
				}

				RuleTransition ruleTransition = (RuleTransition)transition;
				Transition effective = ruleToInlineTransition[ruleTransition.target.ruleIndex];
				if (effective == null) {
					if (optimizedTransitions != null) {
						optimizedTransitions.add(transition);
					}

					continue;
				}

				if (optimizedTransitions == null) {
					optimizedTransitions = new ArrayList<>();
					for (int j = 0; j < i; j++) {
						optimizedTransitions.add(state.getOptimizedTransition(j));
					}
				}

				inlinedCalls++;
				ATNState target = ruleTransition.followState;
				ATNState intermediateState = new BasicState();
				intermediateState.setRuleIndex(target.ruleIndex);
				atn.addState(intermediateState);
				optimizedTransitions.add(new EpsilonTransition(intermediateState));

				switch (effective.getSerializationType()) {
				case Transition.ATOM:
					intermediateState.addTransition(new AtomTransition(target, ((AtomTransition)effective).label));
					break;

				case Transition.RANGE:
					intermediateState.addTransition(new RangeTransition(target, ((RangeTransition)effective).from, ((RangeTransition)effective).to));
					break;

				case Transition.SET:
					intermediateState.addTransition(new SetTransition(target, effective.label()));
					break;

				default:
					throw new UnsupportedOperationException();
				}
			}

			if (optimizedTransitions != null) {
				replaceOptimizedTransitions(state, optimizedTransitions);
			}
		}

		if (ParserATNSimulator.debug) {
			System.out.println("ATN runtime optimizer removed " + inlinedCalls + " rule invocations by inlining sets.");
		}

		return inlinedCalls;
	}

	private static int combineChainedEpsilons(ATN atn) {
		int removedEdges = 0;
		BitSet seenTargets = null;

		nextState:
		for (ATNState state : atn.states) {
			if (state == null || !state.onlyHasEpsilonTransitions() || state instanceof RuleStopState) {
				continue;
			}
			final int origCount = state.getNumberOfOptimizedTransitions();

			List<Transition> optimizedTransitions = null;
			nextTransition:
			for (int i = 0; i < origCount; i++) {
				Transition transition = state.getOptimizedTransition(i);
				ATNState intermediate = transition.target;
				if (transition.getSerializationType() != Transition.EPSILON
					|| ((EpsilonTransition)transition).outermostPrecedenceReturn() != -1
					|| intermediate == state
					|| intermediate.getStateType() != ATNState.BASIC
					|| !intermediate.onlyHasEpsilonTransitions())
				{
					if (optimizedTransitions != null) {
						addDeduplicatedTransition(optimizedTransitions, transition, seenTargets);
					}

					continue nextTransition;
				}

				final int interCount = intermediate.getNumberOfOptimizedTransitions();
				for (int j = 0; j < interCount; j++) {
					Transition nextTrans = intermediate.getOptimizedTransition(j);
					if (nextTrans.getSerializationType() != Transition.EPSILON
						|| ((EpsilonTransition)nextTrans).outermostPrecedenceReturn() != -1
						|| nextTrans.target == intermediate
						|| nextTrans.target == state)
					{
						if (optimizedTransitions != null) {
							addDeduplicatedTransition(optimizedTransitions, transition, seenTargets);
						}

						continue nextTransition;
					}
				}

				int projected = (optimizedTransitions != null ? optimizedTransitions.size() : i)
					+ interCount + (origCount - i - 1);
				if (projected > MAX_COMBINED_EPSILON_TRANSITIONS) {
					throw new IllegalStateException(
						"Chained epsilon fan-out at ATN state " + state.stateNumber
							+ " exceeds limit of " + MAX_COMBINED_EPSILON_TRANSITIONS + " transitions.");
				}

				removedEdges++;
				if (optimizedTransitions == null) {
					optimizedTransitions = new ArrayList<>();
					if (seenTargets == null) {
						seenTargets = new BitSet(atn.states.size());
					}
					else {
						seenTargets.clear();
					}
					if (state.stateNumber >= 0) {
						seenTargets.set(state.stateNumber);
					}
					for (int j = 0; j < i; j++) {
						addDeduplicatedTransition(optimizedTransitions, state.getOptimizedTransition(j), seenTargets);
					}
				}

				for (int j = 0; j < interCount; j++) {
					ATNState target = intermediate.getOptimizedTransition(j).target;
					if (target == state) {
						continue;
					}
					int tsn = target.stateNumber;
					if (tsn >= 0) {
						if (seenTargets.get(tsn)) {
							continue;
						}
						seenTargets.set(tsn);
					}
					optimizedTransitions.add(new EpsilonTransition(target));
				}
			}

			if (optimizedTransitions != null) {
				replaceOptimizedTransitions(state, optimizedTransitions);
			}
		}

		if (ParserATNSimulator.debug) {
			System.out.println("ATN runtime optimizer removed " + removedEdges + " transitions by combining chained epsilon transitions.");
		}

		return removedEdges;
	}

	private static void addDeduplicatedTransition(List<Transition> dest, Transition transition, BitSet seenTargets) {
		if (transition.getSerializationType() == Transition.EPSILON
			&& ((EpsilonTransition) transition).outermostPrecedenceReturn() == -1
			&& transition.target != null
			&& transition.target.stateNumber >= 0) {
			int tsn = transition.target.stateNumber;
			if (seenTargets.get(tsn)) {
				return;
			}
			seenTargets.set(tsn);
		}
		dest.add(transition);
	}

	private static int optimizeSets(ATN atn, boolean preserveOrder) {
		if (preserveOrder) {
			// this optimization currently doesn't preserve edge order.
			return 0;
		}

		int removedPaths = 0;
		List<DecisionState> decisions = atn.decisionToState;
		for (DecisionState decision : decisions) {
			IntervalSet setTransitions = new IntervalSet();
			for (int i = 0; i < decision.getNumberOfOptimizedTransitions(); i++) {
				Transition epsTransition = decision.getOptimizedTransition(i);
				if (!(epsTransition instanceof EpsilonTransition)) {
					continue;
				}

				if (epsTransition.target.getNumberOfOptimizedTransitions() != 1) {
					continue;
				}

				Transition transition = epsTransition.target.getOptimizedTransition(0);
				if (!(transition.target instanceof BlockEndState)) {
					continue;
				}

				if (transition instanceof NotSetTransition) {
					// TODO: not yet implemented
					continue;
				}

				if (transition instanceof AtomTransition
					|| transition instanceof RangeTransition
					|| transition instanceof SetTransition)
				{
					setTransitions.add(i);
				}
			}

			if (setTransitions.size() <= 1) {
				continue;
			}

			List<Transition> optimizedTransitions = new ArrayList<>();
			for (int i = 0; i < decision.getNumberOfOptimizedTransitions(); i++) {
				if (!setTransitions.contains(i)) {
					optimizedTransitions.add(decision.getOptimizedTransition(i));
				}
			}

			ATNState blockEndState = decision.getOptimizedTransition(setTransitions.getMinElement()).target.getOptimizedTransition(0).target;
			IntervalSet matchSet = new IntervalSet();
			for (int i = 0; i < setTransitions.getIntervals().size(); i++) {
				Interval interval = setTransitions.getIntervals().get(i);
				for (int j = interval.a; j <= interval.b; j++) {
					Transition matchTransition = decision.getOptimizedTransition(j).target.getOptimizedTransition(0);
					if (matchTransition instanceof NotSetTransition) {
						throw new UnsupportedOperationException("Not yet implemented.");
					} else {
						matchSet.addAll(matchTransition.label());
					}
				}
			}

			Transition newTransition;
			if (matchSet.getIntervals().size() == 1) {
				if (matchSet.size() == 1) {
					newTransition = new AtomTransition(blockEndState, matchSet.getMinElement());
				} else {
					Interval matchInterval = matchSet.getIntervals().get(0);
					newTransition = new RangeTransition(blockEndState, matchInterval.a, matchInterval.b);
				}
			} else {
				matchSet.setReadonly(true);
				newTransition = new SetTransition(blockEndState, matchSet);
			}

			ATNState setOptimizedState = new BasicState();
			setOptimizedState.setRuleIndex(decision.ruleIndex);
			atn.addState(setOptimizedState);

			setOptimizedState.addTransition(newTransition);
			optimizedTransitions.add(new EpsilonTransition(setOptimizedState));

			removedPaths += decision.getNumberOfOptimizedTransitions() - optimizedTransitions.size();
			replaceOptimizedTransitions(decision, optimizedTransitions);
		}

		if (ParserATNSimulator.debug) {
			System.out.println("ATN runtime optimizer removed " + removedPaths + " paths by collapsing sets.");
		}

		return removedPaths;
	}

	private static void identifyTailCalls(ATN atn) {
		BitSet reachable = new BitSet(atn.states.size());
		Deque<ATNState> worklist = new ArrayDeque<>();
		for (ATNState state : atn.states) {
			if (state == null) {
				continue;
			}
			for (Transition transition : state.transitions) {
				if (!(transition instanceof RuleTransition)) {
					continue;
				}

				RuleTransition ruleTransition = (RuleTransition)transition;
				ruleTransition.tailCall = testTailCall(ruleTransition, false, reachable, worklist);
				ruleTransition.optimizedTailCall = testTailCall(ruleTransition, true, reachable, worklist);
			}

			if (!state.isOptimized()) {
				continue;
			}

			for (Transition transition : state.optimizedTransitions) {
				if (!(transition instanceof RuleTransition)) {
					continue;
				}

				RuleTransition ruleTransition = (RuleTransition)transition;
				ruleTransition.tailCall = testTailCall(ruleTransition, false, reachable, worklist);
				ruleTransition.optimizedTailCall = testTailCall(ruleTransition, true, reachable, worklist);
			}
		}
	}

	private static boolean testTailCall(RuleTransition transition, boolean optimizedPath,
										BitSet reachable, Deque<ATNState> worklist)
	{
		if (!optimizedPath && transition.tailCall) {
			return true;
		}
		if (optimizedPath && transition.optimizedTailCall) {
			return true;
		}

		reachable.clear();
		worklist.clear();
		worklist.add(transition.followState);
		while (!worklist.isEmpty()) {
			ATNState state = worklist.pop();
			if (reachable.get(state.stateNumber)) {
				continue;
			}
			// Without this mark, an epsilon cycle in the follow state
			// walks the same edge forever.
			reachable.set(state.stateNumber);

			if (state instanceof RuleStopState) {
				continue;
			}

			if (!state.onlyHasEpsilonTransitions()) {
				return false;
			}

			List<Transition> transitions = optimizedPath ? state.optimizedTransitions : state.transitions;
			for (Transition t : transitions) {
				if (t.getSerializationType() != Transition.EPSILON) {
					return false;
				}

				worklist.add(t.target);
			}
		}

		return true;
	}

	protected static int toInt(char c) {
		return c;
	}

	protected static int toInt32(char[] data, int offset) {
		return (int)data[offset] | ((int)data[offset + 1] << 16);
	}

	protected static long toLong(char[] data, int offset) {
		long lowOrder = toInt32(data, offset) & 0x00000000FFFFFFFFL;
		return lowOrder | ((long)toInt32(data, offset + 2) << 32);
	}

	protected static UUID toUUID(char[] data, int offset) {
		long leastSigBits = toLong(data, offset);
		long mostSigBits = toLong(data, offset + 4);
		return new UUID(mostSigBits, leastSigBits);
	}

	@NotNull
	protected Transition edgeFactory(@NotNull ATN atn,
										 int type, int src, int trg,
										 int arg1, int arg2, int arg3,
										 List<IntervalSet> sets)
	{
		ATNState target = requireState(atn, trg);
		switch (type) {
			case Transition.EPSILON : return new EpsilonTransition(target);
			case Transition.RANGE :
				if (arg3 != 0) {
					return new RangeTransition(target, Token.EOF, arg2);
				}
				else {
					return new RangeTransition(target, arg1, arg2);
				}
			case Transition.RULE :
				RuleTransition rt = new RuleTransition(requireStateOfType(atn, arg1, RuleStartState.class), arg2, arg3, target);
				return rt;
			case Transition.PREDICATE :
				PredicateTransition pt = new PredicateTransition(target, arg1, arg2, arg3 != 0);
				return pt;
			case Transition.PRECEDENCE:
				return new PrecedencePredicateTransition(target, arg1);
			case Transition.ATOM :
				if (arg3 != 0) {
					return new AtomTransition(target, Token.EOF);
				}
				else {
					return new AtomTransition(target, arg1);
				}
			case Transition.ACTION :
				ActionTransition a = new ActionTransition(target, arg1, arg2, arg3 != 0);
				return a;
			case Transition.SET :
				if (arg1 < 0 || arg1 >= sets.size()) {
					throw new IllegalArgumentException("Invalid ATN set index: " + arg1);
				}
				return new SetTransition(target, sets.get(arg1));
			case Transition.NOT_SET :
				if (arg1 < 0 || arg1 >= sets.size()) {
					throw new IllegalArgumentException("Invalid ATN set index: " + arg1);
				}
				return new NotSetTransition(target, sets.get(arg1));
			case Transition.WILDCARD : return new WildcardTransition(target);
		}

		throw new IllegalArgumentException("The specified transition type is not valid.");
	}

	protected ATNState stateFactory(int type, int ruleIndex) {
		ATNState s;
		switch (type) {
			case ATNState.INVALID_TYPE: return null;
			case ATNState.BASIC : s = new BasicState(); break;
			case ATNState.RULE_START : s = new RuleStartState(); break;
			case ATNState.BLOCK_START : s = new BasicBlockStartState(); break;
			case ATNState.PLUS_BLOCK_START : s = new PlusBlockStartState(); break;
			case ATNState.STAR_BLOCK_START : s = new StarBlockStartState(); break;
			case ATNState.TOKEN_START : s = new TokensStartState(); break;
			case ATNState.RULE_STOP : s = new RuleStopState(); break;
			case ATNState.BLOCK_END : s = new BlockEndState(); break;
			case ATNState.STAR_LOOP_BACK : s = new StarLoopbackState(); break;
			case ATNState.STAR_LOOP_ENTRY : s = new StarLoopEntryState(); break;
			case ATNState.PLUS_LOOP_BACK : s = new PlusLoopbackState(); break;
			case ATNState.LOOP_END : s = new LoopEndState(); break;
			default :
				String message = String.format(Locale.getDefault(), "The specified state type %d is not valid.", type);
				throw new IllegalArgumentException(message);
		}

		s.ruleIndex = ruleIndex;
		return s;
	}

	protected LexerAction lexerActionFactory(LexerActionType type, int data1, int data2) {
		switch (type) {
		case CHANNEL:
			return new LexerChannelAction(data1);

		case CUSTOM:
			return new LexerCustomAction(data1, data2);

		case MODE:
			return new LexerModeAction(data1);

		case MORE:
			return LexerMoreAction.INSTANCE;

		case POP_MODE:
			return LexerPopModeAction.INSTANCE;

		case PUSH_MODE:
			return new LexerPushModeAction(data1);

		case SKIP:
			return LexerSkipAction.INSTANCE;

		case TYPE:
			return new LexerTypeAction(data1);

		default:
			String message = String.format(Locale.getDefault(), "The specified lexer action type %d is not valid.", type);
			throw new IllegalArgumentException(message);
		}
	}
}
