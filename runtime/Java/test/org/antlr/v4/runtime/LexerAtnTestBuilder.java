/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntervalSet;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Hand-built single-mode lexer ATNs for fixed-literal ({@code F22-TEXT}) tests.
 *
 * <p>Each rule body is {@code RuleStart -eps-> b0 -x0-> b1 ... -cmd-> ... -eps-> RuleStop},
 * mirroring the chain shape the ANTLR tool emits for string-literal rules.</p>
 */
public final class LexerAtnTestBuilder {
	private final ATN atn = new ATN(ATNType.LEXER, Character.MAX_CODE_POINT);
	private final TokensStartState tokensStart = new TokensStartState();
	private final List<RuleStartState> starts = new ArrayList<>();
	private final List<RuleStopState> stops = new ArrayList<>();
	private final List<Integer> types = new ArrayList<>();
	private final List<LexerAction> actions = new ArrayList<>();
	private boolean nullActions;

	public LexerAtnTestBuilder() {
		add(tokensStart, -1);
	}

	private <T extends ATNState> T add(T state, int ruleIndex) {
		state.ruleIndex = ruleIndex;
		atn.addState(state);
		return state;
	}

	/** Literal rule over the code points of {@code text}, followed by lexer commands. */
	public int literal(int type, String text, LexerAction... commands) {
		return chain(type, text.codePoints().toArray(), commands);
	}

	/** Rule matching one {@link AtomTransition} per label, followed by lexer commands. */
	public int chain(int type, int[] labels, LexerAction... commands) {
		return rule(type, labels, null, commands);
	}

	/** Rule matching one {@link SetTransition} per set (case-insensitive style). */
	public int sets(int type, IntervalSet... sets) {
		return rule(type, null, sets, new LexerAction[0]);
	}

	/** Rule whose start state has two alternatives {@code a | b}. */
	public int alternatives(int type, String a, String b) {
		int r = starts.size();
		RuleStartState start = add(new RuleStartState(), r);
		RuleStopState stop = add(new RuleStopState(), r);
		start.stopState = stop;
		start.addTransition(new EpsilonTransition(chainTo(r, a.codePoints().toArray(), stop)));
		start.addTransition(new EpsilonTransition(chainTo(r, b.codePoints().toArray(), stop)));
		return register(type, start, stop);
	}

	/** Rule {@code text} whose final state loops back through epsilon transitions forever. */
	public int epsilonCycle(int type, String text) {
		int r = starts.size();
		RuleStartState start = add(new RuleStartState(), r);
		RuleStopState stop = add(new RuleStopState(), r);
		start.stopState = stop;
		BasicState a = add(new BasicState(), r);
		BasicState b = add(new BasicState(), r);
		start.addTransition(new AtomTransition(a, text.charAt(0)));
		a.addTransition(new EpsilonTransition(b));
		b.addTransition(new EpsilonTransition(a));
		return register(type, start, stop);
	}

	/** Rule {@code text} that ends with an arbitrary extra transition built by {@code factory}. */
	public int withTail(int type, String text, TailFactory factory) {
		int r = starts.size();
		RuleStartState start = add(new RuleStartState(), r);
		RuleStopState stop = add(new RuleStopState(), r);
		start.stopState = stop;
		BasicState mid = add(new BasicState(), r);
		start.addTransition(new EpsilonTransition(chainTo(r, text.codePoints().toArray(), mid)));
		mid.addTransition(factory.create(stop, r));
		return register(type, start, stop);
	}

	/** Builds a transition from a rule's last body state to {@code target}. */
	public interface TailFactory {
		Transition create(ATNState target, int ruleIndex);
	}

	/** Registers an action and returns its {@code lexerActions} index. */
	public int action(LexerAction action) {
		actions.add(action);
		return actions.size() - 1;
	}

	/** Leaves {@link ATN#lexerActions} {@code null}. */
	public LexerAtnTestBuilder withoutActionTable() {
		nullActions = true;
		return this;
	}

	private int rule(int type, int[] labels, IntervalSet[] sets, LexerAction[] commands) {
		int r = starts.size();
		RuleStartState start = add(new RuleStartState(), r);
		RuleStopState stop = add(new RuleStopState(), r);
		start.stopState = stop;
		ATNState cur = add(new BasicState(), r);
		start.addTransition(new EpsilonTransition(cur));
		int n = labels != null ? labels.length : sets.length;
		for (int i = 0; i < n; i++) {
			BasicState next = add(new BasicState(), r);
			cur.addTransition(labels != null ? new AtomTransition(next, labels[i]) : new SetTransition(next, sets[i]));
			cur = next;
		}
		for (LexerAction command : commands) {
			BasicState next = add(new BasicState(), r);
			cur.addTransition(new ActionTransition(next, r, action(command), false));
			cur = next;
		}
		cur.addTransition(new EpsilonTransition(stop));
		return register(type, start, stop);
	}

	private ATNState chainTo(int r, int[] labels, ATNState end) {
		BasicState first = add(new BasicState(), r);
		ATNState cur = first;
		for (int i = 0; i < labels.length; i++) {
			ATNState next = i == labels.length - 1 ? end : add(new BasicState(), r);
			cur.addTransition(new AtomTransition(next, labels[i]));
			cur = next;
		}
		return first;
	}

	private int register(int type, RuleStartState start, RuleStopState stop) {
		starts.add(start);
		stops.add(stop);
		types.add(type);
		if (type > 0) {
			tokensStart.addTransition(new EpsilonTransition(start));
		}
		return starts.size() - 1;
	}

	/** Finishes the ATN; the builder must not be reused afterwards. */
	public ATN build() {
		atn.ruleToStartState = starts.toArray(new RuleStartState[0]);
		atn.ruleToStopState = stops.toArray(new RuleStopState[0]);
		int[] ruleToTokenType = new int[types.size()];
		for (int i = 0; i < ruleToTokenType.length; i++) {
			ruleToTokenType[i] = types.get(i);
		}
		atn.ruleToTokenType = ruleToTokenType;
		atn.lexerActions = nullActions ? null : actions.toArray(new LexerAction[0]);
		atn.defineMode("DEFAULT_MODE", tokensStart);
		return atn;
	}

	/** Creates a {@link LexerInterpreter} over {@code atn} reading {@code input}. */
	public static LexerInterpreter lexer(ATN atn, CharStream input) {
		List<String> ruleNames = new ArrayList<>();
		for (int i = 0; i < atn.ruleToStartState.length; i++) {
			ruleNames.add("R" + i);
		}
		return new LexerInterpreter("F22.g4", VocabularyImpl.EMPTY_VOCABULARY, ruleNames,
			Collections.singletonList("DEFAULT_TOKEN_CHANNEL"),
			Collections.singletonList("DEFAULT_MODE"), atn, input);
	}
}
