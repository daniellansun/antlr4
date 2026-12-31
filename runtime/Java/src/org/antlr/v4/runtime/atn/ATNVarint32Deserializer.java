/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;

import java.util.ArrayList;
import java.util.List;

/**
 * Package-private cold deserializer for ATN v3 streams carrying
 * {@link ATNDeserializer#ADDED_VARINT32_ENCODING} (or later v3 feature UUIDs),
 * using the canonical zero-NUL 31-bit Scheme B-31 varint32 codec over
 * {@code -1} through {@code Integer.MAX_VALUE}. Also hosts the shared cold
 * section-decoding pipeline reused by {@link ATNv4Deserializer}.
 *
 * <p>Loaded lazily under JVMS 4.10.1.2 only when a stream carries
 * {@code ADDED_VARINT32_ENCODING} or when an ATN v4 API is invoked; legacy
 * ATN v3 grammars never load this class.</p>
 */
final class ATNVarint32Deserializer {
	static final int MAX_1_CHAR = 32_765;
	static final int MIN_2_CHAR = 32_766;
	static final int MAX_2_CHAR = 0x3FFF7FFD;
	static final int MIN_3_CHAR = 0x3FFF7FFE;

	private ATNVarint32Deserializer() {
	}

	/**
	 * Monomorphic {@code final} stream cursor decoding either Scheme B-31
	 * zero-NUL varint32 {@code char[]} payloads or upstream ATN v4
	 * {@code int[]} payloads. Eliminating virtual dispatch lets HotSpot C2
	 * unswitch the loop-invariant {@code chars != null} check across large
	 * 100k-state ATNs while keeping a single shared section-decoding pipeline.
	 */
	static final class Reader {
		final char[] chars;
		final int[] ints;
		final int length;
		int pos;

		Reader(char[] data, int startPos) {
			this.chars = data;
			this.ints = null;
			this.length = data.length;
			this.pos = startPos;
		}

		Reader(int[] data, int startPos) {
			this.chars = null;
			this.ints = data;
			this.length = data.length;
			this.pos = startPos;
		}

		int readSigned() {
			return readVarintSigned(chars);
		}

		int readSigned(String field) {
			char[] c = chars;
			return c != null ? readVarintSigned(c) : readV4Signed(field);
		}

		int readNonNegative(String field) {
			int v = readSigned(field);
			if (v < 0) {
				throw negativeValue(v, field, pos);
			}
			return v;
		}

		int readSetEndpoint(String field) {
			return chars != null ? readNonNegative(field) : readV4Int(field);
		}

		int readSetEofFlag() {
			return chars != null ? readNonNegative("containsEof") : readV4Int("containsEof");
		}

		private int readVarintSigned(char[] c) {
			int p = pos;
			if (p < length) {
				int w0 = c[p];
				pos = p + 1;
				if (w0 > 0 && w0 <= 0x7FFF) {
					return w0 - 2;
				}
				return readVarintSignedSlow(c, w0);
			}
			throw truncated("Serialized ATN varint32 data", p);
		}

		private int readVarintSignedSlow(char[] c, int w0) {
			if (w0 == 0) {
				throw new IllegalArgumentException(
					"Invalid NUL code unit in varint32 ATN at offset " + (pos - 1) + ".");
			}
			if (w0 <= 0xFFFD) {
				if (pos >= length) {
					throw truncated("2-char varint32", pos - 1);
				}
				int lo = c[pos++] - 1;
				if ((lo & ~0x7FFF) != 0) {
					throw new IllegalArgumentException(
						"Invalid varint32 continuation code unit at offset " + (pos - 1) + ".");
				}
				return (((w0 & 0x7FFF) << 15) | lo) + MIN_2_CHAR;
			}
			if (pos > length - 2) {
				throw truncated("3-char varint32", pos - 1);
			}
			int mid = c[pos++] - 1;
			int lo = c[pos++] - 1;
			if (((mid | lo) & ~0x7FFF) != 0) {
				throw new IllegalArgumentException(
					"Invalid 3-char varint32 continuation code unit at offset " + (pos - 2) + ".");
			}
			int v = ((w0 & 1) << 30) | (mid << 15) | lo;
			if (v < MIN_3_CHAR) {
				throw new IllegalArgumentException(
					"Non-canonical overlong 3-char varint32 value " + v + " at offset " + (pos - 3) + ".");
			}
			return v;
		}

		private int readV4Int(String field) {
			int p = pos;
			if (p < length) {
				pos = p + 1;
				return ints[p];
			}
			throw truncated("Serialized ATN v4 " + field, p);
		}

		private int readV4Signed(String field) {
			int v = readV4Int(field);
			if (v < -1) {
				throw invalidV4Value(v, field, pos - 1);
			}
			return v;
		}

		void requireExactEof() {
			if (pos != length) {
				throw new IllegalArgumentException("Trailing serialized ATN data at offset " + pos + ".");
			}
		}

		private static IllegalArgumentException truncated(String kind, int offset) {
			return new IllegalArgumentException("Truncated " + kind + " at offset " + offset + ".");
		}

