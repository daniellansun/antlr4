/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.LexerAtnTestBuilder;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

/**
 * Exhaustive unit tests for {@link FixedLiteralAnalyzer} and its integration
 * with {@link ATN#getFixedLiteral(int)}.
 */
public class TestFixedLiteralAnalyzer {
	@Test
	public void nonLexerOrIncompleteAtnReturnsEmpty() {
		ATN parserAtn = new ATN(ATNType.PARSER, 10);
		assertSame(FixedLiteralAnalyzer.EMPTY, FixedLiteralAnalyzer.build(parserAtn));
		assertNull(parserAtn.getFixedLiteral(1));

		ATN noStarts = new ATN(ATNType.LEXER, 10);
		noStarts.ruleToTokenType = new int[] { 1 };
		assertSame(FixedLiteralAnalyzer.EMPTY, FixedLiteralAnalyzer.build(noStarts));

		ATN noTypes = new ATN(ATNType.LEXER, 10);
		noTypes.ruleToStartState = new RuleStartState[] { new RuleStartState() };
		assertSame(FixedLiteralAnalyzer.EMPTY, FixedLiteralAnalyzer.build(noTypes));

		// Only fragment (type 0), negative type, or out-of-range type (> 65535)
		LexerAtnTestBuilder onlyExcluded = new LexerAtnTestBuilder();
		onlyExcluded.literal(0, "frag");
		onlyExcluded.literal(-1, "neg");
		onlyExcluded.literal(70000, "huge");
		ATN excludedAtn = onlyExcluded.build();
		assertSame(FixedLiteralAnalyzer.EMPTY, FixedLiteralAnalyzer.build(excludedAtn));
		assertNull(excludedAtn.getFixedLiteral(0));
		assertNull(excludedAtn.getFixedLiteral(-1));
		assertNull(excludedAtn.getFixedLiteral(70000));
	}

	@Test
	public void acceptsValidMultiCharBmpLiteralsAndEscapes() {
		LexerAtnTestBuilder b = new LexerAtnTestBuilder();
		b.literal(1, "if");
		b.literal(2, "public");
		b.literal(3, "==");
		b.literal(4, "\r\n");
		b.literal(5, "'a'\\");
		b.literal(6, "caf\u00E9");
		b.literal(7, "\u4E2D\u6587");
		b.literal(8, "\u0000\uD7FF\uE000\uFFFF");
		// Single-char literal must be excluded (CodePointCharStream already caches ASCII)
		b.literal(9, "x");
		// Empty literal must be excluded
		b.chain(10, new int[0]);
		ATN atn = b.build();

		assertEquals("if", atn.getFixedLiteral(1));
		assertEquals("public", atn.getFixedLiteral(2));
		assertEquals("==", atn.getFixedLiteral(3));
		assertEquals("\r\n", atn.getFixedLiteral(4));
		assertEquals("'a'\\", atn.getFixedLiteral(5));
		assertEquals("caf\u00E9", atn.getFixedLiteral(6));
		assertEquals("\u4E2D\u6587", atn.getFixedLiteral(7));
		assertEquals("\u0000\uD7FF\uE000\uFFFF", atn.getFixedLiteral(8));
		assertNull(atn.getFixedLiteral(9));
		assertNull(atn.getFixedLiteral(10));
		assertNull(atn.getFixedLiteral(99));
		// Cached canonical String identity across calls
		assertSame(atn.getFixedLiteral(2), atn.getFixedLiteral(2));
	}

	@Test
	public void excludesSurrogatesSmpAndEofAtomLabels() {
		LexerAtnTestBuilder b = new LexerAtnTestBuilder();
		b.chain(1, new int[] { 'a', 0xD800 }); // high surrogate start
		b.chain(2, new int[] { 'a', 0xDBFF }); // high surrogate end
		b.chain(3, new int[] { 'a', 0xDC00 }); // low surrogate start
		b.chain(4, new int[] { 'a', 0xDFFF }); // low surrogate end
		b.chain(5, new int[] { 0x10000, 'a' }); // SMP code point
		b.chain(6, new int[] { 0x1F600, 0x1F601 }); // emoji pair
		b.chain(7, new int[] { 'a', IntStream.EOF }); // negative EOF atom
		b.literal(8, "ok");
		ATN atn = b.build();

		for (int t = 1; t <= 7; t++) {
			assertNull("token type " + t + " must be excluded", atn.getFixedLiteral(t));
		}
		assertEquals("ok", atn.getFixedLiteral(8));
	}

