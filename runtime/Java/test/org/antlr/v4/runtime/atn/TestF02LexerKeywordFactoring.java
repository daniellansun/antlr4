/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CodePointBuffer;
import org.antlr.v4.runtime.CodePointCharStream;
import org.antlr.v4.runtime.CommonTokenFactory;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.UnbufferedCharStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Comprehensive soundness, parity, and edge-case test suite for {@code F02-KW}
 * ({@link LexerKeywordAnalyzer}, {@link LexerKeywordRuleSim},
 * {@link LexerKeywordTable}, and all five lexer execution tiers).
 */
public class TestF02LexerKeywordFactoring {

	private static final String[] JAVA_SINGLE_KEYWORDS = {
		"abstract", "assert", "boolean", "break", "byte", "case", "catch", "char",
		"class", "const", "continue", "default", "do", "double", "else", "enum",
		"extends", "final", "finally", "float", "for", "goto", "if", "implements",
		"import", "instanceof", "int", "interface", "long", "native", "new",
		"package", "private", "protected", "public", "return", "short", "static",
		"strictfp", "super", "switch", "synchronized", "this", "throw", "throws",
		"transient", "try", "void", "volatile", "while", "null"
	};

	private static final class TestLexer extends Lexer {
		private final ATN atn;
		private final String[] ruleNames;
		private final boolean unicodeJavaIdPred;

		TestLexer(ATN atn, CharStream input, boolean unicodeJavaIdPred) {
			super(input);
			this.atn = atn;
			this.unicodeJavaIdPred = unicodeJavaIdPred;
			this.ruleNames = new String[atn.ruleToTokenType.length];
			for (int i = 0; i < ruleNames.length; i++) {
				ruleNames[i] = "R" + i;
			}
			this._interp = new LexerATNSimulator(this, atn);
		}

		@Override
		public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) {
			if (unicodeJavaIdPred) {
				int cp = _input.LA(-1);
				return predIndex == 0 ? Character.isJavaIdentifierStart(cp) : Character.isJavaIdentifierPart(cp);
			}
			return true;
		}

		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public String getGrammarFileName() { return "F02Test.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	static <T extends ATNState> T add(ATN atn, T s, int ruleIdx) {
		s.ruleIndex = ruleIdx;
		atn.addState(s);
		return s;
	}

	static RuleStartState initRule(ATN atn, int ruleIdx, int tokenType) {
		RuleStartState start = add(atn, new RuleStartState(), ruleIdx);
		RuleStopState stop = add(atn, new RuleStopState(), ruleIdx);
		start.stopState = stop;
		atn.ruleToStartState[ruleIdx] = start;
		atn.ruleToStopState[ruleIdx] = stop;
		atn.ruleToTokenType[ruleIdx] = tokenType;
		return start;
	}

	private static void wireLiteralAlts(ATN atn, RuleStartState start, int ruleIdx, String... lits) {
		if (lits.length == 1) {
			ATNState cur = start;
			String w = lits[0];
			for (int i = 0; i < w.length(); i++) {
				BasicState next = add(atn, new BasicState(), ruleIdx);
				cur.addTransition(new AtomTransition(next, w.charAt(i)));
				cur = next;
			}
			cur.addTransition(new EpsilonTransition(start.stopState));
			return;
		}
		BasicBlockStartState blk = add(atn, new BasicBlockStartState(), ruleIdx);
		BlockEndState end = add(atn, new BlockEndState(), ruleIdx);
		blk.endState = end;
		end.startState = blk;
		start.addTransition(new EpsilonTransition(blk));
		for (String w : lits) {
			BasicState cur = add(atn, new BasicState(), ruleIdx);
			blk.addTransition(new EpsilonTransition(cur));
			for (int i = 0; i < w.length(); i++) {
				BasicState next = add(atn, new BasicState(), ruleIdx);
				cur.addTransition(new AtomTransition(next, w.charAt(i)));
				cur = next;
			}
			cur.addTransition(new EpsilonTransition(end));
		}
		end.addTransition(new EpsilonTransition(start.stopState));
	}

	static void addLiteralRule(ATN atn, TokensStartState mode, int ruleIdx, int tokenType, String... lits) {
		RuleStartState start = initRule(atn, ruleIdx, tokenType);
		wireLiteralAlts(atn, start, ruleIdx, lits);
		mode.addTransition(new EpsilonTransition(start));
	}

	static void addPlusSetRule(ATN atn, TokensStartState mode, int ruleIdx, int tokenType,
							   IntervalSet set, int actionIdx)
	{
		RuleStartState start = initRule(atn, ruleIdx, tokenType);
		PlusBlockStartState blk = add(atn, new PlusBlockStartState(), ruleIdx);
		BlockEndState end = add(atn, new BlockEndState(), ruleIdx);
		PlusLoopbackState loop = add(atn, new PlusLoopbackState(), ruleIdx);
		blk.loopBackState = loop;
		blk.endState = end;
		end.startState = blk;
		BasicState body = add(atn, new BasicState(), ruleIdx);
		BasicState after = add(atn, new BasicState(), ruleIdx);
		start.addTransition(new EpsilonTransition(blk));
		blk.addTransition(new EpsilonTransition(body));
		body.addTransition(new SetTransition(after, set));
		after.addTransition(new EpsilonTransition(end));
		end.addTransition(new EpsilonTransition(loop));
		loop.addTransition(new EpsilonTransition(blk));
		if (actionIdx >= 0) {
			BasicState preAct = add(atn, new BasicState(), ruleIdx);
			loop.addTransition(new EpsilonTransition(preAct));
			preAct.addTransition(new ActionTransition(start.stopState, ruleIdx, actionIdx, false));
		}
		else {
			loop.addTransition(new EpsilonTransition(start.stopState));
		}
		mode.addTransition(new EpsilonTransition(start));
	}