		private static IllegalArgumentException negativeValue(int value, String field, int offset) {
			return new IllegalArgumentException(
				"Negative value " + value + " for " + field + " at offset " + offset + ".");
		}

		private static IllegalArgumentException invalidV4Value(int value, String field, int offset) {
			return new IllegalArgumentException(
				"Invalid value " + value + " for ATN v4 " + field + " at offset " + offset + ".");
		}
	}

	@NotNull
	static ATN deserialize(@NotNull ATNDeserializer owner, @NotNull char[] data) {
		Reader r = new Reader(data, 9);
		ATNType grammarType = ATNDeserializer.resolveGrammarType(r.readNonNegative("grammarType"));
		int maxTokenType = r.readNonNegative("maxTokenType");
		ATN atn = new ATN(grammarType, maxTokenType);

		deserializeSections(owner, r, atn, true);
		r.requireExactEof();
		return owner.finalizeDeserializedATN(atn);
	}

	static void deserializeSections(
		ATNDeserializer owner, Reader r, ATN atn, boolean hasSllAndLeftFactored) {
		readStates(owner, r, atn);
		readStateFlags(r, atn, hasSllAndLeftFactored);
		readRules(r, atn, hasSllAndLeftFactored);
		readModes(r, atn);

		boolean isLexer = atn.grammarType == ATNType.LEXER;
		List<IntervalSet> sets = new ArrayList<>();
		boolean setHasSmp = readUnifiedSets(r, sets, isLexer);
		boolean edgeHasSmp = readEdges(owner, r, atn, sets, isLexer);
		if (isLexer) {
			atn.setHasUnicodeSMPTransitions(setHasSmp || edgeHasSmp);
		}

		readDecisions(r, atn);
		if (isLexer) {
			readLexerActions(owner, r, atn);
		}
	}

	private static void readStates(ATNDeserializer owner, Reader r, ATN atn) {
		int nstates = r.readNonNegative("states");
		ATNDeserializer.requireCountRemaining(r.length, r.pos, nstates, 1, "states");
		if (atn.states instanceof ArrayList) {
			((ArrayList<ATNState>) atn.states).ensureCapacity(nstates);
		}
		List<Tuple2<LoopEndState, Integer>> loopBackStateNumbers = new ArrayList<>();
		List<Tuple2<BlockStartState, Integer>> endStateNumbers = new ArrayList<>();
		for (int i = 0; i < nstates; i++) {
			int stype = r.readNonNegative("state type");
			if (stype == ATNState.INVALID_TYPE) {
				atn.addState(null);
				continue;
			}
			int ruleIndex = r.readSigned("state ruleIndex");
			ATNState s = owner.stateFactory(stype, ruleIndex);
			if (stype == ATNState.LOOP_END) {
				loopBackStateNumbers.add(Tuple.create((LoopEndState) s, r.readNonNegative("loopBackState")));
			}
			else if (s instanceof BlockStartState) {
				endStateNumbers.add(Tuple.create((BlockStartState) s, r.readNonNegative("endState")));
			}
			atn.addState(s);
		}
		ATNDeserializationOptimizer.resolveDeferredStateLinks(atn, loopBackStateNumbers, endStateNumbers);
	}

	private static void readStateFlags(Reader r, ATN atn, boolean hasSllSection) {
		int numNonGreedyStates = r.readNonNegative("non-greedy states");
		ATNDeserializer.requireCountRemaining(r.length, r.pos, numNonGreedyStates, 1, "non-greedy states");
		for (int i = 0; i < numNonGreedyStates; i++) {
			ATNDeserializer.requireStateOfType(atn, r.readNonNegative("non-greedy state"), DecisionState.class).nonGreedy = true;
		}

		if (hasSllSection) {
			int numSllDecisions = r.readNonNegative("SLL decisions");
			ATNDeserializer.requireCountRemaining(r.length, r.pos, numSllDecisions, 1, "SLL decisions");
			for (int i = 0; i < numSllDecisions; i++) {
				ATNDeserializer.requireStateOfType(atn, r.readNonNegative("SLL decision"), DecisionState.class).sll = true;
			}
		}

		int numPrecedenceStates = r.readNonNegative("precedence states");
		ATNDeserializer.requireCountRemaining(r.length, r.pos, numPrecedenceStates, 1, "precedence states");
		for (int i = 0; i < numPrecedenceStates; i++) {
			ATNDeserializer.requireStateOfType(atn, r.readNonNegative("precedence state"), RuleStartState.class).isPrecedenceRule = true;
		}
	}

	private static void readRules(Reader r, ATN atn, boolean hasLeftFactored) {
		int nrules = r.readNonNegative("rules");
		boolean isLexer = atn.grammarType == ATNType.LEXER;
		int stride = (isLexer ? 2 : 1) + (hasLeftFactored ? 1 : 0);
		ATNDeserializer.requireCountRemaining(r.length, r.pos, nrules, stride, "rules");
		if (isLexer) {
			atn.ruleToTokenType = new int[nrules];
		}
		atn.ruleToStartState = new RuleStartState[nrules];
		for (int i = 0; i < nrules; i++) {
			int s = r.readNonNegative("rule startState");
			RuleStartState startState = ATNDeserializer.requireStateOfType(atn, s, RuleStartState.class);
			if (hasLeftFactored) {
				startState.leftFactored = r.readNonNegative("leftFactored") != 0;
			}
			atn.ruleToStartState[i] = startState;
			if (isLexer) {
				atn.ruleToTokenType[i] = r.readSigned("rule tokenType");
			}
		}
		ATNDeserializationOptimizer.wireRuleStopStates(atn);
	}

