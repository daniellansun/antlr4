/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.incremental;

import org.antlr.v4.runtime.ANTLRErrorListener;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.RuntimeTreeSupport;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.incremental.IncrementalLexerStateTable.LexBuf;
import org.antlr.v4.runtime.incremental.IncrementalLexerStateTable.LexSegment;
import org.antlr.v4.runtime.incremental.IncrementalLexerStateTable.LexSnapshot;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Formally sound incremental lexing session implementing Invariants
 * {@code L-0}–{@code L-3} ({@code NG11}).
 *
 * <p>Verifies complete lexer purity ({@code L-0}), tracks exact per-token
 * maximal-munch lookahead extents ({@code L-1}) via {@link IncrementalLexerWalker},
 * checkpoints {@code (mode, modeStack)} before every token ({@code L-2}) using a
 * persistent parent-pointer trie ({@link IncrementalLexerStateTable}),
 * re-synchronizes forward using 4-point keying by {@code (offset, mode, modeStackId)}
 * supporting zero-length tokens ({@code L-3}), splices untouched token regions
 * in {@code O(1)} piece-table segments, and exports sorted untouched
 * {@link SpliceInterval} records to {@link IncrementalParseSession}.</p>
 *
 * @since 4.13.2.25
 */
public final class IncrementalLexerSession {
	private static final int MAX_SEGMENTS_BEFORE_FLATTEN = 16;

	/**
	 * Immutable untouched raw-token splice interval mapping an old token index
	 * range {@code [oldTokStart, oldTokEndExclusive)} into the new stream via
	 * {@code newTokIdx = oldTokIdx + deltaTok} and {@code newChar = oldChar + deltaChar}.
	 *
	 * @since 4.13.2.25
	 */
	public static final class SpliceInterval {
		/** Inclusive start token index in the old token stream. */
		public final int oldTokStart;
		/** Exclusive end token index in the old token stream. */
		public final int oldTokEndExclusive;
		/** Signed token-index shift mapping old token indices to new token indices. */
		public final int deltaTok;
		/** Signed code-point shift mapping old character offsets to new character offsets. */
		public final int deltaChar;

		/**
		 * Constructs an immutable untouched token splice interval.
		 *
		 * @param oldTokStart inclusive start index in the old token stream
		 * @param oldTokEndExclusive exclusive end index in the old token stream
		 * @param deltaTok signed token-index delta
		 * @param deltaChar signed code-point offset delta
		 */
		public SpliceInterval(int oldTokStart, int oldTokEndExclusive, int deltaTok, int deltaChar) {
			this.oldTokStart = oldTokStart;
			this.oldTokEndExclusive = oldTokEndExclusive;
			this.deltaTok = deltaTok;
			this.deltaChar = deltaChar;
		}

		/**
		 * Returns the inclusive start token index in the new stream.
		 *
		 * @return inclusive start index in the new stream
		 */
		public int newTokStart() {
			return oldTokStart + deltaTok;
		}

		/**
		 * Returns the exclusive end token index in the new stream.
		 *
		 * @return exclusive end index in the new stream
		 */
		public int newTokEndExclusive() {
			return oldTokEndExclusive + deltaTok;
		}

		@Override
		public boolean equals(Object obj) {
			if (this == obj) {
				return true;
			}
			if (!(obj instanceof SpliceInterval)) {
				return false;
			}
			SpliceInterval other = (SpliceInterval) obj;
			return oldTokStart == other.oldTokStart
				&& oldTokEndExclusive == other.oldTokEndExclusive
				&& deltaTok == other.deltaTok
				&& deltaChar == other.deltaChar;
		}

		@Override
		public int hashCode() {
			int h = oldTokStart;
			h = 31 * h + oldTokEndExclusive;
			h = 31 * h + deltaTok;
			h = 31 * h + deltaChar;
			return h;
		}

		@Override
		public String toString() {
			return "SpliceInterval[old=" + oldTokStart + ".." + oldTokEndExclusive
				+ ", deltaTok=" + deltaTok + ", deltaChar=" + deltaChar + "]";
		}
	}

	/**
	 * Result of an initial or incremental lex step.
	 *
	 * @since 4.13.2.25
	 */
	public static final class LexResult {
		/** Resulting incremental token stream for the current document. */
		@NotNull public final IncrementalTokenStream tokenStream;
		/** Sorted, non-overlapping untouched old-to-new raw-token splice intervals. */
		@NotNull public final SpliceInterval[] spliceIntervals;
		/** Number of tokens freshly lexed during this operation. */
		public final int relexedTokenCount;
		/** Total raw token count in {@link #tokenStream}. */
		public final int totalTokenCount;
		/** Previous stream's {@code EOF} raw token index, or {@code -1} on full lex. */
		public final int oldEofTokIdx;
		/** {@code true} if incremental token splicing was used rather than a full re-lex. */
		public final boolean incrementalUsed;