	@Test
	public void excludesCaseInsensitiveSetMultiAltLoopAndNonAtomTransitions() {
		LexerAtnTestBuilder b = new LexerAtnTestBuilder();
		// Case-insensitive 'if' -> SetTransition({'I','i'}), SetTransition({'F','f'})
		b.sets(1, IntervalSet.of('I').or(IntervalSet.of('i')), IntervalSet.of('F').or(IntervalSet.of('f')));
		// Multi-alternative rule 'true' | 'false'
		b.alternatives(2, "true", "false");
		// Epsilon cycle
		b.epsilonCycle(3, "a");
		// RangeTransition
		b.withTail(4, "ab", new LexerAtnTestBuilder.TailFactory() {
			@Override public Transition create(ATNState target, int ruleIndex) {
				return new RangeTransition(target, '0', '9');
			}
		});
		// NotSetTransition
		b.withTail(5, "ab", new LexerAtnTestBuilder.TailFactory() {
			@Override public Transition create(ATNState target, int ruleIndex) {
				return new NotSetTransition(target, IntervalSet.of('\n'));
			}
		});
		// WildcardTransition
		b.withTail(6, "ab", new LexerAtnTestBuilder.TailFactory() {
			@Override public Transition create(ATNState target, int ruleIndex) {
				return new WildcardTransition(target);
			}
		});
		// PredicateTransition
		b.withTail(7, "ab", new LexerAtnTestBuilder.TailFactory() {
			@Override public Transition create(ATNState target, int ruleIndex) {
				return new PredicateTransition(target, ruleIndex, 0, false);
			}
		});
		// RuleTransition (fragment call)
		int fragRuleIdx = b.literal(0, "zz");
		final RuleStartState fragStart = new RuleStartState();
		fragStart.ruleIndex = fragRuleIdx;
		b.withTail(8, "ab", new LexerAtnTestBuilder.TailFactory() {
			@Override public Transition create(ATNState target, int ruleIndex) {
				return new RuleTransition(fragStart, fragStart.ruleIndex, 0, target);
			}
		});
		b.literal(9, "valid");
		ATN atn = b.build();

		for (int t = 1; t <= 8; t++) {
			assertNull("token type " + t + " must be excluded", atn.getFixedLiteral(t));
		}
		assertEquals("valid", atn.getFixedLiteral(9));
	}