	/**
	 * Builds a full Java-shaped lexer ATN: 51 single-literal keywords,
	 * {@code BooleanLiteral : 'true' | 'false'}, punctuation, numbers,
	 * {@code Identifier : JavaLetter JavaLetterOrDigit*} with Unicode-predicated
	 * non-ASCII fragment branches (matching {@code Java.g4}), {@code WS -> skip},
	 * and a catch-all single-char {@code OTHER : .} rule after WS so non-ID
	 * punctuation like {@code '。'} produces a clean token.
	 */
	private static ATN buildJavaShapedAtn() {
		// Rules: 51 single kw + BooleanLiteral (1) + LPAREN/RPAREN/SEMI/EQ (4) + INT (1)
		// + Identifier (1) + WS (1) + OTHER (1) + 2 fragments (JavaLetter, JavaLetterOrDigit)
		int nSingle = JAVA_SINGLE_KEYWORDS.length;
		int boolRule = nSingle;
		int punctBase = boolRule + 1;
		int intRule = punctBase + 4;
		int idRule = intRule + 1;
		int wsRule = idRule + 1;
		int otherRule = wsRule + 1;
		int fragLetter = otherRule + 1;
		int fragPart = fragLetter + 1;
		int totalRules = fragPart + 1;

		ATN atn = new ATN(ATNType.LEXER, totalRules + 4);
		atn.ruleToStartState = new RuleStartState[totalRules];
		atn.ruleToStopState = new RuleStopState[totalRules];
		atn.ruleToTokenType = new int[totalRules];
		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		TokensStartState mode0 = add(atn, new TokensStartState(), -1);
		atn.defineMode("DEFAULT_MODE", mode0);

		for (int i = 0; i < nSingle; i++) {
			addLiteralRule(atn, mode0, i, i + 1, JAVA_SINGLE_KEYWORDS[i]);
		}
		addLiteralRule(atn, mode0, boolRule, boolRule + 1, "true", "false");
		addLiteralRule(atn, mode0, punctBase, punctBase + 1, "(");
		addLiteralRule(atn, mode0, punctBase + 1, punctBase + 2, ")");
		addLiteralRule(atn, mode0, punctBase + 2, punctBase + 3, ";");
		addLiteralRule(atn, mode0, punctBase + 3, punctBase + 4, "=");

		IntervalSet digits = IntervalSet.of('0', '9');
		addPlusSetRule(atn, mode0, intRule, intRule + 1, digits, -1);

		// Fragment JavaLetter: [a-zA-Z$_] | ~[\u0000-\u007F] {isJavaIdentifierStart}?
		RuleStartState letterStart = initRule(atn, fragLetter, 0);
		BasicBlockStartState letterBlk = add(atn, new BasicBlockStartState(), fragLetter);
		BlockEndState letterEnd = add(atn, new BlockEndState(), fragLetter);
		letterBlk.endState = letterEnd;
		letterEnd.startState = letterBlk;
		letterStart.addTransition(new EpsilonTransition(letterBlk));

		IntervalSet asciiStart = new IntervalSet();
		asciiStart.add('a', 'z');
		asciiStart.add('A', 'Z');
		asciiStart.add('$');
		asciiStart.add('_');
		BasicState l1a = add(atn, new BasicState(), fragLetter);
		BasicState l1b = add(atn, new BasicState(), fragLetter);
		letterBlk.addTransition(new EpsilonTransition(l1a));
		l1a.addTransition(new SetTransition(l1b, asciiStart));
		l1b.addTransition(new EpsilonTransition(letterEnd));

		BasicState l2a = add(atn, new BasicState(), fragLetter);
		BasicState l2b = add(atn, new BasicState(), fragLetter);
		BasicState l2c = add(atn, new BasicState(), fragLetter);
		letterBlk.addTransition(new EpsilonTransition(l2a));
		l2a.addTransition(new NotSetTransition(l2b, IntervalSet.of(0, 0x7F)));
		l2b.addTransition(new PredicateTransition(l2c, fragLetter, 0, false));
		l2c.addTransition(new EpsilonTransition(letterEnd));
		letterEnd.addTransition(new EpsilonTransition(letterStart.stopState));

		// Fragment JavaLetterOrDigit: [a-zA-Z0-9$_] | ~[\u0000-\u007F] {isJavaIdentifierPart}?
		RuleStartState partStart = initRule(atn, fragPart, 0);
		BasicBlockStartState partBlk = add(atn, new BasicBlockStartState(), fragPart);
		BlockEndState partEnd = add(atn, new BlockEndState(), fragPart);
		partBlk.endState = partEnd;
		partEnd.startState = partBlk;
		partStart.addTransition(new EpsilonTransition(partBlk));

		IntervalSet asciiPart = new IntervalSet(asciiStart);
		asciiPart.add('0', '9');
		BasicState p1a = add(atn, new BasicState(), fragPart);
		BasicState p1b = add(atn, new BasicState(), fragPart);
		partBlk.addTransition(new EpsilonTransition(p1a));
		p1a.addTransition(new SetTransition(p1b, asciiPart));
		p1b.addTransition(new EpsilonTransition(partEnd));

		BasicState p2a = add(atn, new BasicState(), fragPart);
		BasicState p2b = add(atn, new BasicState(), fragPart);
		BasicState p2c = add(atn, new BasicState(), fragPart);
		partBlk.addTransition(new EpsilonTransition(p2a));
		p2a.addTransition(new NotSetTransition(p2b, IntervalSet.of(0, 0x7F)));
		p2b.addTransition(new PredicateTransition(p2c, fragPart, 1, false));
		p2c.addTransition(new EpsilonTransition(partEnd));
		partEnd.addTransition(new EpsilonTransition(partStart.stopState));

		// Identifier: JavaLetter JavaLetterOrDigit*
		RuleStartState idStart = initRule(atn, idRule, idRule + 1);
		StarLoopEntryState starEntry = add(atn, new StarLoopEntryState(), idRule);
		StarBlockStartState starBlk = add(atn, new StarBlockStartState(), idRule);
		BlockEndState starEnd = add(atn, new BlockEndState(), idRule);
		StarLoopbackState starBack = add(atn, new StarLoopbackState(), idRule);
		starEntry.loopBackState = starBack;
		starBlk.endState = starEnd;
		starEnd.startState = starBlk;
		BasicState afterPart = add(atn, new BasicState(), idRule);

		idStart.addTransition(new RuleTransition(letterStart, fragLetter, 0, starEntry));
		starEntry.addTransition(new EpsilonTransition(starBlk));
		starEntry.addTransition(new EpsilonTransition(idStart.stopState));
		starBlk.addTransition(new RuleTransition(partStart, fragPart, 0, afterPart));
		afterPart.addTransition(new EpsilonTransition(starEnd));
		starEnd.addTransition(new EpsilonTransition(starBack));
		starBack.addTransition(new EpsilonTransition(starEntry));
		mode0.addTransition(new EpsilonTransition(idStart));

		// WS: [ \t\r\n]+ -> skip
		IntervalSet ws = new IntervalSet();
		ws.add(' '); ws.add('\t'); ws.add('\r'); ws.add('\n');
		addPlusSetRule(atn, mode0, wsRule, wsRule + 1, ws, 0);

		// OTHER: . (1-char catch-all after Identifier & WS)
		RuleStartState otherStart = initRule(atn, otherRule, otherRule + 1);
		BasicState otherMid = add(atn, new BasicState(), otherRule);
		otherStart.addTransition(new WildcardTransition(otherMid));
		otherMid.addTransition(new EpsilonTransition(otherStart.stopState));
		mode0.addTransition(new EpsilonTransition(otherStart));

		atn.clearDFA();
		return atn;
	}

