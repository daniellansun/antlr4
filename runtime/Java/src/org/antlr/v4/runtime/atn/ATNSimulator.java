/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.EmptyEdgeMap;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;

import java.util.List;
import java.util.UUID;

/**
 * Base class of the lexer and parser ATN simulators. Holds the ATN and the
 * shared dead DFA state {@link #ERROR}.
 */
public abstract class ATNSimulator {
	/**
	 * Serialized ATN version, copied from {@link ATNDeserializer#SERIALIZED_VERSION}.
	 *
	 * @deprecated Use {@link ATNDeserializer#SERIALIZED_VERSION} instead.
	 */
	@Deprecated
	public static final int SERIALIZED_VERSION;
	static {
		SERIALIZED_VERSION = ATNDeserializer.SERIALIZED_VERSION;
	}

	/**
	 * This is the current serialized UUID.
	 * @deprecated Use {@link ATNDeserializer#checkCondition(boolean)} instead.
	 */
	@Deprecated
	public static final UUID SERIALIZED_UUID;
	static {
		SERIALIZED_UUID = ATNDeserializer.SERIALIZED_UUID;
	}

	/**
	 * Character {@code '$'} that separates a rule name from a left-factor variant
	 * suffix.
	 */
	public static final char RULE_VARIANT_DELIMITER = '$';

	/**
	 * Marker {@code $lf$} embedded in the name of a left-factored rule variant.
	 */
	public static final String RULE_LF_VARIANT_MARKER =  "$lf$";

	/**
	 * Marker {@code $nolf$} embedded in the name of a variant that was not
	 * left-factored.
	 */
	public static final String RULE_NOLF_VARIANT_MARKER = "$nolf$";

	/**
	 * DFA state for an edge that is known to lead nowhere. Its state number is
	 * {@link Integer#MAX_VALUE}. A missing edge is a different condition.
	 */
	@NotNull
	public static final DFAState ERROR;

	/**
	 * ATN walked by this simulator.
	 */
	@NotNull
	public final ATN atn;

	static {
		ERROR = new DFAState(new EmptyEdgeMap<>(0, -1), new EmptyEdgeMap<>(0, -1), new ATNConfigSet());
		ERROR.stateNumber = Integer.MAX_VALUE;
	}

	/**
	 * Creates a simulator for {@code atn}.
	 *
	 * @param atn ATN this simulator walks
	 */
	public ATNSimulator(@NotNull ATN atn) {
		this.atn = atn;
	}

	/**
	 * Clears simulator state so a new input can be processed. Subclasses define
	 * what is cleared.
	 */
	public abstract void reset();

	/**
	 * Clear the DFA cache used by the current instance. Since the DFA cache may
	 * be shared by multiple ATN simulators, this method may affect the
	 * performance (but not accuracy) of other parsers which are being used
	 * concurrently.
	 *
	 * @throws UnsupportedOperationException if the current instance does not
	 * support clearing the DFA.
	 *
	 * @since 4.3
	 */
	public void clearDFA() {
		atn.clearDFA();
	}

	/**
	 * Returns the current monotonic structural mutation epoch of {@code atn}
	 * without triggering lazy ATN summary construction.
	 *
	 * @param atn ATN to inspect
	 * @return monotonic structural epoch counter
	 * @since 4.13.2.25
	 */
	public static int getStructuralEpoch(@NotNull ATN atn) {
		return atn.structuralEpoch();
	}

	/**
	 * Deserializes {@code data} with a new {@link ATNDeserializer}.
	 *
	 * @param data serialized ATN characters
	 * @return the deserialized ATN
	 * @deprecated Use {@link ATNDeserializer#deserialize} instead.
	 */
	@Deprecated
	public static ATN deserialize(@NotNull char[] data) {
		return new ATNDeserializer().deserialize(data);
	}

	/**
	 * Forwards {@code condition} to {@link ATNDeserializer#checkCondition(boolean)}.
	 *
	 * @param condition condition that must hold
	 * @deprecated Use {@link ATNDeserializer#checkCondition(boolean)} instead.
	 */
	@Deprecated
	public static void checkCondition(boolean condition) {
		new ATNDeserializer().checkCondition(condition);
	}

