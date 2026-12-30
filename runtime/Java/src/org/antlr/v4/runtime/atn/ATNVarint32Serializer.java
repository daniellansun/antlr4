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
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.List;

/**
 * Package-private cold serializer and dump decoder for ATN v3 streams
 * auto-promoted to {@link ATNDeserializer#ADDED_VARINT32_ENCODING} using the
 * canonical zero-NUL 31-bit Scheme B-31 codec.
 *
 * <p>Loaded lazily under JVMS 4.10.1.2 only when an ATN exceeds legacy 16-bit
 * v3 bounds or sentinel ranges, or when {@link ATNSerializer#decode(char[])}
 * inspects a varint32 header.</p>
 */
final class ATNVarint32Serializer {
	private ATNVarint32Serializer() {
	}

	static void writeSignedVarint32(IntegerList out, int v) {
		if (v >= -1 && v <= ATNVarint32Deserializer.MAX_1_CHAR) {
			out.add(v + 2);
			return;
		}
		writeSignedVarint32Slow(out, v);
	}

	private static void writeSignedVarint32Slow(IntegerList out, int v) {
		if (v < -1) {
			throw new UnsupportedOperationException("Serialized ATN varint32 value out of range: " + v);
		}
		if (v <= ATNVarint32Deserializer.MAX_2_CHAR) {
			int u = v - ATNVarint32Deserializer.MIN_2_CHAR;
			out.add(0x8000 | (u >>> 15));
			out.add((u & 0x7FFF) + 1);
			return;
		}
		out.add(0xFFFE | (v >>> 30));
		out.add(((v >>> 15) & 0x7FFF) + 1);
		out.add((v & 0x7FFF) + 1);
	}

	static void writeNonNegativeVarint32(IntegerList out, int v) {
		if (v < 0) {
			throw negativeValue(v);
		}
		writeSignedVarint32(out, v);
	}

	private static UnsupportedOperationException negativeValue(int v) {
		return new UnsupportedOperationException("Serialized ATN non-negative varint32 value out of range: " + v);
	}

	@NotNull
	static IntegerList serialize(@NotNull ATN atn, @Nullable List<String> ruleNames) {
		final List<ATNState> states = atn.states;
		final int numStates = states.size();
		int initialCap = (int) Math.min(ATNDeserializer.MAX_ARRAY_SIZE, Math.max(64L, (long) numStates * 10L));
		IntegerList data = new IntegerList(initialCap);

		data.add(ATNDeserializer.SERIALIZED_VERSION);
		ATNSerializer.serializeUUID(data, ATNDeserializer.ADDED_VARINT32_ENCODING);
		for (int i = 1; i < 9; i++) {
			data.set(i, (data.get(i) + 2) & 0xFFFF);
		}

		writeNonNegativeVarint32(data, atn.grammarType.ordinal());
		writeNonNegativeVarint32(data, atn.maxTokenType);

		ATNSerializer.SetIndexTable setTable = new ATNSerializer.SetIndexTable(false);
		IntegerList setEdgeIndices = new IntegerList();
		IntegerList nonGreedyStates = new IntegerList();
		IntegerList sllStates = new IntegerList();
		IntegerList precedenceStates = new IntegerList();

		long nedges = writeStates(data, states, setTable, setEdgeIndices, nonGreedyStates, sllStates, precedenceStates);
		if (nedges > Integer.MAX_VALUE) {
			throw new UnsupportedOperationException("Serialized ATN edge count exceeds 32-bit range: " + nedges);
		}

		writeFlagList(data, nonGreedyStates);
		writeFlagList(data, sllStates);
		writeFlagList(data, precedenceStates);
		writeRules(data, atn, ruleNames);
		writeModes(data, atn);
		writeUnifiedSets(data, setTable.bmpSets);
		writeEdges(data, states, (int) nedges, setEdgeIndices);
		writeDecisions(data, atn);
		if (atn.grammarType == ATNType.LEXER) {
			writeLexerActions(data, atn.lexerActions);
		}
		return data;
	}