	private static String collectTokensDigest(ATN atn, CharStream cs, boolean unicodePred, boolean useBatch,
											  boolean useFrontier, boolean forceOracleNoKeywords) throws Exception
	{
		if (forceOracleNoKeywords) {
			// Force NO_KEYWORD_TABLE into registry on a fresh copy so baseline oracle runs without F02-KW.
			AtnOptRegistry reg = atn.getOptRegistry();
			assertSame(AtnOptRegistry.NO_KEYWORD_TABLE, reg.publishKeywordTable(0, null));
			atn.clearDFA();
		}
		TestLexer lex = new TestLexer(atn, cs, unicodePred);
		if (cs instanceof UnbufferedCharStream) {
			lex.setTokenFactory(new CommonTokenFactory(true));
		}
		List<Token> tokens = new ArrayList<Token>();
		if (useBatch) {
			CommonTokenStream cts = new CommonTokenStream(lex);
			cts.fill();
			for (int i = 0; i < cts.size(); i++) {
				tokens.add(cts.get(i));
			}
		}
		else if (useFrontier) {
			CommonTokenStream cts = new CommonTokenStream(lex);
			while (true) {
				Token t = cts.LT(1);
				tokens.add(t);
				if (t.getType() == Token.EOF) {
					break;
				}
				cts.consume();
			}
		}
		else {
			while (true) {
				Token t = lex.nextToken();
				tokens.add(t);
				if (t.getType() == Token.EOF) {
					break;
				}
			}
		}
		StringBuilder sb = new StringBuilder();
		for (Token tok : tokens) {
			sb.append(tok.getType()).append(':')
				.append(tok.getStartIndex()).append(':')
				.append(tok.getStopIndex()).append(':')
				.append(tok.getLine()).append(':')
				.append(tok.getCharPositionInLine()).append(':')
				.append(tok.getType() == Token.EOF ? "<EOF>" : tok.getText()).append('\n');
		}
		MessageDigest md = MessageDigest.getInstance("SHA-256");
		byte[] digest = md.digest(sb.toString().getBytes(StandardCharsets.UTF_8));
		StringBuilder hex = new StringBuilder(digest.length * 2);
		for (byte b : digest) {
			hex.append(Character.forDigit((b >>> 4) & 0xF, 16));
			hex.append(Character.forDigit(b & 0xF, 16));
		}
		return hex.toString();
	}

	private static CodePointCharStream fromLatin1Bytes(String s) {
		return CodePointCharStream.fromBuffer(
			CodePointBuffer.withBytes(ByteBuffer.wrap(s.getBytes(StandardCharsets.ISO_8859_1))));
	}

	private static CodePointCharStream fromCharArray(String s) {
		return CodePointCharStream.fromBuffer(CodePointBuffer.withChars(CharBuffer.wrap(s.toCharArray())));
	}

	private static CodePointCharStream fromIntCodePoints(String s) {
		int[] cps = new int[s.codePointCount(0, s.length())];
		for (int i = 0, idx = 0; i < s.length(); ) {
			int cp = s.codePointAt(i);
			cps[idx++] = cp;
			i += Character.charCount(cp);
		}
		return CodePointCharStream.fromBuffer(CodePointBuffer.withInts(IntBuffer.wrap(cps)));
	}

