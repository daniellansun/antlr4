/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerKeywordTable;
import org.antlr.v4.runtime.atn.LexerMintermEdgeCache;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Package-private cold-path flat-lexer and {@code EF9} AOT static-lexer
 * attachment and single-token streaming helper extracted from {@link DFA} to
 * keep {@link DFA} well below 1,000 LOC while maintaining {@code +0 B} JOL.
 */
final class DfaFlatSupport {

	private DfaFlatSupport() {
	}

	/**
	 * Attempts to attach a cached or lazily decoded {@code EF9} AOT
	 * {@link FlatLexerTable} onto {@code dfa}. Returns {@code null} immediately
	 * when no AOT lexer source is registered on {@code dfa}'s ATN.
	 */
	@Nullable
	static FlatLexerTable tryAttachAotLexer(@NotNull DFA dfa) {
		if (!LexerMintermEdgeCache.hasAotLexer(dfa.atnStartState)) {
			return null;
		}
		FlatLexerTable existing = dfa.rawFlatLexer();
		if (existing != null && existing.isAot()) {
			return existing;
		}
		Object cached = LexerMintermEdgeCache.getAotLexerTable(dfa);
		if (LexerMintermEdgeCache.isNoAotLexerTable(cached)) {
			return null;
		}
		FlatLexerTable tbl;
		if (cached instanceof FlatLexerTable) {
			tbl = (FlatLexerTable) cached;
		}
		else {
			Object src = LexerMintermEdgeCache.getAotLexerSource(dfa);
			if (!(src instanceof StaticLexerDfaSupport.BlobSource)) {
				return null;
			}
			int mode = LexerMintermEdgeCache.resolveMode(dfa);
			if (mode < 0) {
				return null;
			}
			tbl = StaticLexerDfaDecoder.decodeAndPublishAll(dfa, mode, (StaticLexerDfaSupport.BlobSource) src);
		}
		if (tbl == null) {
			return null;
		}
		if (dfa.casFlatLexer(existing, tbl) && LexerMintermEdgeCache.getAotLexerTable(dfa) != tbl) {
			dfa.casFlatLexer(tbl, null);
			return null;
		}
		return LexerMintermEdgeCache.getAotLexerTable(dfa) == tbl ? tbl : null;
	}

	@Nullable
	static FlatLexerTable getOrBuildFlatLexer(@NotNull DFA dfa, @Nullable DFAState ds0, int requested) {
		FlatLexerTable tbl = dfa.rawFlatLexer();
		if (tbl != null) {
			if (tbl.isAot()) {
				return tbl;
			}
			if (ds0 != null && tbl.buildEpoch == dfa.getClearEpoch()) {
				if (tbl.startState == ds0) {
					return tbl;
				}
				if (tbl.startState == null) {
					return null;
				}
			}
		}
		if (LexerMintermEdgeCache.hasAotLexer(dfa.atnStartState)) {
			FlatLexerTable aot = tryAttachAotLexer(dfa);
			if (aot != null) {
				return aot;
			}
		}
		if (ds0 == null) {
			FlatLexerState fs = dfa.rawFlatState();
			if (fs != null && fs.missesAndRebuilds >= 0) {
				fs.armProbing();
			}
			return null;
		}
		FlatLexerState fs = dfa.rawFlatState();
		return fs != null ? fs.tryWarmupAndBuild(dfa, ds0, requested) : null;
	}