		LexResult(@NotNull IncrementalTokenStream tokenStream,
				  @NotNull SpliceInterval[] spliceIntervals,
				  int relexedTokenCount,
				  int totalTokenCount,
				  int oldEofTokIdx,
				  boolean incrementalUsed)
		{
			this.tokenStream = tokenStream;
			this.spliceIntervals = spliceIntervals;
			this.relexedTokenCount = relexedTokenCount;
			this.totalTokenCount = totalTokenCount;
			this.oldEofTokIdx = oldEofTokIdx;
			this.incrementalUsed = incrementalUsed;
		}
	}

	private static final class ErrorFlagListener implements org.antlr.v4.runtime.ANTLRErrorListener<Integer> {
		boolean sawError;

		@Override
		public <T extends Integer> void syntaxError(@NotNull Recognizer<T, ?> recognizer,
													@Nullable T offendingSymbol,
													int line,
													int charPositionInLine,
													@NotNull String msg,
													@Nullable RecognitionException e)
		{
			sawError = true;
		}
	}

	private static final class EditBatchState {
		final LexSnapshot old;
		final EditMap editMap;
		final IncrementalLexerWalker.TrackingCharStream tracking;
		final int[] range = new int[2];
		final List<LexSegment> newSegs = new ArrayList<LexSegment>(8);
		final List<SpliceInterval> splices = new ArrayList<SpliceInterval>(4);
		int oldCopiedUpTo;
		int newTokCount;
		int relexedCount;
		int maxSpan;
		boolean stackOverflow;

		EditBatchState(@NotNull LexSnapshot old, @NotNull EditMap editMap, @NotNull CharStream newInput) {
			this.old = old;
			this.editMap = editMap;
			this.tracking = new IncrementalLexerWalker.TrackingCharStream(newInput);
			this.maxSpan = old.maxLookaheadSpan;
		}
	}

	@NotNull private final Lexer lexer;
	private final int syntaxChannel;
	private final boolean lexerPure;
	private final IncrementalLexerStateTable stateTable = new IncrementalLexerStateTable();
	@Nullable private LexSnapshot snapshot;
	private int currentDocLength;

	/**
	 * Creates an incremental lexing session wrapping {@code lexer} on
	 * {@link Lexer#DEFAULT_TOKEN_CHANNEL}.
	 *
	 * @param lexer grammar lexer instance
	 * @throws NullPointerException if {@code lexer} is {@code null}
	 */
	public IncrementalLexerSession(@NotNull Lexer lexer) {
		this(lexer, Lexer.DEFAULT_TOKEN_CHANNEL);
	}

	/**
	 * Creates an incremental lexing session wrapping {@code lexer} for {@code syntaxChannel}.
	 *
	 * @param lexer grammar lexer instance
	 * @param syntaxChannel active syntax channel
	 * @throws NullPointerException if {@code lexer} is {@code null}
	 */
	public IncrementalLexerSession(@NotNull Lexer lexer, int syntaxChannel) {
		this.lexer = Objects.requireNonNull(lexer, "lexer");
		this.syntaxChannel = syntaxChannel;
		this.lexerPure = RuntimeTreeSupport.isLexerIncrementalPure(lexer);
	}

	/**
	 * Returns {@code true} iff the wrapped lexer satisfied Invariant {@code L-0}.
	 *
	 * @return {@code true} if the lexer is incremental-pure
	 */
	public boolean isLexerPure() {
		return lexerPure;
	}