	@Test
	public void testJavaShaped53KeywordsBooleanLiteralAndAll5ExecutionTiersParity() throws Exception {
		ATN oracleAtn = buildJavaShapedAtn();
		ATN optAtn = buildJavaShapedAtn();

		LexerKeywordTable kw = LexerKeywordTable.get(optAtn, 0);
		assertNotNull("Java-shaped lexer must build LexerKeywordTable", kw);
		// 51 single keywords + 'true' + 'false' = 53 literals
		assertEquals(53, kw.getKeywordCount());
		int idType = kw.getIdentifierType();
		int boolType = JAVA_SINGLE_KEYWORDS.length + 1;
		assertEquals(boolType, kw.classify("true", 0, 4));
		assertEquals(boolType, kw.classify("false", 0, 5));
		assertEquals(idType, kw.classify("true1", 0, 5));
		assertEquals(idType, kw.classify("True", 0, 4));
		assertEquals(idType, kw.classify("if\u00e9", 0, 3));

		// Build a corpus exercising ALL 53 keywords, identifiers of all letters, Unicode 'ifé' vs 'if。', and loops
		StringBuilder sb = new StringBuilder();
		for (String k : JAVA_SINGLE_KEYWORDS) {
			sb.append(k).append(' ').append(k).append("Var ");
		}
		for (char c = 'a'; c <= 'z'; c++) {
			sb.append(c).append("Id ");
		}
		for (char c = 'A'; c <= 'Z'; c++) {
			sb.append(c).append("Id ");
		}
		sb.append("true false true_1 false2 nullValue MyClass _helper $dollar synchronized volatile ");
		sb.append("if\u00e9 if\u3002if cl\u00e0ss \u00e9if if(x = 42); return true;\n");
		String unit = sb.toString();
		StringBuilder big = new StringBuilder(unit.length() * 12);
		for (int i = 0; i < 12; i++) {
			big.append(unit);
		}
		String corpus = big.toString();

		String oracleHash = collectTokensDigest(oracleAtn, CharStreams.fromString(corpus), true, false, false, true);

		// Tier 1: FlatLexerTable (CommonTokenStream.fill on String)
		assertEquals("Tier 1 Flat String parity",
			oracleHash, collectTokensDigest(optAtn, CharStreams.fromString(corpus), true, true, false, false));
		// Tier 3: CodePointFrontierScanner (on-demand CommonTokenStream.LT/consume on String)
		assertEquals("Tier 3 Frontier String parity",
			oracleHash, collectTokensDigest(optAtn, CharStreams.fromString(corpus), true, false, true, false));
		// Tier 4a: CodePointLexerRunner.execString (nextToken on String)
		assertEquals("Tier 4a Runner String parity",
			oracleHash, collectTokensDigest(optAtn, CharStreams.fromString(corpus), true, false, false, false));
		// Tier 4b: CodePointLexerRunner.execBuffered 16-bit char[]
		assertEquals("Tier 4b Runner char[] parity",
			oracleHash, collectTokensDigest(optAtn, fromCharArray(corpus), true, false, false, false));
		// Tier 4c: CodePointLexerRunner.execBuffered 32-bit int[]
		assertEquals("Tier 4c Runner int[] parity",
			oracleHash, collectTokensDigest(optAtn, fromIntCodePoints(corpus), true, false, false, false));
		// Tier 5: LexerATNSimulator.failOrAccept via UnbufferedCharStream
		assertEquals("Tier 5 UnbufferedCharStream parity",
			oracleHash, collectTokensDigest(optAtn, new UnbufferedCharStream(new StringReader(corpus)), true, false, false, false));

		// Also verify 8-bit Latin-1 corpus (includes 'ifé' = 0xE9!) across FlatLexerByteScanner & Runner 8-bit
		String latin1Corpus = corpus.replace('\u3002', ';');
		String latin1Oracle = collectTokensDigest(buildJavaShapedAtn(), fromLatin1Bytes(latin1Corpus), true, false, false, true);
		assertEquals("Tier 2 Flat byte[] parity (with ifé)",
			latin1Oracle, collectTokensDigest(optAtn, fromLatin1Bytes(latin1Corpus), true, true, false, false));
		assertEquals("Tier 4d Runner byte[] parity (with ifé)",
			latin1Oracle, collectTokensDigest(optAtn, fromLatin1Bytes(latin1Corpus), true, false, false, false));

		// Verify DFA state reduction & unified identifier target for ALL 54 ASCII identifier-start chars!
		DFA optDfa = optAtn.modeToDFA[0];
		DFA oracleDfa = oracleAtn.modeToDFA[0];
		assertTrue("F02-KW must dramatically reduce mode DFA states: opt=" + optDfa.states.size()
			+ " vs oracle=" + oracleDfa.states.size(), optDfa.states.size() * 2 < oracleDfa.states.size());
		DFAState ds0 = optDfa.s0.get();
		assertNotNull(ds0);
		DFAState idState = ds0.getLexerTarget('a');
		assertNotNull(idState);
		assertEquals(idType, idState.getPrediction());
		for (int c = 'a'; c <= 'z'; c++) {
			assertSame("Letter '" + (char) c + "' must share single Identifier DFA state", idState, ds0.getLexerTarget(c));
		}
		for (int c = 'A'; c <= 'Z'; c++) {
			assertSame("Letter '" + (char) c + "' must share single Identifier DFA state", idState, ds0.getLexerTarget(c));
		}
		assertSame(idState, ds0.getLexerTarget('$'));
		assertSame(idState, ds0.getLexerTarget('_'));
	}

	private static final String[] FILLER_Z_KEYWORDS = {
		"zaa", "zab", "zac", "zad", "zae", "zaf", "zag", "zah", "zai", "zaj", "zak", "zal"
	};

	@Test
	public void testMinimumKeywordThresholdExclusion() {
		// 1. GroovyLike-shaped 6 keywords -> below MIN_FACTORED_KEYWORDS (12) -> null via default get(), non-null with min=1
		ATN g6 = buildNKeywordAtn(6, false);
		assertNull("6-keyword lexer must skip F02-KW under default threshold", LexerKeywordTable.get(g6, 0));
		LexerKeywordTable g6Min1 = LexerKeywordAnalyzer.analyze(g6, 0, 1);
		assertNotNull("6-keyword lexer is structurally eligible when minKeywords=1", g6Min1);
		assertEquals(6, g6Min1.getKeywordCount());

		// 2. Boundary: 11 distinct keywords -> null; 12 distinct keywords -> accepted!
		ATN g11 = buildNKeywordAtn(11, false);
		assertNull("11-keyword lexer must be below MIN_FACTORED_KEYWORDS=12", LexerKeywordTable.get(g11, 0));
		ATN g12 = buildNKeywordAtn(12, false);
		LexerKeywordTable tbl12 = LexerKeywordTable.get(g12, 0);
		assertNotNull("12-keyword lexer must be accepted at MIN_FACTORED_KEYWORDS=12", tbl12);
		assertEquals(12, tbl12.getKeywordCount());

		// 3. 12 raw keyword rules that deduplicate down to 11 distinct literals -> rejected in buildTable!
		ATN gDup11 = buildNKeywordAtn(12, true);
		assertNull("12 rules deduplicating to 11 distinct keywords must be rejected", LexerKeywordTable.get(gDup11, 0));
	}

	private static ATN buildNKeywordAtn(int count, boolean duplicateLast) {
		ATN atn = new ATN(ATNType.LEXER, count + 4);
		atn.ruleToStartState = new RuleStartState[count + 1];
		atn.ruleToStopState = new RuleStopState[count + 1];
		atn.ruleToTokenType = new int[count + 1];
		TokensStartState m0 = add(atn, new TokensStartState(), -1);
		atn.defineMode("DEFAULT_MODE", m0);
		for (int i = 0; i < count; i++) {
			String lit = (duplicateLast && i == count - 1) ? FILLER_Z_KEYWORDS[0] : FILLER_Z_KEYWORDS[i];
			addLiteralRule(atn, m0, i, i + 1, lit);
		}
		addPlusSetRule(atn, m0, count, count + 1, IntervalSet.of('a', 'z'), -1);
		atn.clearDFA();
		return atn;
	}