	@Test
	public void handlesLexerActionsAndTypeAliasingSoundly() {
		LexerAtnTestBuilder b = new LexerAtnTestBuilder();
		// Text-neutral commands preserve fixed literal
		b.literal(1, "ch", new LexerChannelAction(1));
		b.literal(2, "md", new LexerModeAction(1));
		b.literal(3, "pu", new LexerPushModeAction(1));
		b.literal(4, "po", LexerPopModeAction.INSTANCE);
		// Text/control-changing commands disqualify the rule
		b.literal(5, "sk", LexerSkipAction.INSTANCE);
		b.literal(6, "mr", LexerMoreAction.INSTANCE);
		b.literal(7, "cu", new LexerCustomAction(0, 0));
		b.literal(8, "tp", new LexerTypeAction(9)); // also disqualifies target type 9!
		b.literal(9, "target");
		// Wrapped LexerIndexedCustomAction(LexerTypeAction(10)) disqualifies target type 10!
		b.literal(10, "wrappedTarget");
		b.literal(11, "wrapper", new LexerIndexedCustomAction(0, new LexerTypeAction(10)));
		// Type action targeting out-of-range type (> maxType or <= 0) must not crash
		b.literal(12, "oobType", new LexerTypeAction(0));
		b.literal(13, "bigType", new LexerTypeAction(99999));
		// Duplicate ruleToTokenType disqualifies both rules sharing type 14
		b.literal(14, "dupA");
		b.literal(14, "dupB");
		// Invalid actionIndex (-1, >= length, null slot) disqualifies rule
		final int nullSlot = b.action(null);
		b.withTail(15, "ab", new LexerAtnTestBuilder.TailFactory() {
			@Override public Transition create(ATNState target, int ruleIndex) {
				return new ActionTransition(target, ruleIndex, -1, false);
			}
		});
		b.withTail(16, "ab", new LexerAtnTestBuilder.TailFactory() {
			@Override public Transition create(ATNState target, int ruleIndex) {
				return new ActionTransition(target, ruleIndex, 999, false);
			}
		});
		b.withTail(17, "ab", new LexerAtnTestBuilder.TailFactory() {
			@Override public Transition create(ATNState target, int ruleIndex) {
				return new ActionTransition(target, ruleIndex, nullSlot, false);
			}
		});
		ATN atn = b.build();

		assertEquals("ch", atn.getFixedLiteral(1));
		assertEquals("md", atn.getFixedLiteral(2));
		assertEquals("pu", atn.getFixedLiteral(3));
		assertEquals("po", atn.getFixedLiteral(4));
		for (int t = 5; t <= 17; t++) {
			assertNull("token type " + t + " must be excluded", atn.getFixedLiteral(t));
		}

		// Null lexerActions array with an ActionTransition disqualifies cleanly
		LexerAtnTestBuilder noAct = new LexerAtnTestBuilder().withoutActionTable();
		noAct.withTail(1, "ab", new LexerAtnTestBuilder.TailFactory() {
			@Override public Transition create(ATNState target, int ruleIndex) {
				return new ActionTransition(target, ruleIndex, 0, false);
			}
		});
		assertSame(FixedLiteralAnalyzer.EMPTY, FixedLiteralAnalyzer.build(noAct.build()));
	}

	@Test
	public void handlesCorruptAndOptimizedAtnEdgesAndInvalidation() {
		LexerAtnTestBuilder b = new LexerAtnTestBuilder();
		b.literal(1, "ab");
		b.literal(2, "cd");
		// Rule with type > 65535 ignored alongside valid rules
		b.literal(70000, "ignored");
		ATN atn = b.build();

		// Null start slot skipped cleanly
		atn.ruleToStartState[1] = null;
		assertEquals("ab", atn.getFixedLiteral(1));
		assertNull(atn.getFixedLiteral(2));

		// Optimized transition mutation invalidates cached fixedLiterals
		RuleStartState start0 = atn.ruleToStartState[0];
		BasicState mid = new BasicState();
		mid.ruleIndex = 0;
		atn.addState(mid);
		// Replace optimized transition with a SetTransition -> must invalidate to null
		start0.addOptimizedTransition(new SetTransition(mid, IntervalSet.of('a', 'b')));
		assertNull(atn.getFixedLiteral(1));

		// Dead-end state (0 transitions), null target state, and wrong RuleStopState
		RuleStartState dead = new RuleStartState();
		BasicState sink = new BasicState();
		dead.addTransition(new AtomTransition(sink, 'a'));
		assertNull(FixedLiteralAnalyzer.literalOfRule(dead, null, 10));

		RuleStartState wrongStopStart = new RuleStartState();
		RuleStopState expectedStop = new RuleStopState();
		RuleStopState otherStop = new RuleStopState();
		wrongStopStart.stopState = expectedStop;
		BasicState s1 = new BasicState();
		wrongStopStart.addTransition(new AtomTransition(s1, 'a'));
		s1.addTransition(new AtomTransition(otherStop, 'b'));
		assertNull(FixedLiteralAnalyzer.literalOfRule(wrongStopStart, null, 10));

		// stopState == null still succeeds when reaching a RuleStopState
		wrongStopStart.stopState = null;
		assertEquals("ab", FixedLiteralAnalyzer.literalOfRule(wrongStopStart, null, 10));

		// Null transition target defensively returns null
		RuleStartState nullTargetStart = new RuleStartState();
		Transition broken = new AtomTransition(sink, 'a');
		broken.target = null;
		nullTargetStart.addTransition(broken);
		assertNull(FixedLiteralAnalyzer.literalOfRule(nullTargetStart, null, 10));
	}
}
