/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;

/**
 * Unique-alternative detection over a raw configuration collection, including
 * the empty, unanimous, and conflicting cases.
 */
public class TestParserSimulatorDebugAndUniqueAlt {

	@Test
	public void uniqueAltOverARawListDetectsAgreementAndConflict() {
		ATN atn = buildParserAtn();
		ParserATNSimulator sim = new ParserATNSimulator(atn);

		ATNConfig a = new ATNConfig(atn.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL);
		ATNConfig b = new ATNConfig(atn.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL);
		ATNConfig c = new ATNConfig(atn.ruleToStartState[0], 2, PredictionContext.EMPTY_LOCAL);

		List<ATNConfig> same = new ArrayList<ATNConfig>();
		same.add(a);
		same.add(b);
		assertEquals(1, sim.getUniqueAlt(same));

		List<ATNConfig> conflict = new ArrayList<ATNConfig>();
		conflict.add(a);
		conflict.add(c);
		assertEquals(ATN.INVALID_ALT_NUMBER, sim.getUniqueAlt(conflict));

		List<ATNConfig> empty = new ArrayList<ATNConfig>();
		assertEquals(ATN.INVALID_ALT_NUMBER, sim.getUniqueAlt(empty));
	}

	private static ATN buildParserAtn() {
		ATN atn = new ATN(ATNType.PARSER, 2);
		RuleStartState start = new RuleStartState();
		RuleStopState stop = new RuleStopState();
		start.ruleIndex = 0;
		stop.ruleIndex = 0;
		start.stopState = stop;
		atn.addState(start);
		atn.addState(stop);
		start.addTransition(new AtomTransition(stop, 1));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.ruleToTokenType = new int[] { 0 };
		return atn;
	}
}