	@Test
	public void testDuplicateKeywordLowestRuleIndexDedupAndFixedPointRejection() throws Exception {
		// K0: 'true' (type 1), K1: 'true'|'false' (type 2), K2: 'if'|'if' (type 3), K3: 10 filler keywords (type 4), ID: [a-z]+ (type 5)
		ATN atn = buildDupTestAtn();

		LexerKeywordTable kw = LexerKeywordTable.get(atn, 0);
		assertNotNull(kw);
		assertEquals(13, kw.getKeywordCount());
		assertEquals("Duplicate 'true' must resolve to lowest ruleIndex (type 1)", 1, kw.classify("true", 0, 4));
		assertEquals(2, kw.classify("false", 0, 5));
		assertEquals(3, kw.classify("if", 0, 2));

		String s = "true false if truth";
		assertEquals(
			collectTokensDigest(atn, CharStreams.fromString(s), false, true, false, false),
			collectTokensDigest(buildDupTestAtn(), CharStreams.fromString(s), false, false, false, true));

		// Fixed-point test: K0='if' (type 1), K1='if'|'123' (type 2, NOT in ID!), K2='else' + 11 z-fillers (type 3), ID=[a-z]+ (type 4)
		// Because K1 fails containment ('123' not in ID), K1 stays non-factored, so K0 ('if') MUST also be rejected!
		ATN fp = new ATN(ATNType.LEXER, 10);
		fp.ruleToStartState = new RuleStartState[6];
		fp.ruleToStopState = new RuleStopState[6];
		fp.ruleToTokenType = new int[6];
		fp.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		TokensStartState fm0 = add(fp, new TokensStartState(), -1);
		fp.defineMode("DEFAULT_MODE", fm0);
		addLiteralRule(fp, fm0, 0, 1, "if");
		addLiteralRule(fp, fm0, 1, 2, "if", "123");
		addLiteralRule(fp, fm0, 2, 3, "else");
		addLiteralRule(fp, fm0, 3, 6, FILLER_Z_KEYWORDS);
		addPlusSetRule(fp, fm0, 4, 4, IntervalSet.of('a', 'z'), -1);
		addPlusSetRule(fp, fm0, 5, 5, IntervalSet.of(' '), 0);
		fp.clearDFA();

		LexerKeywordTable fpKw = LexerKeywordTable.get(fp, 0);
		assertNotNull(fpKw);
		assertEquals("Only 'else' + 12 fillers survive fixed-point rejection", 13, fpKw.getKeywordCount());
		assertFalse("K0 ('if') must NOT be suppressed", fpKw.isSuppressedAlt(0));
		assertFalse("K1 ('if'|'123') must NOT be suppressed", fpKw.isSuppressedAlt(1));
		assertTrue("K2 ('else') MUST be suppressed", fpKw.isSuppressedAlt(2));

		TestLexer lex = new TestLexer(fp, CharStreams.fromString("if 123 else foo"), false);
		assertEquals(1, lex.nextToken().getType()); // K0 wins over K1!
		assertEquals(2, lex.nextToken().getType()); // K1 matches 123!
		assertEquals(3, lex.nextToken().getType()); // K2 via keyword table!
		assertEquals(4, lex.nextToken().getType()); // ID
	}

	private static ATN buildDupTestAtn() {
		ATN atn = new ATN(ATNType.LEXER, 10);
		atn.ruleToStartState = new RuleStartState[6];
		atn.ruleToStopState = new RuleStopState[6];
		atn.ruleToTokenType = new int[6];
		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		TokensStartState m0 = add(atn, new TokensStartState(), -1);
		atn.defineMode("DEFAULT_MODE", m0);
		addLiteralRule(atn, m0, 0, 1, "true");
		addLiteralRule(atn, m0, 1, 2, "true", "false");
		addLiteralRule(atn, m0, 2, 3, "if", "if");
		addLiteralRule(atn, m0, 3, 6, Arrays.copyOf(FILLER_Z_KEYWORDS, 10));
		addPlusSetRule(atn, m0, 4, 4, IntervalSet.of('a', 'z'), -1);
		addPlusSetRule(atn, m0, 5, 5, IntervalSet.of(' '), 0);
		atn.clearDFA();
		return atn;
	}

