/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;

import java.io.InvalidClassException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Deserializes a serialized ATN into states, transitions, decisions, and lexer actions.
 *
 * @author Sam Harwell
 */
public class ATNDeserializer {
	static final int MAX_ARRAY_SIZE = Integer.MAX_VALUE - 8;

	/**
	 * Serialized ATN format version. This value stays 3; later format changes use {@link #SERIALIZED_UUID}.
	 */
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
	 * This UUID indicates an extension of {@link #BASE_SERIALIZED_UUID}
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
	 * This UUID indicates the serialized ATN payload starting at index 9 uses
	 * canonical zero-NUL 31-bit Scheme B-31 varint32 encoding covering
	 * {@code [-1 .. Integer.MAX_VALUE]} with a single unified {@link IntervalSet}
	 * section.
	 */
	static final UUID ADDED_VARINT32_ENCODING;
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
		// E4178468-DF95-44D0-AD87-F22A5D5FB6D3
		BASE_SERIALIZED_UUID = new UUID(0xE4178468DF9544D0L, 0xAD87F22A5D5FB6D3L);
		// AB35191A-1603-487E-B75A-479B831EAF6D
		ADDED_LEXER_ACTIONS = new UUID(0xAB35191A1603487EL, 0xB75A479B831EAF6DL);
		// C23FEA89-0605-4f51-AFB8-058BCAB8C91B
		ADDED_UNICODE_SMP = new UUID(0xC23FEA8906054F51L, 0xAFB8058BCAB8C91BL);
		// E1B74A2C-9D38-4F61-8A54-7C2E91D03B65
		ADDED_VARINT32_ENCODING = new UUID(0xE1B74A2C9D384F61L, 0x8A547C2E91D03B65L);

		SUPPORTED_UUIDS = new ArrayList<>(4);
		SUPPORTED_UUIDS.add(BASE_SERIALIZED_UUID);
		SUPPORTED_UUIDS.add(ADDED_LEXER_ACTIONS);
		SUPPORTED_UUIDS.add(ADDED_UNICODE_SMP);
		SUPPORTED_UUIDS.add(ADDED_VARINT32_ENCODING);

		SERIALIZED_UUID = ADDED_UNICODE_SMP;
	}