	/**
	 * Performs a full initial lex of {@code input}, establishing the cached
	 * token stream and {@code L-1}/{@code L-2} checkpoints.
	 *
	 * @param input document char stream
	 * @return initial {@link LexResult}
	 * @throws NullPointerException if {@code input} is {@code null}
	 */
	@NotNull
	public LexResult lexInitial(@NotNull CharStream input) {
		Objects.requireNonNull(input, "input");
		stateTable.reset();
		IncrementalLexerWalker.TrackingCharStream tracking = new IncrementalLexerWalker.TrackingCharStream(input);
		ErrorFlagListener errFlag = new ErrorFlagListener();
		lexer.addErrorListener(errFlag);
		LexBuf buf = new LexBuf(Math.max(32, input.size() / 4));
		int[] range = new int[2];
		int maxSpan = 0;
		boolean stackOverflow = false;
		try {
			lexer.setInputStream(tracking);
			while (true) {
				int mode = lexer._mode;
				int stackId = stackOverflow ? 0 : stateTable.intern(lexer._modeStack);
				if (stackId < 0) {
					stackOverflow = true;
					stackId = 0;
				}
				Token tok = IncrementalLexerWalker.nextTrackedToken(lexer, tracking, range);
				int span = Math.max(0, range[1] - range[0]);
				if (span > maxSpan) {
					maxSpan = span;
				}
				buf.add(tok, range[0], range[1], mode, stackId);
				if (tok.getType() == Token.EOF) {
					break;
				}
			}
		}
		finally {
			lexer.removeErrorListener(errFlag);
		}

		LexSegment seg = buf.toSegment();
		LexSegment[] segs = new LexSegment[] { seg };
		boolean reusable = !errFlag.sawError && !stackOverflow;
		this.snapshot = new LexSnapshot(segs, maxSpan, reusable);
		this.currentDocLength = input.size();
		IncrementalTokenStream stream = buildStream(input, segs);
		return new LexResult(stream, new SpliceInterval[0], buf.count, buf.count, -1, false);
	}

	/**
	 * Performs a full stateless lex without mutating {@link #stateTable},
	 * {@link #snapshot}, or {@link #currentDocLength} (used by
	 * {@link IncrementalParserInterpreter#parseFresh}).
	 */
	@NotNull
	LexResult lexStateless(@NotNull CharStream input) {
		Objects.requireNonNull(input, "input");
		IncrementalLexerWalker.TrackingCharStream tracking = new IncrementalLexerWalker.TrackingCharStream(input);
		lexer.setInputStream(tracking);
		LexBuf buf = new LexBuf(Math.max(32, input.size() / 4));
		int[] range = new int[2];
		while (true) {
			int mode = lexer._mode;
			Token tok = IncrementalLexerWalker.nextTrackedToken(lexer, tracking, range);
			buf.add(tok, range[0], range[1], mode, 0);
			if (tok.getType() == Token.EOF) {
				break;
			}
		}
		LexSegment[] segs = new LexSegment[] { buf.toSegment() };
		IncrementalTokenStream stream = buildStream(input, segs);
		return new LexResult(stream, new SpliceInterval[0], buf.count, buf.count, -1, false);
	}

	/**
	 * Applies {@code editMap} incrementally against {@code newInput} using
	 * Invariants {@code L-0}–{@code L-3}, falling back automatically to a full
	 * re-lex when {@code !isLexerPure()}, no reusable snapshot exists, the
	 * mode-stack table overflows, or {@link EditMap#shouldBypassIncremental()} holds.
	 *
	 * @param newInput updated document char stream
	 * @param editMap validated code-point edit batch
	 * @return updated {@link LexResult} with exported untouched {@link SpliceInterval}s
	 * @throws NullPointerException if {@code newInput} or {@code editMap} is {@code null}
	 */
	@NotNull
	public LexResult applyEdits(@NotNull CharStream newInput, @NotNull EditMap editMap) {
		Objects.requireNonNull(newInput, "newInput");
		Objects.requireNonNull(editMap, "editMap");
		LexSnapshot old = this.snapshot;
		if (old == null || !old.reusable || !lexerPure || editMap.shouldBypassIncremental()
			|| editMap.getOldDocLength() != currentDocLength
			|| editMap.getNewDocLength() != newInput.size()) {
			return lexInitial(newInput);
		}
		int oldCount = old.totalTokens;
		int oldEofIdx = oldCount > 0 ? oldCount - 1 : -1;
		if (editMap.getEditCount() == 0) {
			SpliceInterval[] all = oldCount > 0
				? new SpliceInterval[] { new SpliceInterval(0, oldCount, 0, 0) }
				: new SpliceInterval[0];
			IncrementalTokenStream stream = buildStream(newInput, old.segments);
			return new LexResult(stream, all, 0, oldCount, oldEofIdx, true);
		}

		EditBatchState batch = new EditBatchState(old, editMap, newInput);
		ErrorFlagListener errFlag = new ErrorFlagListener();
		lexer.addErrorListener(errFlag);
		try {
			int editIdx = 0;
			int numEdits = editMap.getEditCount();
			while (editIdx < numEdits) {
				editIdx = processEditCluster(batch, editIdx, numEdits);
				if (batch.stackOverflow) {
					break;
				}
			}
		}
		finally {
			lexer.removeErrorListener(errFlag);
		}

		if (batch.stackOverflow) {
			newInput.seek(0);
			return lexInitial(newInput);
		}

		if (batch.oldCopiedUpTo < oldCount) {
			int deltaTok = batch.newTokCount - batch.oldCopiedUpTo;
			int deltaChar = editMap.getTotalDelta();
			old.appendSlice(batch.newSegs, batch.oldCopiedUpTo, oldCount, deltaChar);
			batch.splices.add(new SpliceInterval(batch.oldCopiedUpTo, oldCount, deltaTok, deltaChar));
			batch.newTokCount += (oldCount - batch.oldCopiedUpTo);
		}

		LexSegment[] finalSegs = batch.newSegs.toArray(new LexSegment[batch.newSegs.size()]);
		if (finalSegs.length > MAX_SEGMENTS_BEFORE_FLATTEN) {
			finalSegs = new LexSegment[] { IncrementalLexerStateTable.flattenSegments(finalSegs, batch.newTokCount) };
		}
		this.snapshot = new LexSnapshot(finalSegs, batch.maxSpan, !errFlag.sawError);
		this.currentDocLength = newInput.size();
		IncrementalTokenStream stream = buildStream(newInput, finalSegs);
		SpliceInterval[] spliceArr = batch.splices.toArray(new SpliceInterval[batch.splices.size()]);
		return new LexResult(stream, spliceArr, batch.relexedCount, batch.newTokCount, oldEofIdx, true);
	}