	@Test
	public void testRuleAfterIdentifierMaximalMunchExclusion() {
		// IF: 'if', DEF: 'def', ELSE: 'else', END: 'end', WHILE: 'while', FILLER: 12 z-kw, ID: [a-z]+,
		// IF_DASH: 'if-' [a-z]+, HEX: [a-f0-9]+, END_EOF: 'end' EOF, EXACT_WHILE: 'while' (no continuations)
		ATN atn = new ATN(ATNType.LEXER, 16);
		atn.ruleToStartState = new RuleStartState[12];
		atn.ruleToStopState = new RuleStopState[12];
		atn.ruleToTokenType = new int[12];
		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		TokensStartState m0 = add(atn, new TokensStartState(), -1);
		atn.defineMode("DEFAULT_MODE", m0);

		addLiteralRule(atn, m0, 0, 1, "if");
		addLiteralRule(atn, m0, 1, 2, "def");
		addLiteralRule(atn, m0, 2, 3, "else");
		addLiteralRule(atn, m0, 3, 4, "end");
		addLiteralRule(atn, m0, 4, 5, "while");
		addLiteralRule(atn, m0, 5, 12, FILLER_Z_KEYWORDS);
		addPlusSetRule(atn, m0, 6, 6, IntervalSet.of('a', 'z'), -1); // ID

		// Rule 7 (R > I): IF_DASH : 'if-' [a-z]+
		RuleStartState ifDash = initRule(atn, 7, 7);
		BasicState d1 = add(atn, new BasicState(), 7);
		BasicState d2 = add(atn, new BasicState(), 7);
		BasicState d3 = add(atn, new BasicState(), 7);
		ifDash.addTransition(new AtomTransition(d1, 'i'));
		d1.addTransition(new AtomTransition(d2, 'f'));
		d2.addTransition(new AtomTransition(d3, '-'));
		d3.addTransition(new RangeTransition(ifDash.stopState, 'a', 'z'));
		m0.addTransition(new EpsilonTransition(ifDash));

		// Rule 8 (R > I): HEX : [a-f0-9]+  ('def' is strict prefix -> excludes DEF!)
		IntervalSet hexSet = IntervalSet.of('a', 'f');
		hexSet.add('0', '9');
		addPlusSetRule(atn, m0, 8, 8, hexSet, -1);

		// Rule 9 (R > I): END_EOF : 'end' EOF  ('end' has EOF outgoing transition -> excludes END!)
		RuleStartState endEof = initRule(atn, 9, 9);
		BasicState e1 = add(atn, new BasicState(), 9);
		BasicState e2 = add(atn, new BasicState(), 9);
		BasicState e3 = add(atn, new BasicState(), 9);
		endEof.addTransition(new AtomTransition(e1, 'e'));
		e1.addTransition(new AtomTransition(e2, 'n'));
		e2.addTransition(new AtomTransition(e3, 'd'));
		e3.addTransition(new AtomTransition(endEof.stopState, IntStream.EOF));
		m0.addTransition(new EpsilonTransition(endEof));

		// Rule 10 (R > I): EXACT_WHILE : 'while' (zero outgoing transitions after 'while' -> does NOT exclude WHILE!)
		addLiteralRule(atn, m0, 10, 10, "while");
		addPlusSetRule(atn, m0, 11, 11, IntervalSet.of(' '), 0);
		atn.clearDFA();

		LexerKeywordTable kw = LexerKeywordTable.get(atn, 0);
		assertNotNull(kw);
		assertFalse("IF must be excluded by R>I IF_DASH", kw.isSuppressedAlt(0));
		assertFalse("DEF must be excluded by R>I HEX", kw.isSuppressedAlt(1));
		assertFalse("ELSE shares prefix 'e' with non-factored END (fixed-point)", kw.isSuppressedAlt(2));
		assertFalse("END must be excluded by R>I END_EOF", kw.isSuppressedAlt(3));
		assertTrue("WHILE has no strict continuation in R>I and MUST be factored", kw.isSuppressedAlt(4));
		assertEquals(13, kw.getKeywordCount());

		TestLexer lex = new TestLexer(atn, CharStreams.fromString("if if-a def def9 else while end"), false);
		assertEquals(1, lex.nextToken().getType()); // if
		assertEquals(7, lex.nextToken().getType()); // if-a
		assertEquals(2, lex.nextToken().getType()); // def
		assertEquals(8, lex.nextToken().getType()); // def9
		assertEquals(3, lex.nextToken().getType()); // else
		assertEquals(5, lex.nextToken().getType()); // while
		assertEquals(9, lex.nextToken().getType()); // end at EOF matches END_EOF!
	}

	@Test
	public void testRawStringPrefixBeforeIdentifierExclusion() {
		// RAW_STR: 'r"' [a-z]* '"', RETURN: 'return', IF: 'if', FILLER: 12 z-kw, ID: [a-z]+
		ATN atn = new ATN(ATNType.LEXER, 10);
		atn.ruleToStartState = new RuleStartState[6];
		atn.ruleToStopState = new RuleStopState[6];
		atn.ruleToTokenType = new int[6];
		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		TokensStartState m0 = add(atn, new TokensStartState(), -1);
		atn.defineMode("DEFAULT_MODE", m0);

		RuleStartState raw = initRule(atn, 0, 1);
		BasicState r1 = add(atn, new BasicState(), 0);
		BasicState r2 = add(atn, new BasicState(), 0);
		BasicState r3 = add(atn, new BasicState(), 0);
		raw.addTransition(new AtomTransition(r1, 'r'));
		r1.addTransition(new AtomTransition(r2, '"'));
		r2.addTransition(new RangeTransition(r3, 'a', 'z'));
		r3.addTransition(new AtomTransition(raw.stopState, '"'));
		m0.addTransition(new EpsilonTransition(raw));

		addLiteralRule(atn, m0, 1, 2, "return");
		addLiteralRule(atn, m0, 2, 3, "if");
		addLiteralRule(atn, m0, 3, 6, FILLER_Z_KEYWORDS);
		addPlusSetRule(atn, m0, 4, 4, IntervalSet.of('a', 'z'), -1);
		addPlusSetRule(atn, m0, 5, 5, IntervalSet.of(' '), 0);
		atn.clearDFA();

		LexerKeywordTable kw = LexerKeywordTable.get(atn, 0);
		assertNotNull(kw);
		assertFalse("'return' shares prefix 'r' with RAW_STR and must be excluded", kw.isSuppressedAlt(1));
		assertTrue("'if' is disjoint from RAW_STR and must be factored", kw.isSuppressedAlt(2));

		TestLexer lex = new TestLexer(atn, CharStreams.fromString("r\"a\" return if raw"), false);
		assertEquals(1, lex.nextToken().getType()); // r"a"
		assertEquals(2, lex.nextToken().getType()); // return
		assertEquals(3, lex.nextToken().getType()); // if
		assertEquals(4, lex.nextToken().getType()); // raw
	}

