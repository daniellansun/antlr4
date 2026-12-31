/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.NotNull;

/**
 * Package-private structural invalidation and full-DFA flush helpers extracted
 * from {@link ATN} to keep {@link ATN} compact and well below the 1,000-LOC
 * ceiling.
 */
final class ATNCacheSupport {

	private ATNCacheSupport() {
	}

	/**
	 * Cold structural-mutation invalidation extracted from
	 * {@link ATN#invalidateClosureTables()}.
	 */
	static void invalidateClosureTables(@NotNull ATN atn) {
		atn.bumpStructuralEpoch();
		atn.staticSummary = null;
		if (atn.lexerModeStartSummaries != null || atn.lexerAcyclicRules != null) {
			synchronized (atn.modeToPredEdgesLock) {
				atn.lexerModeStartSummaries = null;
				atn.lexerAcyclicRules = null;
			}
		}
		if (atn.precedenceLL1 != null) {
			synchronized (atn.precedenceLL1Lock) {
				atn.precedenceLL1 = null;
			}
		}
		if (atn.shadowFullDfas != null) {
			synchronized (atn.shadowFullDfaLock) {
				atn.shadowFullDfas = null;
			}
		}
		if (atn.optRegistry != null) {
			AtnOptRegistry.drop(atn);
		}
	}

	/**
	 * Cold full-DFA flush extracted from {@link ATN#clearDFA()} so
	 * {@link ATN} stays below 1,000 LOC.
	 */
	static void clearDFA(@NotNull ATN atn) {
		final int decisionCount = atn.decisionToState.size();
		if (atn.decisionToDFA != null && atn.decisionToDFA.length == decisionCount) {
			for (int i = 0; i < decisionCount; i++) {
				DFA dfa = atn.decisionToDFA[i];
				if (dfa != null) {
					dfa.clear();
				}
				else {
					atn.decisionToDFA[i] = new DFA(atn.decisionToState.get(i), i);
				}
			}
		}
		else {
			atn.decisionToDFA = new DFA[decisionCount];
			for (int i = 0; i < decisionCount; i++) {
				atn.decisionToDFA[i] = new DFA(atn.decisionToState.get(i), i);
			}
		}

		final int modeCount = atn.modeToStartState.size();
		if (atn.modeToDFA != null && atn.modeToDFA.length == modeCount) {
			for (int i = 0; i < modeCount; i++) {
				TokensStartState modeStart = atn.modeToStartState.get(i);
				modeStart.modeIndex = (short) (i < Short.MAX_VALUE ? i : -1);
				DFA dfa = atn.modeToDFA[i];
				if (dfa != null) {
					dfa.clear();
				}
				else {
					atn.modeToDFA[i] = new DFA(modeStart);
				}
			}
		}
		else {
			atn.modeToDFA = new DFA[modeCount];
			for (int i = 0; i < modeCount; i++) {
				TokensStartState modeStart = atn.modeToStartState.get(i);
				modeStart.modeIndex = (short) (i < Short.MAX_VALUE ? i : -1);
				atn.modeToDFA[i] = new DFA(modeStart);
			}
		}

		ConcurrentContextInterner cc = atn.contextCache;
		if (cc != null) {
			cc.clear();
		}
		if (atn.modeToPredEdges != null) {
			synchronized (atn.modeToPredEdgesLock) {
				atn.modeToPredEdges = null;
			}
		}
		AtnOptRegistry reg = atn.optRegistry;
		if (reg != null) {
			reg.onClearDFA();
		}
		ATNLl1TableSupport.ensureLl1Dense(atn, decisionCount, true);
		if (atn.grammarType == ATNType.PARSER) {
			int epoch = atn.structuralEpoch();
			ATNStaticSummary summary = (!atn.states.isEmpty() && atn.ruleToStartState != null) ? atn.getStaticSummary() : null;
			ATN.PrecedenceTable[] precShared = (summary != null && summary.structuralEpoch == epoch)
				? summary.sharedPrecedenceTemplates() : null;
			synchronized (atn.precedenceLL1Lock) {
				ATNLl1TableSupport.publishPrecedenceLocked(atn, precShared, epoch, true);
			}
		}
		else if (atn.precedenceLL1 != null) {
			synchronized (atn.precedenceLL1Lock) {
				atn.precedenceLL1 = null;
			}
		}
	}

	static void freezeStatesSnapshot(@NotNull ATN atn) {
		int n = atn.states.size();
		ATNState[] snap = new ATNState[n];
		for (int i = 0; i < n; i++) {
			snap[i] = atn.states.get(i);
		}
		atn.statesSnapshot = snap;
		atn.invalidateClosureTables();
		ConcurrentContextInterner cur = atn.contextCache;
		if (cur != null) {
			cur.hintMaxState(n);
		}
	}

	static void buildAndPublishStaticSummary(@NotNull ATN atn) {
		if (atn.grammarType != ATNType.PARSER) {
			return;
		}
		ATNStaticSummary summary = atn.getStaticSummary();
		if (summary != null) {
			ATN.PrecedenceTable[] precShared = summary.sharedPrecedenceTemplates();
			synchronized (atn.precedenceLL1Lock) {
				atn.precedenceLL1 = precShared;
			}
		}
	}

	static void addState(@NotNull ATN atn, @org.antlr.v4.runtime.misc.Nullable ATNState state) {
		if (state != null) {
			state.atn = atn;
			state.stateNumber = atn.states.size();
		}
		atn.states.add(state);
		atn.statesSnapshot = null;
		atn.invalidateClosureTables();
	}

	static void removeState(@NotNull ATN atn, @NotNull ATNState state) {
		atn.states.set(state.stateNumber, null);
		ATNState[] snap = atn.statesSnapshot;
		if (snap != null && state.stateNumber >= 0 && state.stateNumber < snap.length) {
			snap[state.stateNumber] = null;
		}
		atn.invalidateClosureTables();
	}

	static void defineMode(@NotNull ATN atn, @NotNull String name, @NotNull TokensStartState s) {
		atn.modeNameToStartState.put(name, s);
		int modeIdx = atn.modeToStartState.size();
		s.modeIndex = (short) (modeIdx < Short.MAX_VALUE ? modeIdx : -1);
		atn.modeToStartState.add(s);
		atn.modeToDFA = java.util.Arrays.copyOf(atn.modeToDFA, atn.modeToStartState.size());
		atn.modeToDFA[atn.modeToDFA.length - 1] = new DFA(s);
		atn.defineDecisionState(s);
	}

	static int defineDecisionState(@NotNull ATN atn, @NotNull DecisionState s) {
		atn.decisionToState.add(s);
		s.decision = atn.decisionToState.size() - 1;
		atn.decisionToDFA = java.util.Arrays.copyOf(atn.decisionToDFA, atn.decisionToState.size());
		atn.decisionToDFA[atn.decisionToDFA.length - 1] = new DFA(s, s.decision);
		atn.invalidateClosureTables();
		return s.decision;
	}
}