	private static long writeStates(
		IntegerList data, List<ATNState> states, ATNSerializer.SetIndexTable setTable,
		IntegerList setEdgeIndices, IntegerList nonGreedyStates,
		IntegerList sllStates, IntegerList precedenceStates) {
		int numStates = states.size();
		writeNonNegativeVarint32(data, numStates);
		long nedges = 0L;
		for (int si = 0; si < numStates; si++) {
			ATNState s = states.get(si);
			if (s == null) {
				writeNonNegativeVarint32(data, ATNState.INVALID_TYPE);
				continue;
			}
			int stateType = s.getStateType();
			recordStateFlags(s, nonGreedyStates, sllStates, precedenceStates);
			writeNonNegativeVarint32(data, stateType);
			writeSignedVarint32(data, s.ruleIndex);
			if (stateType == ATNState.LOOP_END) {
				writeNonNegativeVarint32(data, ((LoopEndState) s).loopBackState.stateNumber);
			}
			else if (s instanceof BlockStartState) {
				writeNonNegativeVarint32(data, ((BlockStartState) s).endState.stateNumber);
			}
			nedges += collectUnifiedSetEdges(s, stateType == ATNState.RULE_STOP, setTable, setEdgeIndices);
		}
		return nedges;
	}

	private static int collectUnifiedSetEdges(
		ATNState s, boolean isRuleStop, ATNSerializer.SetIndexTable setTable, IntegerList setEdgeIndices) {
		int nTrans = s.getNumberOfTransitions();
		for (int i = 0; i < nTrans; i++) {
			Transition t = s.transition(i);
			int edgeType = t.getSerializationType();
			if (edgeType == Transition.SET || edgeType == Transition.NOT_SET) {
				int idx = setTable.add(((SetTransition) t).set);
				if (!isRuleStop) {
					setEdgeIndices.add(idx);
				}
			}
		}
		return isRuleStop ? 0 : nTrans;
	}

	private static void recordStateFlags(
		ATNState s, IntegerList nonGreedyStates, IntegerList sllStates, IntegerList precedenceStates) {
		if (s instanceof DecisionState) {
			DecisionState ds = (DecisionState) s;
			if (ds.nonGreedy) {
				nonGreedyStates.add(s.stateNumber);
			}
			if (ds.sll) {
				sllStates.add(s.stateNumber);
			}
		}
		if (s instanceof RuleStartState && ((RuleStartState) s).isPrecedenceRule) {
			precedenceStates.add(s.stateNumber);
		}
	}

	private static void writeFlagList(IntegerList data, IntegerList stateNumbers) {
		int n = stateNumbers.size();
		writeNonNegativeVarint32(data, n);
		for (int i = 0; i < n; i++) {
			writeNonNegativeVarint32(data, stateNumbers.get(i));
		}
	}

	private static void writeRules(IntegerList data, ATN atn, @Nullable List<String> ruleNames) {
		int nrules = atn.ruleToStartState.length;
		writeNonNegativeVarint32(data, nrules);
		boolean isLexer = atn.grammarType == ATNType.LEXER;
		for (int r = 0; r < nrules; r++) {
			RuleStartState ruleStartState = atn.ruleToStartState[r];
			writeNonNegativeVarint32(data, ruleStartState.stateNumber);
			int ruleIndex = ruleStartState.ruleIndex;
			String ruleName = (ruleNames != null && ruleIndex >= 0 && ruleIndex < ruleNames.size())
				? ruleNames.get(ruleIndex) : null;
			boolean leftFactored = ruleStartState.leftFactored
				|| (ruleName != null && ruleName.indexOf(ATNSimulator.RULE_VARIANT_DELIMITER) >= 0);
			writeNonNegativeVarint32(data, leftFactored ? 1 : 0);
			if (isLexer) {
				writeSignedVarint32(data, atn.ruleToTokenType[r]);
			}
		}
	}

	private static void writeModes(IntegerList data, ATN atn) {
		int nmodes = atn.modeToStartState.size();
		writeNonNegativeVarint32(data, nmodes);
		for (int i = 0; i < nmodes; i++) {
			writeNonNegativeVarint32(data, atn.modeToStartState.get(i).stateNumber);
		}
	}

	private static void writeUnifiedSets(IntegerList data, List<IntervalSet> sets) {
		int nSets = sets.size();
		writeNonNegativeVarint32(data, nSets);
		for (int si = 0; si < nSets; si++) {
			writeSingleUnifiedSet(data, sets.get(si));
		}
	}

	private static void writeSingleUnifiedSet(IntegerList data, IntervalSet set) {
		List<Interval> ivals = set.getIntervals();
		int nIvals = ivals.size();
		boolean containsEof;
		if (nIvals > 0) {
			Interval first = ivals.get(0);
			if (first.a < Token.EOF) {
				throw new UnsupportedOperationException(
					"Serialized ATN set contains value below Token.EOF: " + first.a);
			}
			containsEof = first.a == Token.EOF;
			writeNonNegativeVarint32(data, containsEof && first.b == Token.EOF ? nIvals - 1 : nIvals);
		}
		else {
			containsEof = false;
			writeNonNegativeVarint32(data, 0);
		}
		writeNonNegativeVarint32(data, containsEof ? 1 : 0);
		for (int j = 0; j < nIvals; j++) {
			Interval iv = ivals.get(j);
			if (iv.a == Token.EOF && iv.b == Token.EOF) {
				continue;
			}
			writeNonNegativeVarint32(data, iv.a == Token.EOF ? 0 : iv.a);
			writeNonNegativeVarint32(data, iv.b);
		}
	}