	private static void readModes(Reader r, ATN atn) {
		int nmodes = r.readNonNegative("modes");
		ATNDeserializer.requireCountRemaining(r.length, r.pos, nmodes, 1, "modes");
		for (int i = 0; i < nmodes; i++) {
			int s = r.readNonNegative("mode startState");
			TokensStartState modeStart = ATNDeserializer.requireStateOfType(atn, s, TokensStartState.class);
			modeStart.modeIndex = (short) (i < Short.MAX_VALUE ? i : -1);
			atn.modeToStartState.add(modeStart);
		}
		atn.modeToDFA = new DFA[nmodes];
		for (int i = 0; i < nmodes; i++) {
			atn.modeToDFA[i] = new DFA(atn.modeToStartState.get(i));
		}
	}

	private static boolean readUnifiedSets(Reader r, List<IntervalSet> sets, boolean isLexer) {
		int nsets = r.readNonNegative("sets");
		ATNDeserializer.requireCountRemaining(r.length, r.pos, nsets, 2, "sets");
		boolean hasSmp = false;
		for (int i = 0; i < nsets; i++) {
			int nintervals = r.readNonNegative("set intervals");
			boolean containsEof = r.readSetEofFlag() != 0;
			ATNDeserializer.requireCountRemaining(r.length, r.pos, nintervals, 2, "set intervals");
			IntervalSet set = new IntervalSet();
			sets.add(set);
			if (containsEof) {
				set.add(Token.EOF);
			}
			for (int j = 0; j < nintervals; j++) {
				int a = r.readSetEndpoint("set interval start");
				int b = r.readSetEndpoint("set interval end");
				if (a < Token.EOF || b < a) {
					throw new IllegalArgumentException("Invalid ATN set interval: [" + a + ".." + b + "].");
				}
				set.add(a, b);
				if (isLexer && b > 0xFFFF) {
					hasSmp = true;
				}
			}
			set.setReadonly(true);
		}
		return hasSmp;
	}

	private static boolean readEdges(
		ATNDeserializer owner, Reader r, ATN atn, List<IntervalSet> sets, boolean isLexer) {
		int nedges = r.readNonNegative("edges");
		ATNDeserializer.requireCountRemaining(r.length, r.pos, nedges, 6, "edges");
		boolean hasSmp = false;
		for (int i = 0; i < nedges; i++) {
			int src = r.readNonNegative("edge src");
			int trg = r.readNonNegative("edge trg");
			int ttype = r.readNonNegative("edge type");
			int arg1 = r.readNonNegative("edge arg1");
			int arg2 = (ttype == Transition.ACTION)
				? r.readSigned("actionIndex")
				: r.readNonNegative("edge arg2");
			int arg3 = r.readNonNegative("edge arg3");
			if (isLexer && isSmpTransition(ttype, arg1, arg2, arg3)) {
				hasSmp = true;
			}
			Transition trans = owner.edgeFactory(atn, ttype, src, trg, arg1, arg2, arg3, sets);
			ATNDeserializer.requireState(atn, src).addTransition(trans);
		}
		ATNDeserializationOptimizer.wirePostEdgeGraph(atn);
		return hasSmp;
	}

	static boolean isSmpTransition(int ttype, int arg1, int arg2, int arg3) {
		if (ttype == Transition.ATOM) {
			return arg3 == 0 && arg1 > 0xFFFF;
		}
		if (ttype == Transition.RANGE) {
			return (arg3 == 0 && arg1 > 0xFFFF) || arg2 > 0xFFFF;
		}
		return false;
	}

	private static void readDecisions(Reader r, ATN atn) {
		int ndecisions = r.readNonNegative("decisions");
		ATNDeserializer.requireCountRemaining(r.length, r.pos, ndecisions, 1, "decisions");
		for (int i = 0; i < ndecisions; i++) {
			ATNDeserializationOptimizer.registerDecisionState(atn, r.readNonNegative("decision state"), i);
		}
	}

	private static void readLexerActions(ATNDeserializer owner, Reader r, ATN atn) {
		int nlexerActions = r.readNonNegative("lexer actions");
		ATNDeserializer.requireCountRemaining(r.length, r.pos, nlexerActions, 3, "lexer actions");
		atn.lexerActions = new LexerAction[nlexerActions];
		for (int i = 0; i < nlexerActions; i++) {
			LexerActionType actionType = ATNDeserializer.resolveLexerActionType(
				r.readNonNegative("lexer action type"));
			int data1 = r.readSigned("lexer action data1");
			int data2 = r.readSigned("lexer action data2");
			atn.lexerActions[i] = owner.lexerActionFactory(actionType, data1, data2);
		}
	}
}
