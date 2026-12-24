/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Contracts for {@link Recognizer#hasNoErrorListeners()} and
 * {@link RuntimeMetaData#VERSION} / version-check helpers.
 */
public class TestRecognizerAndRuntimeMetaDataPaths {

	@Test
	public void hasNoErrorListenersTracksTheListenerArray() {
		LexerInterpreter lexer = new LexerInterpreter("L",
			new VocabularyImpl(new String[] { null, "A" }, new String[] { null, "'a'" }),
			Collections.singletonList("A"),
			Collections.singletonList("DEFAULT_MODE"),
			buildMatchA(),
			CharStreams.fromString("a"));
		assertFalse(lexer.hasNoErrorListeners());
		lexer.removeErrorListeners();
		assertTrue(lexer.hasNoErrorListeners());
		assertEquals(0, lexer.getErrorListeners().size());
		assertEquals("a", lexer.nextToken().getText());
	}

	@Test
	public void runtimeMetaDataMatchesPackagedVersionAndMajorMinor() throws Exception {
		assertEquals(RuntimeMetaData.VERSION, RuntimeMetaData.getRuntimeVersion());
		assertTrue(RuntimeMetaData.getRuntimeVersion().startsWith("4.13"));
		java.util.Properties props = new java.util.Properties();
		try (java.io.InputStream in = RuntimeMetaData.class.getResourceAsStream("/META-INF/antlr4-runtime.properties")) {
			assertNotNull(in);
			props.load(in);
		}
		assertEquals(props.getProperty("version"), RuntimeMetaData.VERSION);
		assertEquals("4.13", RuntimeMetaData.getMajorMinorVersion("4.13.2.25-SNAPSHOT"));
	}

	private static ATN buildMatchA() {
		ATN atn = new ATN(org.antlr.v4.runtime.atn.ATNType.LEXER, 1);
		org.antlr.v4.runtime.atn.TokensStartState tokensStart = new org.antlr.v4.runtime.atn.TokensStartState();
		tokensStart.ruleIndex = -1;
		org.antlr.v4.runtime.atn.RuleStartState ruleStart = new org.antlr.v4.runtime.atn.RuleStartState();
		org.antlr.v4.runtime.atn.BasicState mid = new org.antlr.v4.runtime.atn.BasicState();
		org.antlr.v4.runtime.atn.RuleStopState ruleStop = new org.antlr.v4.runtime.atn.RuleStopState();
		ruleStart.ruleIndex = 0;
		mid.ruleIndex = 0;
		ruleStop.ruleIndex = 0;
		ruleStart.stopState = ruleStop;
		atn.addState(tokensStart);
		atn.addState(ruleStart);
		atn.addState(mid);
		atn.addState(ruleStop);
		tokensStart.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(ruleStart));
		ruleStart.addTransition(new org.antlr.v4.runtime.atn.AtomTransition(mid, 'a'));
		mid.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(ruleStop));
		atn.ruleToStartState = new org.antlr.v4.runtime.atn.RuleStartState[] { ruleStart };
		atn.ruleToStopState = new org.antlr.v4.runtime.atn.RuleStopState[] { ruleStop };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new org.antlr.v4.runtime.atn.LexerAction[0];
		atn.defineMode("DEFAULT_MODE", tokensStart);
		atn.clearDFA();
		return atn;
	}
}