	private static void writeEdges(IntegerList data, List<ATNState> states, int nedges, IntegerList setEdgeIndices) {
		writeNonNegativeVarint32(data, nedges);
		int setEdgePos = 0;
		IntegerList edgeTmp = new IntegerList(6);
		for (int si = 0, numStates = states.size(); si < numStates; si++) {
			ATNState s = states.get(si);
			if (s == null || s.getStateType() == ATNState.RULE_STOP) {
				continue;
			}
			for (int i = 0, nTrans = s.getNumberOfTransitions(); i < nTrans; i++) {
				Transition t = s.transition(i);
				if (states.get(t.target.stateNumber) == null) {
					throw new IllegalStateException("Cannot serialize a transition to a removed state.");
				}
				setEdgePos = writeSingleEdge(data, s, t, setEdgeIndices, setEdgePos, edgeTmp);
			}
		}
	}

	private static int writeSingleEdge(
		IntegerList data, ATNState srcState, Transition t,
		IntegerList setEdgeIndices, int setEdgePos, IntegerList edgeTmp) {
		edgeTmp.clear();
		int nextPos = ATNSerializer.appendEdge(
			edgeTmp, srcState.stateNumber, t, setEdgeIndices, setEdgePos, -1);
		int edgeType = edgeTmp.get(2);
		writeNonNegativeVarint32(data, edgeTmp.get(0));
		writeNonNegativeVarint32(data, edgeTmp.get(1));
		writeNonNegativeVarint32(data, edgeType);
		writeNonNegativeVarint32(data, edgeTmp.get(3));
		if (edgeType == Transition.ACTION) {
			writeSignedVarint32(data, edgeTmp.get(4));
		}
		else {
			writeNonNegativeVarint32(data, edgeTmp.get(4));
		}
		writeNonNegativeVarint32(data, edgeTmp.get(5));
		return nextPos;
	}

	private static void writeDecisions(IntegerList data, ATN atn) {
		int ndecisions = atn.decisionToState.size();
		writeNonNegativeVarint32(data, ndecisions);
		for (int i = 0; i < ndecisions; i++) {
			writeNonNegativeVarint32(data, atn.decisionToState.get(i).stateNumber);
		}
	}

	private static void writeLexerActions(IntegerList data, LexerAction[] lexerActions) {
		writeNonNegativeVarint32(data, lexerActions.length);
		for (int i = 0; i < lexerActions.length; i++) {
			LexerAction action = lexerActions[i];
			writeNonNegativeVarint32(data, action.getActionType().ordinal());
			long packed = ATNSerializer.packLexerActionArgs(action);
			writeSignedVarint32(data, (int) (packed >>> 32));
			writeSignedVarint32(data, (int) packed);
		}
	}

	@NotNull
	static String decode(@NotNull ATNSerializer owner, @NotNull char[] data) {
		ATNVarint32Deserializer.Reader r = new ATNVarint32Deserializer.Reader(data, 9);
		StringBuilder buf = new StringBuilder();
		ATNType wireGrammarType = ATNDeserializer.resolveGrammarType(r.readNonNegative("grammarType"));
		boolean isLexer = wireGrammarType == ATNType.LEXER;
		int maxType = r.readNonNegative("maxTokenType");
		buf.append("max type ").append(maxType).append("\n");

		decodeStates(buf, r);
		skipStateList(r, "non-greedy states");
		skipStateList(r, "SLL states");
		skipStateList(r, "precedence states");
		decodeRules(buf, r, isLexer);
		decodeModes(buf, r);
		decodeSets(owner, buf, r);
		decodeEdges(buf, r);
		decodeDecisions(buf, r);
		if (isLexer) {
			decodeLexerActions(r);
		}
		r.requireExactEof();
		return buf.toString();
	}

	private static void decodeStates(StringBuilder buf, ATNVarint32Deserializer.Reader r) {
		int nstates = r.readNonNegative("states");
		ATNDeserializer.requireCountRemaining(r.length, r.pos, nstates, 1, "states");
		for (int i = 0; i < nstates; i++) {
			int stype = r.readNonNegative("state type");
			if (stype == ATNState.INVALID_TYPE) {
				continue;
			}
			int ruleIndex = r.readSigned();
			boolean hasArg = false;
			int arg = 0;
			if (stype == ATNState.LOOP_END
				|| stype == ATNState.PLUS_BLOCK_START
				|| stype == ATNState.STAR_BLOCK_START
				|| stype == ATNState.BLOCK_START) {
				arg = r.readNonNegative("state arg");
				hasArg = true;
			}
			ATNSerializer.appendStateLine(buf, i, stype, ruleIndex, hasArg, arg);
		}
	}