	@Test
	public void testCaseInsensitiveActionsPredicatesNonGreedyNullableAndLength1Exclusions() {
		// Use minKeywords=1 directly so every single exclusion proves its own soundness guard (not the 12-keyword threshold).
		// 1. Case-insensitive keyword [iI][fF] (SetTransition) -> excluded
		ATN ci = new ATN(ATNType.LEXER, 6);
		ci.ruleToStartState = new RuleStartState[2];
		ci.ruleToStopState = new RuleStopState[2];
		ci.ruleToTokenType = new int[2];
		TokensStartState ciM = add(ci, new TokensStartState(), -1);
		ci.defineMode("DEFAULT_MODE", ciM);
		RuleStartState ciIf = initRule(ci, 0, 1);
		BasicState c1 = add(ci, new BasicState(), 0);
		IntervalSet iSet = IntervalSet.of('i'); iSet.add('I');
		IntervalSet fSet = IntervalSet.of('f'); fSet.add('F');
		ciIf.addTransition(new SetTransition(c1, iSet));
		c1.addTransition(new SetTransition(ciIf.stopState, fSet));
		ciM.addTransition(new EpsilonTransition(ciIf));
		IntervalSet letters = IntervalSet.of('a', 'z'); letters.add('A', 'Z');
		addPlusSetRule(ci, ciM, 1, 2, letters, -1);
		ci.clearDFA();
		assertNull("Case-insensitive SetTransition keyword must be excluded in P0", LexerKeywordAnalyzer.analyze(ci, 0, 1));

		// 2. Identifier with ASCII predicate -> excluded
		ATN predId = buildTwoRuleAtn("if", false, true, false, false, false, false, -1);
		assertNull("ASCII-predicated identifier must be excluded", LexerKeywordAnalyzer.analyze(predId, 0, 1));

		// 3. Identifier with actions (skip / channel / more / mode / type / custom) -> all excluded
		LexerAction[] badActions = {
			LexerSkipAction.INSTANCE,
			LexerMoreAction.INSTANCE,
			new LexerChannelAction(Lexer.HIDDEN),
			new LexerModeAction(0),
			new LexerTypeAction(9),
			new LexerCustomAction(1, 0)
		};
		for (int i = 0; i < badActions.length; i++) {
			ATN actId = buildTwoRuleAtn("if", false, false, false, false, false, false, i);
			actId.lexerActions = badActions;
			actId.clearDFA();
			assertNull("Action-bearing identifier (" + badActions[i].getClass().getSimpleName() + ") must be excluded",
				LexerKeywordAnalyzer.analyze(actId, 0, 1));
		}

		// 4. Non-greedy identifier -> excluded
		ATN nonGreedy = buildTwoRuleAtn("if", true, false, false, false, false, false, -1);
		assertNull("Non-greedy identifier must be excluded", LexerKeywordAnalyzer.analyze(nonGreedy, 0, 1));

		// 5. Nullable identifier -> excluded
		ATN nullable = buildTwoRuleAtn("if", false, false, true, false, false, false, -1);
		assertNull("Nullable identifier must be excluded", LexerKeywordAnalyzer.analyze(nullable, 0, 1));

		// 6. Length-1 catch-all (ANY : .) -> excluded
		ATN len1 = buildTwoRuleAtn("a", false, false, false, true, false, false, -1);
		assertNull("Length-1 catch-all ANY must be excluded", LexerKeywordAnalyzer.analyze(len1, 0, 1));

		// 7. EOF-bearing identifier -> excluded
		ATN eofId = buildTwoRuleAtn("if", false, false, false, false, true, false, -1);
		assertNull("EOF-bearing identifier must be excluded", LexerKeywordAnalyzer.analyze(eofId, 0, 1));

		// 8. Keyword with length 64 (> 63) -> excluded; length 63 -> accepted!
		char[] c64 = new char[64]; Arrays.fill(c64, 'a');
		ATN kw64 = buildTwoRuleAtn(new String(c64), false, false, false, false, false, false, -1);
		assertNull("64-char keyword must be excluded", LexerKeywordAnalyzer.analyze(kw64, 0, 1));
		char[] c63 = new char[63]; Arrays.fill(c63, 'a');
		String k63 = new String(c63);
		ATN kw63 = buildTwoRuleAtn(k63, false, false, false, false, false, false, -1);
		LexerKeywordTable tbl63 = LexerKeywordAnalyzer.analyze(kw63, 0, 1);
		assertNotNull("63-char keyword must be accepted", tbl63);
		assertEquals(1, tbl63.classify(k63, 0, 63));
		assertEquals(2, tbl63.classify(k63 + "a", 0, 64));

		// 9. Keyword with non-ASCII char -> excluded
		ATN nonAsciiKw = buildTwoRuleAtn("if\u00e9", false, false, false, false, false, false, -1);
		assertNull("Non-ASCII keyword must be excluded", LexerKeywordAnalyzer.analyze(nonAsciiKw, 0, 1));

		// 10. Keyword with tokenType > 1022 -> excluded
		ATN bigType = buildTwoRuleAtn("if", false, false, false, false, false, true, -1);
		assertNull("Keyword with tokenType > 1022 must be excluded", LexerKeywordAnalyzer.analyze(bigType, 0, 1));
	}

	static ATN buildTwoRuleAtn(String kwLit, boolean nonGreedy, boolean predOnId, boolean nullableId,
							   boolean len1Only, boolean eofOnId, boolean bigTokenType, int idActionIdx)
	{
		ATN atn = new ATN(ATNType.LEXER, 10);
		atn.ruleToStartState = new RuleStartState[2];
		atn.ruleToStopState = new RuleStopState[2];
		atn.ruleToTokenType = new int[2];
		TokensStartState m0 = add(atn, new TokensStartState(), -1);
		atn.defineMode("DEFAULT_MODE", m0);

		addLiteralRule(atn, m0, 0, bigTokenType ? 1025 : 1, kwLit);

		RuleStartState idStart = initRule(atn, 1, 2);
		if (len1Only) {
			BasicState mid = add(atn, new BasicState(), 1);
			idStart.addTransition(new WildcardTransition(mid));
			mid.addTransition(new EpsilonTransition(idStart.stopState));
		}
		else {
			PlusBlockStartState blk = add(atn, new PlusBlockStartState(), 1);
			blk.nonGreedy = nonGreedy;
			BlockEndState end = add(atn, new BlockEndState(), 1);
			PlusLoopbackState loop = add(atn, new PlusLoopbackState(), 1);
			loop.nonGreedy = nonGreedy;
			blk.loopBackState = loop;
			blk.endState = end;
			end.startState = blk;
			BasicState body = add(atn, new BasicState(), 1);
			BasicState after = add(atn, new BasicState(), 1);
			idStart.addTransition(new EpsilonTransition(blk));
			if (nullableId) {
				idStart.addTransition(new EpsilonTransition(idStart.stopState));
			}
			blk.addTransition(new EpsilonTransition(body));
			body.addTransition(new RangeTransition(after, 'a', 'z'));
			if (predOnId) {
				BasicState p = add(atn, new BasicState(), 1);
				after.addTransition(new PredicateTransition(p, 1, 0, false));
				p.addTransition(new EpsilonTransition(end));
			}
			else {
				after.addTransition(new EpsilonTransition(end));
			}
			end.addTransition(new EpsilonTransition(loop));
			loop.addTransition(new EpsilonTransition(blk));
			if (eofOnId) {
				BasicState preEof = add(atn, new BasicState(), 1);
				loop.addTransition(new EpsilonTransition(preEof));
				preEof.addTransition(new AtomTransition(idStart.stopState, IntStream.EOF));
			}
			else if (idActionIdx >= 0) {
				BasicState preAct = add(atn, new BasicState(), 1);
				loop.addTransition(new EpsilonTransition(preAct));
				preAct.addTransition(new ActionTransition(idStart.stopState, 1, idActionIdx, false));
			}
			else {
				loop.addTransition(new EpsilonTransition(idStart.stopState));
			}
		}
		m0.addTransition(new EpsilonTransition(idStart));
		atn.clearDFA();
		return atn;
	}