	/**
	 * Zero-staging single-token BMP {@link String} scanner for cold streaming
	 * ({@code dfa.s0.get() == null}, {@code s7_cold_build}) backed by an opt-in
	 * {@code EF9} AOT {@link FlatLexerTable}.
	 *
	 * <p>Skips leading discardable tokens as needed, updates {@code recog}'s
	 * token-start coordinates and {@code interp}'s cursor line/col, and returns
	 * packed {@code (((long) acceptPos) << 32) | ((type & 0xFFFFL) << 16) | (channel & 0xFFFFL)},
	 * or {@code Long.MIN_VALUE} on fallback/miss/EOF.</p>
	 */
	static long scanAotSingleStringToken(@NotNull DFA dfa,
										 @NotNull org.antlr.v4.runtime.Lexer recog,
										 @NotNull String data,
										 int limit,
										 int pos,
										 int flagsAndKeep)
	{
		final int keepChannel = (flagsAndKeep & 0xFFF) - 1;
		if (keepChannel < -1 || keepChannel > 0 || pos < 0 || limit <= pos || limit > data.length()) {
			return Long.MIN_VALUE;
		}
		FlatLexerTable tbl = dfa.rawFlatLexer();
		if (tbl == null || !tbl.isAot()) {
			tbl = tryAttachAotLexer(dfa);
			if (tbl == null) {
				return Long.MIN_VALUE;
			}
		}
		final LexerATNSimulator interp = recog.getInterpreter();
		final boolean skipEligible = ((flagsAndKeep >>> 12) & FlatLexerTable.FLAG_SKIP_ELIGIBLE) != 0;
		final boolean hiddenEligible = ((flagsAndKeep >>> 12) & FlatLexerTable.FLAG_HIDDEN_ELIGIBLE) != 0;
		final short[] st = tbl.startTransTable();
		final int[] metaArr = tbl.stateMeta;
		final long[] sm = tbl.selfMasks;
		final boolean direct = tbl.directTrans != null;
		final LexerKeywordTable kwTable = tbl.resolveKeywordTable();
		if (kwTable == null && tbl.hasKeywords()) {
			return Long.MIN_VALUE;
		}
		int curLine = interp.getLine();
		int lineStartPos = pos - interp.getCharPositionInLine();

		while (pos < limit) {
			int t = data.charAt(pos);
			if (t >= 128) {
				return Long.MIN_VALUE;
			}
			int tokenStart = pos;
			int tokenLine = curLine;
			int tokenCol = tokenStart - lineStartPos;
			int edge = st[t];
			int acceptPos = -1;
			int type = -1;
			int channel = 0;
			int ld = 0;
			int newLineStart = lineStartPos;

			if (edge < -1 && edge >= FlatLexerTable.START_PLAIN_MIN) {
				ld = edge < FlatLexerTable.START_PLAIN_HORIZ_MIN ? 1 : 0;
				type = (-edge - 2 - (ld != 0 ? (FlatLexerTable.START_PLAIN_LF_BASE - 2) : 0));
				acceptPos = pos + 1;
				newLineStart = acceptPos;
			}
			else if (edge > FlatLexerTable.START_SELF_LOOP_BASE) {
				int s = edge - FlatLexerTable.START_SELF_LOOP_BASE;
				long sl = FlatLexerTable.scanSelfLoop(data, limit, pos + 1, sm[s << 1], sm[(s << 1) | 1]);
				if (((int) (sl >>> 32)) >= 128) {
					return Long.MIN_VALUE;
				}
				acceptPos = (int) sl;
				int sMeta = metaArr[s];
				type = sMeta & FlatLexerTable.META_TYPE_MASK;
				if (kwTable != null
						&& ((sMeta >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK)
							== FlatLexerTable.KIND_PLAIN_KEYWORD) {
					type = kwTable.classify(data, tokenStart, acceptPos);
				}
			}
			else {
				long walked = (edge > 0 && t != '\n' && t != '\r')
					? (direct ? tbl.walkDirect(data, limit, pos + 1, edge)
						: tbl.walkCompressed(data, limit, pos + 1, edge))
					: FlatLexerTable.WALK_LINE_BREAK;
				int accState;
				if (walked > 0L) {
					accState = (int) walked;
					acceptPos = (int) (walked >>> 32);
				}
				else if (edge < FlatLexerTable.START_PLAIN_MIN) {
					accState = -edge - FlatLexerTable.TERM_NON_PLAIN_BASE;
					acceptPos = pos + 1;
					if ((t == '\n' || t == '\r') && FlatLexerLineBreakWalker.isLineBreak(data, limit, acceptPos, t)) {
						ld = 1;
						newLineStart = acceptPos;
					}
				}
				else if (edge > 0 && walked == FlatLexerTable.WALK_LINE_BREAK) {
					long ml = FlatLexerLineBreakWalker.walkWithLineBreaks(tbl, data, limit, tokenStart, edge);
					if (ml < 0L) {
						return Long.MIN_VALUE;
					}
					accState = (int) (ml & 0x1FFFL);
					acceptPos = (int) ((ml >>> 13) & 0xFFFFFL);
					ld = (int) (ml >>> 44);
					if (ld != 0) {
						newLineStart = acceptPos - (int) ((ml >>> 33) & 0x7FFL);
					}
				}
				else {
					return Long.MIN_VALUE;
				}
				int accMeta = metaArr[accState];
				int kind = (accMeta >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK;
				if (kind == FlatLexerTable.KIND_PLAIN) {
					type = accMeta & FlatLexerTable.META_TYPE_MASK;
				}
				else if (kind == FlatLexerTable.KIND_PLAIN_KEYWORD && kwTable != null) {
					type = kwTable.classify(data, tokenStart, acceptPos);
				}
				else if (kind == FlatLexerTable.KIND_SKIP && skipEligible && acceptPos > tokenStart && acceptPos < limit) {
					pos = acceptPos;
					if (ld != 0) {
						curLine += ld;
						lineStartPos = newLineStart;
					}
					continue;
				}
				else if (kind == FlatLexerTable.KIND_CHANNEL && hiddenEligible) {
					channel = (accMeta >>> FlatLexerTable.META_CHANNEL_SHIFT) & FlatLexerTable.META_CHANNEL_MASK;
					if (keepChannel >= 0 && channel != keepChannel) {
						if (acceptPos > tokenStart && acceptPos < limit) {
							pos = acceptPos;
							if (ld != 0) {
								curLine += ld;
								lineStartPos = newLineStart;
							}
							continue;
						}
						return Long.MIN_VALUE;
					}
					type = accMeta & FlatLexerTable.META_TYPE_MASK;
				}
				else {
					return Long.MIN_VALUE;
				}
			}

			recog._tokenStartCharIndex = tokenStart;
			recog._tokenStartLine = tokenLine;
			recog._tokenStartCharPositionInLine = tokenCol;
			if (ld != 0) {
				curLine += ld;
				lineStartPos = newLineStart;
			}
			interp.syncFastState(recog._mode, tokenStart, curLine, acceptPos - lineStartPos);
			return (((long) acceptPos) << 32) | ((type & 0xFFFFL) << 16) | (channel & 0xFFFFL);
		}
		return Long.MIN_VALUE;
	}

	private static final class StateNumberComparator implements java.util.Comparator<DFAState> {
		static final StateNumberComparator INSTANCE = new StateNumberComparator();

		StateNumberComparator() {
		}

		@Override
		public int compare(DFAState o1, DFAState o2) {
			return Integer.compare(o1.stateNumber, o2.stateNumber);
		}
	}

	@NotNull
	static java.util.List<DFAState> getSortedStates(@NotNull DFA dfa) {
		java.util.List<DFAState> result = new java.util.ArrayList<>(dfa.states.values());
		result.sort(StateNumberComparator.INSTANCE);
		return result;
	}

	@SuppressWarnings("deprecation")
	static String formatDfa(@NotNull DFA dfa, @Nullable String[] tokenNames, @Nullable String[] ruleNames, boolean withRules) {
		if (dfa.s0.get() == null) {
			return "";
		}
		DFASerializer serializer = withRules
			? new DFASerializer(dfa, tokenNames, ruleNames, dfa.atnStartState.atn)
			: new DFASerializer(dfa, tokenNames);
		return serializer.toString();
	}

	static String formatDfa(@NotNull DFA dfa, @NotNull org.antlr.v4.runtime.Vocabulary vocabulary,
							@Nullable String[] ruleNames, boolean withRules) {
		if (dfa.s0.get() == null) {
			return "";
		}
		DFASerializer serializer = withRules
			? new DFASerializer(dfa, vocabulary, ruleNames, dfa.atnStartState.atn)
			: new DFASerializer(dfa, vocabulary);
		return serializer.toString();
	}

	static String formatLexerDfa(@NotNull DFA dfa) {
		if (dfa.s0.get() == null) {
			return "";
		}
		return new LexerDFASerializer(dfa).toString();
	}
}