	private int processEditCluster(@NotNull EditBatchState batch, int editIdx, int numEdits) {
		LexSnapshot old = batch.old;
		int oldCount = old.totalTokens;
		TextEdit firstEdit = batch.editMap.getEdit(editIdx);
		int a = Math.max(batch.oldCopiedUpTo, findFirstAffectedOldToken(old, firstEdit.getOldStart(), batch.oldCopiedUpTo));

		if (a > batch.oldCopiedUpTo) {
			int deltaTok = batch.newTokCount - batch.oldCopiedUpTo;
			int deltaChar = editIdx == 0 ? 0 : computeDeltaCharBeforeEdit(batch.editMap, editIdx);
			old.appendSlice(batch.newSegs, batch.oldCopiedUpTo, a, deltaChar);
			batch.splices.add(new SpliceInterval(batch.oldCopiedUpTo, a, deltaTok, deltaChar));
			batch.newTokCount += (a - batch.oldCopiedUpTo);
		}

		int startOldChar = a < oldCount ? old.readStart(a) : currentDocLength;
		int startNewChar = mapStartOldToNew(batch.editMap, startOldChar, editIdx);
		int startMode = a < oldCount ? old.startMode(a) : Lexer.DEFAULT_MODE;
		int startStackId = a < oldCount ? old.startModeStackId(a) : 0;

		restoreLexerState(batch.tracking, startNewChar, startMode, startStackId);
		return relexUntilResync(batch, editIdx, numEdits, a);
	}

	private int relexUntilResync(@NotNull EditBatchState batch, int editIdx, int numEdits, int a) {
		LexSnapshot old = batch.old;
		int oldCount = old.totalTokens;
		int activeEditIdx = editIdx;
		int clusterOldEnd = batch.editMap.getEdit(activeEditIdx).getOldEnd();
		int clusterNewEnd = batch.editMap.getNewEnd(activeEditIdx);
		LexBuf dirty = new LexBuf(16);
		int resyncOldIdx = oldCount;

		while (true) {
			int curMode = lexer._mode;
			int curStackId = stateTable.intern(lexer._modeStack);
			if (curStackId < 0) {
				batch.stackOverflow = true;
				return numEdits;
			}
			Token tok = IncrementalLexerWalker.nextTrackedToken(lexer, batch.tracking, batch.range);
			int span = Math.max(0, batch.range[1] - batch.range[0]);
			if (span > batch.maxSpan) {
				batch.maxSpan = span;
			}
			dirty.add(tok, batch.range[0], batch.range[1], curMode, curStackId);
			batch.relexedCount++;

			if (tok.getType() == Token.EOF) {
				resyncOldIdx = oldCount;
				activeEditIdx = numEdits - 1;
				break;
			}

			int newPos = batch.tracking.index();
			while (activeEditIdx + 1 < numEdits && newPos >= batch.editMap.getNewStart(activeEditIdx + 1)) {
				activeEditIdx++;
				clusterOldEnd = batch.editMap.getEdit(activeEditIdx).getOldEnd();
				clusterNewEnd = batch.editMap.getNewEnd(activeEditIdx);
			}

			int cand = tryFindResync(batch, newPos, clusterNewEnd, clusterOldEnd, activeEditIdx, numEdits, a);
			if (batch.stackOverflow) {
				return numEdits;
			}
			if (cand >= 0) {
				resyncOldIdx = cand;
				break;
			}
		}

		if (dirty.count > 0) {
			batch.newSegs.add(dirty.toSegment());
			batch.newTokCount += dirty.count;
		}
		batch.oldCopiedUpTo = resyncOldIdx;
		return activeEditIdx + 1;
	}