	@Test
	public void testRuntimeAtnMutationInvalidatesKeywordsAndClearsModeDfa() {
		ATN atn = buildNKeywordAtn(12, false);
		LexerKeywordTable before = LexerKeywordTable.get(atn, 0);
		assertNotNull(before);

		// Lex while keyword table is active (populates suppressed modeToDFA[0])
		TestLexer lex1 = new TestLexer(atn, CharStreams.fromString("zaa"), false);
		assertEquals(1, lex1.nextToken().getType());
		assertNotNull(atn.modeToDFA[0].s0.get());

		// Runtime ATN mutation: attach a PredicateTransition onto ID's RuleStartState -> triggers invalidateClosureTables()
		BasicState predTarget = add(atn, new BasicState(), 12);
		predTarget.addTransition(new EpsilonTransition(atn.ruleToStartState[12].transition(0).target));
		atn.ruleToStartState[12].addTransition(new PredicateTransition(predTarget, 12, 0, false));

		// Registry dropped -> modeToDFA[0] was cleared -> rebuilt table is null -> 'zaa' STILL lexes as type 1!
		assertNull("Mutated ATN with predicated ID must drop keyword table", LexerKeywordTable.get(atn, 0));
		TestLexer lex2 = new TestLexer(atn, CharStreams.fromString("zaa"), false);
		assertEquals("Re-lexing 'zaa' after mutation must remain 100% sound (KW0, not ID)", 1, lex2.nextToken().getType());
		TestLexer lex3 = new TestLexer(atn, CharStreams.fromString("foo"), false);
		assertEquals(13, lex3.nextToken().getType());
	}

	@Test
	public void testSupplementary32BitNonAsciiBoundaryAndMultiModeLookup() {
		// Mode 0: keywords 'if', '$', + 10 z-fillers + ID:[a-z$]+ | U+1F600 (SMP emoji in ID)
		// Mode 1: no keywords (only [0-9]+)
		// Mode 2: keyword 'let' + 11 z-fillers + ID2:[a-z]+
		ATN atn = new ATN(ATNType.LEXER, 14);
		atn.ruleToStartState = new RuleStartState[8];
		atn.ruleToStopState = new RuleStopState[8];
		atn.ruleToTokenType = new int[8];
		TokensStartState m0 = add(atn, new TokensStartState(), -1);
		TokensStartState m1 = add(atn, new TokensStartState(), -1);
		TokensStartState m2 = add(atn, new TokensStartState(), -1);
		atn.defineMode("DEFAULT_MODE", m0);
		atn.defineMode("NUM_MODE", m1);
		atn.defineMode("LET_MODE", m2);

		addLiteralRule(atn, m0, 0, 1, "if");
		addLiteralRule(atn, m0, 1, 2, "$");
		addLiteralRule(atn, m0, 2, 7, Arrays.copyOf(FILLER_Z_KEYWORDS, 10));
		IntervalSet id0 = IntervalSet.of('a', 'z');
		id0.add('$');
		id0.add(0x1F600); // supplementary code point
		addPlusSetRule(atn, m0, 3, 3, id0, -1);

		addPlusSetRule(atn, m1, 4, 4, IntervalSet.of('0', '9'), -1);

		addLiteralRule(atn, m2, 5, 5, "let");
		addLiteralRule(atn, m2, 6, 8, Arrays.copyOf(FILLER_Z_KEYWORDS, 11));
		addPlusSetRule(atn, m2, 7, 6, IntervalSet.of('a', 'z'), -1);
		atn.clearDFA();

		LexerKeywordTable kw0 = LexerKeywordTable.get(atn, 0);
		assertNotNull(kw0);
		assertEquals(12, kw0.getKeywordCount());
		assertNull(LexerKeywordTable.get(atn, 1));
		LexerKeywordTable kw2 = LexerKeywordTable.get(atn, 2);
		assertNotNull(kw2);
		assertEquals(12, kw2.getKeywordCount());

		assertSame(kw0, LexerKeywordTable.getForModeStart(m0));
		assertNull(LexerKeywordTable.getForModeStart(m1));
		assertSame(kw2, LexerKeywordTable.getForModeStart(m2));
		assertSame(kw2, LexerKeywordTable.getForModeStart(atn, 0, m2));
		assertNull(LexerKeywordTable.getForModeStart(null));
		assertNull(LexerKeywordTable.getForModeStart(atn.ruleToStartState[0]));
		assertNull(LexerKeywordTable.get(atn, -1));
		assertNull(LexerKeywordTable.get(atn, 99));

		// Test 32-bit SMP input: "if😀" -> ID (type 3), "if" -> IF (type 1), "$" -> $ (type 2)
		TestLexer smpLex1 = new TestLexer(atn, fromIntCodePoints("if\uD83D\uDE00"), false);
		assertEquals("if+SMP must lex as ID, not IF", 3, smpLex1.nextToken().getType());
		TestLexer smpLex2 = new TestLexer(atn, fromIntCodePoints("if"), false);
		assertEquals(1, smpLex2.nextToken().getType());
		TestLexer smpLex3 = new TestLexer(atn, fromIntCodePoints("$"), false);
		assertEquals(2, smpLex3.nextToken().getType());
		// Mode 2 lookup
		TestLexer m2Lex = new TestLexer(atn, CharStreams.fromString("let"), false);
		m2Lex.mode(2);
		assertEquals(5, m2Lex.nextToken().getType());
	}
}