	/**
	 * Forwards {@code condition} and {@code message} to
	 * {@link ATNDeserializer#checkCondition(boolean, String)}.
	 *
	 * @param condition condition that must hold
	 * @param message message used when {@code condition} is false
	 * @deprecated Use {@link ATNDeserializer#checkCondition(boolean, String)} instead.
	 */
	@Deprecated
	public static void checkCondition(boolean condition, String message) {
		new ATNDeserializer().checkCondition(condition, message);
	}

	/**
	 * Converts one serialized character with {@link ATNDeserializer#toInt}.
	 *
	 * @param c serialized character
	 * @return the integer value of {@code c}
	 * @deprecated Use {@link ATNDeserializer#toInt} instead.
	 */
	@Deprecated
	public static int toInt(char c) {
		return ATNDeserializer.toInt(c);
	}

	/**
	 * Reads a 32-bit integer from {@code data} at {@code offset} with
	 * {@link ATNDeserializer#toInt32}.
	 *
	 * @param data serialized characters
	 * @param offset index of the first character
	 * @return the decoded integer
	 * @deprecated Use {@link ATNDeserializer#toInt32} instead.
	 */
	@Deprecated
	public static int toInt32(char[] data, int offset) {
		return ATNDeserializer.toInt32(data, offset);
	}

	/**
	 * Reads a 64-bit integer from {@code data} at {@code offset} with
	 * {@link ATNDeserializer#toLong}.
	 *
	 * @param data serialized characters
	 * @param offset index of the first character
	 * @return the decoded long
	 * @deprecated Use {@link ATNDeserializer#toLong} instead.
	 */
	@Deprecated
	public static long toLong(char[] data, int offset) {
		return ATNDeserializer.toLong(data, offset);
	}

	/**
	 * Reads a UUID from {@code data} at {@code offset} with
	 * {@link ATNDeserializer#toUUID}.
	 *
	 * @param data serialized characters
	 * @param offset index of the first character
	 * @return the decoded UUID
	 * @deprecated Use {@link ATNDeserializer#toUUID} instead.
	 */
	@Deprecated
	public static UUID toUUID(char[] data, int offset) {
		return ATNDeserializer.toUUID(data, offset);
	}

	/**
	 * Builds one transition with {@link ATNDeserializer#edgeFactory}.
	 *
	 * @param atn ATN that owns the states
	 * @param type serialization type code
	 * @param src source state number
	 * @param trg target state number
	 * @param arg1 first type-specific argument
	 * @param arg2 second type-specific argument
	 * @param arg3 third type-specific argument
	 * @param sets set labels referenced by set transitions
	 * @return the constructed transition
	 * @deprecated Use {@link ATNDeserializer#edgeFactory} instead.
	 */
	@Deprecated
	@NotNull
	public static Transition edgeFactory(@NotNull ATN atn,
										 int type, int src, int trg,
										 int arg1, int arg2, int arg3,
										 List<IntervalSet> sets)
	{
		return new ATNDeserializer().edgeFactory(atn, type, src, trg, arg1, arg2, arg3, sets);
	}

	/**
	 * Builds one ATN state with {@link ATNDeserializer#stateFactory}.
	 *
	 * @param type serialization state kind
	 * @param ruleIndex rule that contains the state
	 * @return the constructed state
	 * @deprecated Use {@link ATNDeserializer#stateFactory} instead.
	 */
	@Deprecated
	public static ATNState stateFactory(int type, int ruleIndex) {
		return new ATNDeserializer().stateFactory(type, ruleIndex);
	}

/*
	public static void dump(DFA dfa, Grammar g) {
		DOTGenerator dot = new DOTGenerator(g);
		String output = dot.getDOT(dfa, false);
		System.out.println(output);
	}

	public static void dump(DFA dfa) {
		dump(dfa, null);
	}
	 */
}