	static boolean isVarint32Uuid(UUID uuid) {
		int idx = SUPPORTED_UUIDS.indexOf(uuid);
		return idx >= 0 && idx >= SUPPORTED_UUIDS.indexOf(ADDED_VARINT32_ENCODING);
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

	/**
	 * Deserializes with {@link ATNDeserializationOptions#getDefaultOptions()}.
	 */
	public ATNDeserializer() {
		this(ATNDeserializationOptions.getDefaultOptions());
	}

	/**
	 * Deserializes with {@code deserializationOptions}, or the default options when the argument is {@code null}.
	 *
	 * @param deserializationOptions options controlling verification and optimization, or {@code null}
	 */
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
	public ATN deserialize(@NotNull char[] data) {
		return deserializeMutating(data.clone());
	}

	/**
	 * Deserializes an ATN from an upstream ATN Serialization Version 4
	 * {@code int[]} payload.
	 *
	 * <p>Trailing elements after the final serialized section are ignored so
	 * untrimmed arrays produced by {@link #decodeIntsEncodedAs16BitWords(char[])}
	 * can be passed directly without copying. All protected customization hooks
	 * ({@link #stateFactory}, {@link #edgeFactory}, {@link #lexerActionFactory},
	 * {@link #markPrecedenceDecisions}, {@link #verifyATN}, and
	 * {@link #checkCondition}) are honored identically to ATN v3.</p>
	 *
	 * @param data serialized ATN v4 integers beginning with version {@code 4}
	 * @return the reconstructed ATN
	 * @throws NullPointerException if {@code data} is {@code null}
	 * @throws UnsupportedOperationException if {@code data[0]} is not {@code 4}
	 * @throws IllegalArgumentException if {@code data} is empty, truncated, or malformed
	 * @since 4.13.2.25
	 */
	@NotNull
	public ATN deserialize(@NotNull int[] data) {
		Objects.requireNonNull(data, "data");
		return ATNv4Deserializer.deserialize(this, data);
	}

	/**
	 * Decodes a 16-bit word-packed ATN v4 character sequence into an untrimmed
	 * {@code int[]} array suitable for {@link #deserialize(int[])}.
	 *
	 * @param data16 16-bit word-encoded ATN v4 characters
	 * @return decoded integers (untrimmed to {@code data16.length})
	 * @throws NullPointerException if {@code data16} is {@code null}
	 * @throws IllegalArgumentException if a 2-word encoded integer is truncated
	 * @since 4.13.2.25
	 */
	@NotNull
	public static int[] decodeIntsEncodedAs16BitWords(@NotNull char[] data16) {
		return decodeIntsEncodedAs16BitWords(data16, false);
	}

	/**
	 * Decodes a 16-bit word-packed ATN v4 character sequence into an {@code int[]}
	 * array, optionally trimming trailing unused slots.
	 *
	 * @param data16 16-bit word-encoded ATN v4 characters
	 * @param trimToSize {@code true} to return an array sized exactly to the
	 *        number of decoded integers; {@code false} to avoid copying
	 * @return decoded integers
	 * @throws NullPointerException if {@code data16} is {@code null}
	 * @throws IllegalArgumentException if a 2-word encoded integer is truncated
	 * @since 4.13.2.25
	 */
	@NotNull
	public static int[] decodeIntsEncodedAs16BitWords(@NotNull char[] data16, boolean trimToSize) {
		Objects.requireNonNull(data16, "data16");
		return ATNv4Deserializer.decodeIntsEncodedAs16BitWords(data16, trimToSize);
	}

	/**
	 * Packs ATN v4 integers from {@code -1} through {@code 0x7FFFFFFE} into 16-bit
	 * unsigned words matching upstream ANTLR 4's UTF-16 string-literal encoding.
	 *
	 * @param data ATN v4 integer sequence to encode
	 * @return encoded 16-bit words from {@code 0x0000} through {@code 0xFFFF}
	 * @throws NullPointerException if {@code data} is {@code null}
	 * @throws UnsupportedOperationException if any element is {@code < -1} or {@code >= Integer.MAX_VALUE}
	 * @since 4.13.2.25
	 */
	@NotNull
	public static IntegerList encodeIntsWith16BitWords(@NotNull IntegerList data) {
		Objects.requireNonNull(data, "data");
		return ATNv4Deserializer.encodeIntsWith16BitWords(data);
	}

	/**
	 * Internal deserialize that mutates {@code data} in place (decoding shift).
	 * Callers must pass a buffer they exclusively own.
	 */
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
		int version = toInt(data[0]);
		if (version != SERIALIZED_VERSION) {
			String reason = String.format(Locale.ROOT, "Could not deserialize ATN with version %d (expected %d).", version, SERIALIZED_VERSION);
			throw new UnsupportedOperationException(new InvalidClassException(ATN.class.getName(), reason));
		}
		if (data.length < 12) {
			throw new IllegalArgumentException("Serialized ATN data is truncated (length " + data.length + ").");
		}
		for (int i = 1; i < 9; i++) {
			data[i] = (char) (data[i] - 2);
		}
		UUID uuid = toUUID(data, 1);
		if (!SUPPORTED_UUIDS.contains(uuid)) {
			String reason = String.format(Locale.ROOT, "Could not deserialize ATN with UUID %s (expected %s or a legacy UUID).", uuid, SERIALIZED_UUID);
			throw new UnsupportedOperationException(new InvalidClassException(ATN.class.getName(), reason));
		}
		if (isFeatureSupported(ADDED_VARINT32_ENCODING, uuid)) {
			return ATNVarint32Deserializer.deserialize(this, data);
		}
		for (int i = 9; i < data.length; i++) {
			data[i] = (char) (data[i] - 2);
		}

		int p = 9;
		boolean supportsLexerActions = isFeatureSupported(ADDED_LEXER_ACTIONS, uuid);

		ATNType grammarType = resolveGrammarType(toInt(data[p++]));
		int maxTokenType = toInt(data[p++]);
		ATN atn = new ATN(grammarType, maxTokenType);

		//
		// STATES
		//
		List<Tuple2<LoopEndState, Integer>> loopBackStateNumbers = new ArrayList<>();
		List<Tuple2<BlockStartState, Integer>> endStateNumbers = new ArrayList<>();
		requireRemaining(data, p, 1);
		int nstates = toInt(data[p++]);
		requireCountRemaining(data.length, p, nstates, 1, "states");
		if (atn.states instanceof ArrayList) {
			((ArrayList<ATNState>) atn.states).ensureCapacity(nstates);
		}
		for (int i = 0; i < nstates; i++) {
			requireRemaining(data, p, 1);
			int stype = toInt(data[p++]);
			// ignore bad type of states
			if (stype == ATNState.INVALID_TYPE) {
				atn.addState(null);
				continue;
			}

			requireRemaining(data, p, 1);
			int ruleIndex = toInt(data[p++]);
			if (ruleIndex == Character.MAX_VALUE) {
				ruleIndex = -1;
			}

			ATNState s = stateFactory(stype, ruleIndex);
			if (stype == ATNState.LOOP_END) { // special case
				requireRemaining(data, p, 1);
				int loopBackStateNumber = toInt(data[p++]);
				loopBackStateNumbers.add(Tuple.create((LoopEndState) s, loopBackStateNumber));
			}
			else if (s instanceof BlockStartState) {
				requireRemaining(data, p, 1);
				int endStateNumber = toInt(data[p++]);
				endStateNumbers.add(Tuple.create((BlockStartState) s, endStateNumber));
			}
			atn.addState(s);
		}

		// delay the assignment of loop back and end states until we know all the state instances have been initialized
		ATNDeserializationOptimizer.resolveDeferredStateLinks(atn, loopBackStateNumbers, endStateNumbers);

		requireRemaining(data, p, 1);
		int numNonGreedyStates = toInt(data[p++]);
		requireCountRemaining(data.length, p, numNonGreedyStates, 1, "non-greedy states");
		for (int i = 0; i < numNonGreedyStates; i++) {
			int stateNumber = toInt(data[p++]);
			requireStateOfType(atn, stateNumber, DecisionState.class).nonGreedy = true;
		}

		requireRemaining(data, p, 1);
		int numSllDecisions = toInt(data[p++]);
		requireCountRemaining(data.length, p, numSllDecisions, 1, "SLL decisions");
		for (int i = 0; i < numSllDecisions; i++) {
			int stateNumber = toInt(data[p++]);
			requireStateOfType(atn, stateNumber, DecisionState.class).sll = true;
		}

		requireRemaining(data, p, 1);
		int numPrecedenceStates = toInt(data[p++]);
		requireCountRemaining(data.length, p, numPrecedenceStates, 1, "precedence states");
		for (int i = 0; i < numPrecedenceStates; i++) {
			int stateNumber = toInt(data[p++]);
			requireStateOfType(atn, stateNumber, RuleStartState.class).isPrecedenceRule = true;
		}

		//
		// RULES
		//
		requireRemaining(data, p, 1);
		int nrules = toInt(data[p++]);
		int minUnitsPerRule = atn.grammarType == ATNType.LEXER ? (supportsLexerActions ? 3 : 4) : 2;
		requireCountRemaining(data.length, p, nrules, minUnitsPerRule, "rules");
		if (atn.grammarType == ATNType.LEXER) {
			atn.ruleToTokenType = new int[nrules];
		}

		atn.ruleToStartState = new RuleStartState[nrules];
		for (int i = 0; i < nrules; i++) {
			int s = toInt(data[p++]);
			RuleStartState startState = requireStateOfType(atn, s, RuleStartState.class);
			startState.leftFactored = toInt(data[p++]) != 0;
			atn.ruleToStartState[i] = startState;
			if (atn.grammarType == ATNType.LEXER) {
				int tokenType = toInt(data[p++]);
				if (tokenType == 0xFFFF) {
					tokenType = Token.EOF;
				}
				atn.ruleToTokenType[i] = tokenType;
				if (!supportsLexerActions) {
					// unused legacy metadata prior to ADDED_LEXER_ACTIONS
					p++;
				}
			}
		}

		ATNDeserializationOptimizer.wireRuleStopStates(atn);

		//
		// MODES
		//
		requireRemaining(data, p, 1);
		int nmodes = toInt(data[p++]);
		requireCountRemaining(data.length, p, nmodes, 1, "modes");
		for (int i = 0; i < nmodes; i++) {
			int s = toInt(data[p++]);
			TokensStartState modeStart = requireStateOfType(atn, s, TokensStartState.class);
			modeStart.modeIndex = (short) (i < Short.MAX_VALUE ? i : -1);
			atn.modeToStartState.add(modeStart);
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
		requireCountRemaining(data.length, p, nedges, 6, "edges");
		for (int i = 0; i < nedges; i++) {
			int src = toInt(data[p]);
			int trg = toInt(data[p + 1]);
			int ttype = toInt(data[p + 2]);
			int arg1 = toInt(data[p + 3]);
			int arg2 = toInt(data[p + 4]);
			int arg3 = toInt(data[p + 5]);
			if (ttype == Transition.ACTION && arg2 == 0xFFFF) {
				arg2 = -1;
			}
			Transition trans = edgeFactory(atn, ttype, src, trg, arg1, arg2, arg3, sets);
			ATNState srcState = requireState(atn, src);
			srcState.addTransition(trans);
			p += 6;
		}

		ATNDeserializationOptimizer.wirePostEdgeGraph(atn);

		//
		// DECISIONS
		//
		requireRemaining(data, p, 1);
		int ndecisions = toInt(data[p++]);
		requireCountRemaining(data.length, p, ndecisions, 1, "decisions");
		for (int i = 0; i < ndecisions; i++) {
			int s = toInt(data[p++]);
			ATNDeserializationOptimizer.registerDecisionState(atn, s, i);
		}

		//
		// LEXER ACTIONS
		//
		if (atn.grammarType == ATNType.LEXER) {
			if (supportsLexerActions) {
				requireRemaining(data, p, 1);
				int nlexerActions = toInt(data[p++]);
				requireCountRemaining(data.length, p, nlexerActions, 3, "lexer actions");
				atn.lexerActions = new LexerAction[nlexerActions];
				for (int i = 0; i < atn.lexerActions.length; i++) {
					LexerActionType actionType = resolveLexerActionType(toInt(data[p++]));
					int data1 = toInt(data[p++]);
					if (data1 == 0xFFFF) {
						data1 = -1;
					}
					int data2 = toInt(data[p++]);
					if (data2 == 0xFFFF) {
						data2 = -1;
					}
					atn.lexerActions[i] = lexerActionFactory(actionType, data1, data2);
				}
			}
			else {
				ATNDeserializationColdSupport.resolveLegacyLexerActions(atn);
			}
		}

		return finalizeDeserializedATN(atn);
	}

	ATN finalizeDeserializedATN(@NotNull ATN atn) {
		markPrecedenceDecisions(atn);

		int ndecisions = atn.decisionToState.size();
		atn.decisionToDFA = new DFA[ndecisions];
		for (int i = 0; i < ndecisions; i++) {
			atn.decisionToDFA[i] = new DFA(atn.decisionToState.get(i), i);
		}
		atn.ensureLl1Dense(ndecisions);

		if (deserializationOptions.isVerifyATN()) {
			verifyATN(atn);
		}

		if (deserializationOptions.isGenerateRuleBypassTransitions() && atn.grammarType == ATNType.PARSER) {
			ATNDeserializationOptimizer.generateRuleBypassTransitions(atn);
			if (deserializationOptions.isVerifyATN()) {
				// reverify after modification
				verifyATN(atn);
			}
			atn.ensureLl1Dense(atn.decisionToState.size());
		}

		if (deserializationOptions.isOptimize()) {
			ATNDeserializationOptimizer.optimize(atn);
			if (deserializationOptions.isVerifyATN()) {
				// reverify after modification
				verifyATN(atn);
			}
		}

		ATNDeserializationOptimizer.identifyTailCalls(atn);
		ATNDeserializationOptimizer.freezeAndFinalize(atn);

		return atn;
	}

	static ATNType resolveGrammarType(int ordinal) {
		if (ordinal < 0 || ordinal >= ATN_TYPES.length) {
			throw new IllegalArgumentException("Invalid ATN grammar type ordinal: " + ordinal);
		}
		return ATN_TYPES[ordinal];
	}

	static LexerActionType resolveLexerActionType(int ordinal) {
		if (ordinal < 0 || ordinal >= LEXER_ACTION_TYPES.length) {
			throw new IllegalArgumentException("Invalid LexerActionType ordinal: " + ordinal);
		}
		return LEXER_ACTION_TYPES[ordinal];
	}

	static void requireCountRemaining(int dataLen, int p, int count, int minUnitsPerItem, String section) {
		if (count < 0 || p < 0 || p > dataLen || (long) count * (long) minUnitsPerItem > (long) (dataLen - p)) {
			throw new IllegalArgumentException("Serialized ATN " + section + " count " + count
				+ " exceeds remaining input at offset " + p + ".");
		}
	}

	private static void requireRemaining(char[] data, int p, int count) {
		if (count < 0 || p < 0 || p > data.length - count) {
			throw new IllegalArgumentException("Serialized ATN data is truncated at offset " + p + ".");
		}
	}

	@Nullable
	static ATNState requireStateAllowNull(ATN atn, int stateNumber) {
		if (stateNumber < 0 || stateNumber >= atn.states.size()) {
			throw new IllegalArgumentException("Invalid ATN state number: " + stateNumber);
		}
		return atn.states.get(stateNumber);
	}

	@NotNull
	static ATNState requireState(ATN atn, int stateNumber) {
		ATNState state = requireStateAllowNull(atn, stateNumber);
		if (state == null) {
			throw new IllegalArgumentException("Referenced ATN state is null: " + stateNumber);
		}
		return state;
	}

	@NotNull
	static <T extends ATNState> T requireStateOfType(ATN atn, int stateNumber, Class<T> type) {
		ATNState state = requireState(atn, stateNumber);
		if (!type.isInstance(state)) {
			throw new IllegalArgumentException("ATN state " + stateNumber + " is not a " + type.getSimpleName() + ".");
		}
		return type.cast(state);
	}

	private int deserializeSets(char[] data, int p, List<IntervalSet> sets, UnicodeDeserializer unicodeDeserializer) {
		requireRemaining(data, p, 1);
		int nsets = toInt(data[p++]);
		requireCountRemaining(data.length, p, nsets, 2, "sets");
		final int elemSize = unicodeDeserializer.size();
		for (int i = 0; i < nsets; i++) {
			requireRemaining(data, p, 2);
			int nintervals = toInt(data[p++]);
			IntervalSet set = new IntervalSet();
			sets.add(set);

			boolean containsEof = toInt(data[p++]) != 0;
			if (containsEof) {
				set.add(-1);
			}

			requireCountRemaining(data.length, p, nintervals, 2 * elemSize, "set intervals");
			for (int j = 0; j < nintervals; j++) {
				int a = unicodeDeserializer.readUnicode(data, p);
				p += elemSize;
				int b = unicodeDeserializer.readUnicode(data, p);
				p += elemSize;
				if (a < Token.EOF || b < a) {
					throw new IllegalArgumentException("Invalid ATN set interval: [" + a + ".." + b + "].");
				}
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
		ATNDeserializationOptimizer.markPrecedenceDecisions(atn);
	}

	/**
	 * Checks block links, loop shape, and decision numbers in {@code atn}.
	 *
	 * @param atn ATN to check
	 * @throws IllegalStateException if a checked condition fails
	 */
	protected void verifyATN(ATN atn) {
		// verify assumptions
		boolean checkLexerActions = atn.grammarType == ATNType.LEXER && atn.lexerActions != null;
		int lexerActionCount = checkLexerActions ? atn.lexerActions.length : 0;
		for (ATNState state : atn.states) {
			if (state == null) {
				continue;
			}

			checkCondition(state.onlyHasEpsilonTransitions() || state.getNumberOfTransitions() <= 1);

			if (state instanceof PlusBlockStartState) {
				checkCondition(((PlusBlockStartState) state).loopBackState != null);
			}

			if (state instanceof StarLoopEntryState) {
				StarLoopEntryState starLoopEntryState = (StarLoopEntryState) state;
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
				checkCondition(((LoopEndState) state).loopBackState != null);
			}

			if (state instanceof RuleStartState) {
				checkCondition(((RuleStartState) state).stopState != null);
			}

			if (state instanceof BlockStartState) {
				checkCondition(((BlockStartState) state).endState != null);
			}

			if (state instanceof BlockEndState) {
				checkCondition(((BlockEndState) state).startState != null);
			}

			if (state instanceof DecisionState) {
				DecisionState decisionState = (DecisionState) state;
				checkCondition(decisionState.getNumberOfTransitions() <= 1 || decisionState.decision >= 0);
				checkCondition(decisionState.getNumberOfTransitions() <= ATNDeserializationOptimizer.MAX_DECISION_TRANSITIONS);
			}
			else {
				checkCondition(state.getNumberOfTransitions() <= 1 || state instanceof RuleStopState);
			}

			if (checkLexerActions) {
				verifyLexerActionTransitions(state, lexerActionCount);
			}
		}
	}

	private void verifyLexerActionTransitions(ATNState state, int lexerActionCount) {
		for (int i = 0, n = state.getNumberOfTransitions(); i < n; i++) {
			Transition t = state.transition(i);
			if (t instanceof ActionTransition) {
				int actionIndex = ((ActionTransition) t).actionIndex;
				checkCondition(actionIndex >= 0 && actionIndex < lexerActionCount);
			}
		}
	}

	/**
	 * Requires {@code condition}.
	 *
	 * @param condition condition that must hold
	 * @throws IllegalStateException if {@code condition} is false
	 */
	protected void checkCondition(boolean condition) {
		checkCondition(condition, null);
	}

	/**
	 * Requires {@code condition}, using {@code message} when it fails.
	 *
	 * @param condition condition that must hold
	 * @param message exception message, or {@code null}
	 * @throws IllegalStateException if {@code condition} is false
	 */
	protected void checkCondition(boolean condition, String message) {
		if (!condition) {
			throw new IllegalStateException(message);
		}
	}

	protected static int toInt(char c) {
		return c;
	}

	/**
	 * Reads a 32-bit value from two characters at {@code offset}.
	 * @param data serialized characters
	 * @param offset index of the low 16 bits; the next character is the high 16 bits
	 * @return {@code data[offset] | (data[offset + 1] << 16)}
	 */
	protected static int toInt32(char[] data, int offset) {
		return (int)data[offset] | ((int)data[offset + 1] << 16);
	}

	/**
	 * Reads a 64-bit value from four characters at {@code offset}.
	 * @param data serialized characters
	 * @param offset index of the low 32 bits
	 * @return the two {@link #toInt32} values combined into a long
	 */
	protected static long toLong(char[] data, int offset) {
		long lowOrder = toInt32(data, offset) & 0x00000000FFFFFFFFL;
		return lowOrder | ((long)toInt32(data, offset + 2) << 32);
	}

	/**
	 * Reads a UUID from two longs at {@code offset}. The first long is the least-significant bits.
	 * @param data serialized characters
	 * @param offset index of the least-significant long
	 * @return the decoded UUID
	 */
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

	/**
	 * Creates a {@link LexerAction} instance for the specified action type and
	 * serialized operands.
	 *
	 * @param type lexer action type
	 * @param data1 first serialized operand
	 * @param data2 second serialized operand
	 * @return the constructed {@link LexerAction}
	 * @throws NullPointerException if {@code type} is {@code null}
	 * @throws IllegalArgumentException if {@code type} is not recognized
	 */
	protected LexerAction lexerActionFactory(LexerActionType type, int data1, int data2) {
		Objects.requireNonNull(type, "type");
		if (type == LexerActionType.CHANNEL) {
			return new LexerChannelAction(data1);
		}
		if (type == LexerActionType.CUSTOM) {
			return new LexerCustomAction(data1, data2);
		}
		if (type == LexerActionType.MODE) {
			return new LexerModeAction(data1);
		}
		if (type == LexerActionType.MORE) {
			return LexerMoreAction.INSTANCE;
		}
		if (type == LexerActionType.POP_MODE) {
			return LexerPopModeAction.INSTANCE;
		}
		if (type == LexerActionType.PUSH_MODE) {
			return new LexerPushModeAction(data1);
		}
		if (type == LexerActionType.SKIP) {
			return LexerSkipAction.INSTANCE;
		}
		if (type == LexerActionType.TYPE) {
			return new LexerTypeAction(data1);
		}
		String message = String.format(Locale.ROOT, "The specified lexer action type %s is not valid.", type);
		throw new IllegalArgumentException(message);
	}
}