	private static void skipStateList(ATNVarint32Deserializer.Reader r, String section) {
		int count = r.readNonNegative(section);
		ATNDeserializer.requireCountRemaining(r.length, r.pos, count, 1, section);
		for (int i = 0; i < count; i++) {
			r.readNonNegative(section);
		}
	}

	private static void decodeRules(StringBuilder buf, ATNVarint32Deserializer.Reader r, boolean isLexer) {
		int nrules = r.readNonNegative("rules");
		ATNDeserializer.requireCountRemaining(r.length, r.pos, nrules, isLexer ? 3 : 2, "rules");
		for (int i = 0; i < nrules; i++) {
			int s = r.readNonNegative("rule startState");
			r.readNonNegative("leftFactored");
			int tokenType = isLexer ? r.readSigned() : 0;
			ATNSerializer.appendRuleLine(buf, i, s, isLexer, tokenType);
		}
	}

	private static void decodeModes(StringBuilder buf, ATNVarint32Deserializer.Reader r) {
		int nmodes = r.readNonNegative("modes");
		ATNDeserializer.requireCountRemaining(r.length, r.pos, nmodes, 1, "modes");
		for (int i = 0; i < nmodes; i++) {
			int s = r.readNonNegative("mode startState");
			buf.append("mode ").append(i).append(":").append(s).append('\n');
		}
	}

	private static void decodeSets(ATNSerializer owner, StringBuilder buf, ATNVarint32Deserializer.Reader r) {
		int nsets = r.readNonNegative("sets");
		ATNDeserializer.requireCountRemaining(r.length, r.pos, nsets, 2, "sets");
		for (int i = 0; i < nsets; i++) {
			int nintervals = r.readNonNegative("set intervals");
			boolean containsEof = r.readNonNegative("containsEof") != 0;
			ATNDeserializer.requireCountRemaining(r.length, r.pos, nintervals, 2, "set intervals");
			buf.append(i).append(":");
			if (containsEof) {
				buf.append(owner.getTokenName(Token.EOF));
			}
			for (int j = 0; j < nintervals; j++) {
				if (containsEof || j > 0) {
					buf.append(", ");
				}
				int a = r.readNonNegative("set interval start");
				int b = r.readNonNegative("set interval end");
				if (b < a) {
					throw new IllegalArgumentException("Invalid ATN set interval: [" + a + ".." + b + "].");
				}
				buf.append(owner.getTokenName(a)).append("..").append(owner.getTokenName(b));
			}
			buf.append("\n");
		}
	}

	private static void decodeEdges(StringBuilder buf, ATNVarint32Deserializer.Reader r) {
		int nedges = r.readNonNegative("edges");
		ATNDeserializer.requireCountRemaining(r.length, r.pos, nedges, 6, "edges");
		for (int i = 0; i < nedges; i++) {
			int src = r.readNonNegative("edge src");
			int trg = r.readNonNegative("edge trg");
			int ttype = r.readNonNegative("edge type");
			int arg1 = r.readNonNegative("edge arg1");
			int arg2 = (ttype == Transition.ACTION) ? r.readSigned() : r.readNonNegative("edge arg2");
			int arg3 = r.readNonNegative("edge arg3");
			ATNSerializer.appendEdgeLine(buf, src, trg, ttype, arg1, arg2, arg3);
		}
	}

	private static void decodeDecisions(StringBuilder buf, ATNVarint32Deserializer.Reader r) {
		int ndecisions = r.readNonNegative("decisions");
		ATNDeserializer.requireCountRemaining(r.length, r.pos, ndecisions, 1, "decisions");
		for (int i = 0; i < ndecisions; i++) {
			int s = r.readNonNegative("decision state");
			buf.append(i).append(":").append(s).append("\n");
		}
	}

	private static void decodeLexerActions(ATNVarint32Deserializer.Reader r) {
		int nlexerActions = r.readNonNegative("lexer actions");
		ATNDeserializer.requireCountRemaining(r.length, r.pos, nlexerActions, 3, "lexer actions");
		for (int i = 0; i < nlexerActions; i++) {
			ATNDeserializer.resolveLexerActionType(r.readNonNegative("lexer action type"));
			r.readSigned();
			r.readSigned();
		}
	}
}