	private int tryFindResync(@NotNull EditBatchState batch,
							  int newPos,
							  int clusterNewEnd,
							  int clusterOldEnd,
							  int activeEditIdx,
							  int numEdits,
							  int minOldIdx)
	{
		if (newPos <= clusterNewEnd) {
			return -1;
		}
		int oldPos = batch.editMap.mapNewToOld(newPos);
		if (oldPos <= clusterOldEnd) {
			return -1;
		}
		int nextMode = lexer._mode;
		int nextStackId = stateTable.intern(lexer._modeStack);
		if (nextStackId < 0) {
			batch.stackOverflow = true;
			return -1;
		}
		int cand = findResyncToken(batch.old, oldPos, nextMode, nextStackId, minOldIdx);
		if (cand < 0) {
			return -1;
		}
		if (activeEditIdx + 1 < numEdits
			&& batch.old.readEnd(cand) >= batch.editMap.getEdit(activeEditIdx + 1).getOldStart()) {
			return -1;
		}
		return cand;
	}

	private static int findFirstAffectedOldToken(@NotNull LexSnapshot old, int editOldStart, int minIdx) {
		int n = old.totalTokens;
		if (n == 0 || minIdx >= n) {
			return n;
		}
		int searchFloor = Math.max(0, editOldStart - old.maxLookaheadSpan - 1);
		int lo = minIdx;
		int hi = n - 1;
		while (lo < hi) {
			int mid = (lo + hi) >>> 1;
			if (old.readStart(mid) < searchFloor) {
				lo = mid + 1;
			}
			else {
				hi = mid;
			}
		}
		for (int i = lo; i < n; i++) {
			if (old.readEnd(i) >= editOldStart || old.readStart(i) >= editOldStart) {
				return i;
			}
		}
		return n - 1;
	}

	private static int findResyncToken(@NotNull LexSnapshot old,
									   int targetOldPos,
									   int mode,
									   int stackId,
									   int minIdx)
	{
		int n = old.totalTokens;
		int lo = minIdx;
		int hi = n - 1;
		int first = -1;
		while (lo <= hi) {
			int mid = (lo + hi) >>> 1;
			int rs = old.readStart(mid);
			if (rs < targetOldPos) {
				lo = mid + 1;
			}
			else if (rs > targetOldPos) {
				hi = mid - 1;
			}
			else {
				first = mid;
				hi = mid - 1;
			}
		}
		if (first < 0) {
			return -1;
		}
		for (int i = first; i < n && old.readStart(i) == targetOldPos; i++) {
			if (old.startMode(i) == mode && old.startModeStackId(i) == stackId) {
				return i;
			}
		}
		return -1;
	}

	private void restoreLexerState(@NotNull IncrementalLexerWalker.TrackingCharStream tracking,
								   int startNewChar,
								   int mode,
								   int stackId)
	{
		lexer.setInputStream(tracking);
		tracking.seek(startNewChar);
		lexer._mode = mode;
		stateTable.restore(stackId, lexer._modeStack);
		lexer.getInterpreter().reset();
	}

	private static int computeDeltaCharBeforeEdit(@NotNull EditMap editMap, int editIdx) {
		if (editIdx <= 0) {
			return 0;
		}
		return editMap.getNewEnd(editIdx - 1) - editMap.getEdit(editIdx - 1).getOldEnd();
	}

	private static int mapStartOldToNew(@NotNull EditMap editMap, int oldChar, int editIdx) {
		int deltaBefore = computeDeltaCharBeforeEdit(editMap, editIdx);
		return Math.min(oldChar + deltaBefore, editMap.getNewStart(editIdx));
	}

	@NotNull
	private IncrementalTokenStream buildStream(@NotNull CharStream input, @NotNull LexSegment[] segs) {
		IncrementalTokenStream.TokenSegment[] tSegs = new IncrementalTokenStream.TokenSegment[segs.length];
		for (int i = 0; i < segs.length; i++) {
			tSegs[i] = segs[i].tokSeg;
		}
		return new IncrementalTokenStream(input, lexer, tSegs, syntaxChannel);
	}
}
