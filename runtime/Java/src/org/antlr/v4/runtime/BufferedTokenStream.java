/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.NotNull;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/**
 * This implementation of {@link TokenStream} loads tokens from a
 * {@link TokenSource} on-demand, and places the tokens in a buffer to provide
 * access to any previous token by index.
 *
 * <p>
 * This token stream ignores the value of {@link Token#getChannel}. If your
 * parser requires the token stream filter tokens to only those on a particular
 * channel, such as {@link Token#DEFAULT_CHANNEL} or
 * {@link Token#HIDDEN_CHANNEL}, use a filtering token stream such a
 * {@link CommonTokenStream}.</p>
 *
 * <p>Tokens are fetched lazily as the cursor advances (via {@link #sync}), so
 * lexer errors surface interleaved with parser recovery in the historic order.
 * Call {@link #fill()} explicitly when a full buffer is required up front.
 * When {@link CharStream#size()} is available, setup and {@link #fill} may
 * pre-size the internal list capacity without changing fetch ordering.</p>
 */
public class BufferedTokenStream implements TokenStream {
	/**
	 * The {@link TokenSource} from which tokens for this stream are fetched.
	 */
	@NotNull
    protected TokenSource tokenSource;

	/**
	 * Default chunked backing list for {@link #tokens}. Package-private so
	 * {@link CommonTokenStream} can guard its fused fast paths with
	 * {@code tokens == fastTokens}.
	 */
	final TokenList fastTokens = new TokenList();

	/**
	 * A collection of all tokens fetched from the token source. The list is
	 * considered a complete view of the input once {@link #fetchedEOF} is set
	 * to {@code true}.
	 */
    protected List<Token> tokens = fastTokens;

	/**
	 * The index into {@link #tokens} of the current token (next token to
	 * {@link #consume}). {@link #tokens}{@code [}{@link #p}{@code ]} should be
	 * {@link #LT LT(1)}.
	 *
	 * <p>This field is set to -1 when the stream is first constructed or when
	 * {@link #setTokenSource} is called, indicating that the first token has
	 * not yet been fetched from the token source. For additional information,
	 * see the documentation of {@link IntStream} for a description of
	 * Initializing Methods.</p>
	 */
    protected int p = -1;

	/**
	 * Indicates whether the {@link Token#EOF} token has been fetched from
	 * {@link #tokenSource} and added to {@link #tokens}. This field improves
	 * performance for the following cases:
	 *
	 * <ul>
	 * <li>{@link #consume}: The lookahead check in {@link #consume} to prevent
	 * consuming the EOF symbol is optimized by checking the values of
	 * {@link #fetchedEOF} and {@link #p} instead of calling {@link #LA}.</li>
	 * <li>{@link #fetch}: The check to prevent adding multiple EOF symbols into
	 * {@link #tokens} is trivial with this field.</li>
	 * <ul>
	 */
	protected boolean fetchedEOF;

	/**
	 * Cached {@link #LT LT(1)} / {@code tokens.get(p)} after the stream cursor is
	 * positioned. Refreshed on successful {@link #consume} and in-buffer
	 * {@link #seek}; cleared when consume cannot advance and on
	 * {@link #setTokenSource}.
	 *
	 * <p>PERF: Package-private so {@link CommonTokenStream#LT(int)} and
	 * {@link CommonTokenStream#consume()} can access the cache directly without
	 * chaining through {@code super.LT(1)} (keeps {@code LT(1)} under HotSpot's
	 * 35-byte {@code MaxInlineSize}).</p>
	 */
	Token cachedLT1;

	/**
	 * Cached previous on-channel token ({@link #LT LT(-1)}) populated by
	 * {@link #consume()} and invalidated by {@link #seek}, {@link #setup}, and
	 * {@link #setTokenSource}. Eliminates repeated backward channel scans from
	 * {@link Parser#pushNewRecursionContext} and
	 * {@link Parser#unrollRecursionContexts}.
	 */
	Token cachedLTMinus1;

	/** Batch size used when draining to EOF on overflow lookahead or {@link #fill()}. */
	static final int OVERFLOW_FETCH_BATCH = 1000;

	/** Exact base-class gate so subclasses overriding LT/LB/adjustSeekIndex stay on object paths. */
	private final boolean isBaseBufferedStream = getClass() == BufferedTokenStream.class;

	/** Visible for same-package tests. */
	final Token cachedLT1() {
		return cachedLT1;
	}

	/** Visible for same-package tests exercising uncached consume paths. */
	final void clearCachedLT1() {
		cachedLT1 = null;
	}

	/**
	 * Package-private encapsulation of the chunked {@link TokenList} size check.
	 * Written with {@code if/return} (29 bytes &lt;= HotSpot {@code MaxInlineSize}
	 * 35B) so HotSpot C2 unconditionally inlines it at every call site.
	 */
	final int tokenCount() {
		if (tokens == fastTokens) {
			return fastTokens.size;
		}
		return tokens.size();
	}

	/**
	 * Package-private encapsulation of the chunked {@link TokenList} indexed
	 * read. Callers must ensure {@code 0 <= index < tokenCount()} (no extra
	 * bounds check here so bytecode stays at 32 bytes &lt;= HotSpot
	 * {@code MaxInlineSize} 35B; written with {@code if/return} and cached
	 * locals rather than a ternary, which compiles to 36B due to checkcast).
	 */
	final Token tokenAt(int index) {
		TokenList f = fastTokens;
		List<Token> t = tokens;
		if (t == f) {
			return f.getFast(index);
		}
		return t.get(index);
	}

    public BufferedTokenStream(@NotNull TokenSource tokenSource) {
		if (tokenSource == null) {
			throw new NullPointerException("tokenSource cannot be null");
		}
        this.tokenSource = tokenSource;
    }

    @Override
    public TokenSource getTokenSource() { return tokenSource; }

	@Override
	public int index() { return p; }

    @Override
    public int mark() {
		return 0;
	}

	@Override
	public void release(int marker) {
		// no resources to release
	}

	/**
	 * This method resets the token stream back to the first token in the
	 * buffer. It is equivalent to calling {@link #seek}{@code (0)}.
	 *
	 * @see #setTokenSource(TokenSource)
	 * @deprecated Use {@code seek(0)} instead.
	 */
	@Deprecated
    public void reset() {
        seek(0);
    }

	/**
	 * Moves the stream cursor to {@code index} (clamped to {@code EOF} if past
	 * the end of the stream) without eagerly materializing packed tokens.
	 *
	 * <p>Moving to a different index clears {@link #cachedLT1} and
	 * {@link #cachedLTMinus1} to {@code null}. Seeking to the already-active
	 * adjusted cursor ({@code p == adjusted}) is an intentional no-op so
	 * zero-consume {@code adaptivePredict} rewinds retain an already-cached
	 * {@link #cachedLT1} (while never materializing when {@link #cachedLT1} is
	 * {@code null}).</p>
	 */
    @Override
    public void seek(int index) {
		if (index < 0) {
			throw new IllegalArgumentException("cannot seek to negative index " + index);
		}
		if (isBaseBufferedStream && tokens == fastTokens) {
			final TokenList list = fastTokens;
			if (p == -1) {
				syncForLA(0);
				p = 0;
				cachedLTMinus1 = null;
				cachedLT1 = null;
			}
			int target = index;
			int sz = list.size;
			if (target >= sz) {
				syncForLA(target);
				sz = list.size;
				if (sz == 0) {
					throw new IllegalStateException("seek on an empty token stream");
				}
				if (target >= sz) {
					target = sz - 1;
				}
			}
			if (p == target) {
				return;
			}
			p = target;
			cachedLTMinus1 = null;
			cachedLT1 = null;
			return;
		}
        lazyInit();
		// Inside the fetched buffer this is one compare plus adjustSeekIndex.
		// adaptivePredict rewinds stay on that path. Past the buffer, sync
		// until EOF and clamp so index() lands on EOF and LA(1) is EOF.
		int target = index;
		final int sz = tokenCount();
		if (target >= sz) {
			sync(target);
			int newSz = tokenCount();
			if (newSz == 0) {
				throw new IllegalStateException("seek on an empty token stream");
			}
			if (target >= newSz) {
				target = newSz - 1;
			}
		}
		int adjusted = adjustSeekIndex(target);
		if (p == adjusted) {
			// Already at the target: preserve an existing cachedLT1 on no-consume
			// adaptivePredict rewinds without materializing if cachedLT1 is null.
			return;
		}
        p = adjusted;
		cachedLTMinus1 = null;
		cachedLT1 = null;
    }

    @Override
    public int size() { return tokenCount(); }

    @Override
    public void consume() {
		Token current = cachedLT1;
		if (current != null) {
			if (current.getType() == EOF) {
				throw new IllegalStateException("cannot consume EOF");
			}
		}
		else {
			boolean skipEofCheck;
			if (p >= 0) {
				int sz = tokenCount();
				if (fetchedEOF) {
					// the last token in tokens is EOF. skip check if p indexes any
					// fetched token except the last.
					skipEofCheck = p < sz - 1;
				}
				else {
					// no EOF token in tokens. skip check if p indexes a fetched token.
					skipEofCheck = p < sz;
				}
			}
			else {
				// not yet initialized
				skipEofCheck = false;
			}

			if (!skipEofCheck && LA(1) == EOF) {
				throw new IllegalStateException("cannot consume EOF");
			}
			if (p >= 0 && p < tokenCount()) {
				current = tokenAt(p);
			}
		}

		if (sync(p + 1)) {
			p = adjustSeekIndex(p + 1);
			// Refresh LT(1) and LT(-1) caches for the new cursor.
			if (p >= 0 && p < tokenCount()) {
				cachedLTMinus1 = current;
				cachedLT1 = tokenAt(p);
			}
			else {
				cachedLTMinus1 = null;
				cachedLT1 = null;
			}
		}
		else {
			cachedLTMinus1 = null;
			cachedLT1 = null;
		}
    }

    /** Make sure index {@code i} in tokens has a token.
	 *
	 * @return {@code true} if a token is located at index {@code i}, otherwise
	 *    {@code false}.
	 * @see #get(int i)
	 */
    protected boolean sync(int i) {
		assert i >= 0;
        long needed = (long) i - (long) tokenCount() + 1L; // how many more elements we need?
        //System.out.println("sync("+i+") needs "+needed);
        if ( needed > 0L ) {
			int want = needed > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) needed;
			int fetched = fetch(want);
			return (long) fetched >= needed;
		}

		return true;
    }

	/**
	 * Lookahead/seek-only variant of {@link #sync(int)} that fetches frontier
	 * tokens into packed SoA storage via {@link #fetchForLA(int)} without
	 * allocating {@link CommonToken}s on eligible {@link Lexer} sources.
	 */
	final boolean syncForLA(int i) {
		assert i >= 0;
		long needed = (long) i - (long) tokenCount() + 1L;
		if (needed > 0L) {
			int want = needed > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) needed;
			int fetched = fetchForLA(want);
			return (long) fetched >= needed;
		}
		return true;
	}

	final int fetchForLA(int n) {
		if (fetchedEOF) {
			return 0;
		}
		if (tokens == fastTokens) {
			final TokenSource src = tokenSource;
			if (src instanceof Lexer && ((Lexer) src).isDirectPackedTokenEligible()) {
				return fetchPacked(n, (Lexer) src, fastTokens, isDiscardOffChannelActive(), offChannelKeepChannel());
			}
		}
		return fetch(n);
	}

    /** Hook overridden by {@link CommonTokenStream} when opt-in off-channel elision is enabled. */
    boolean isDiscardOffChannelActive() {
        return false;
    }

    int offChannelKeepChannel() {
        return Token.DEFAULT_CHANNEL;
    }

    /** Add {@code n} elements to buffer.
	 *
	 * @return The actual number of elements added to the buffer.
	 */
    protected int fetch(int n) {
		if (fetchedEOF) {
			return 0;
		}
		if (tokens == fastTokens) {
			final TokenList list = fastTokens;
			final TokenSource src = tokenSource;
			final boolean discardOff = isDiscardOffChannelActive();
			final int keepCh = offChannelKeepChannel();
			if ((n > 1 || list.packedMode) && src instanceof Lexer && ((Lexer) src).isDirectPackedTokenEligible()) {
				return fetchPacked(n, (Lexer) src, list, discardOff, keepCh);
			}
			int nextIdx = list.size;
			int added = 0;
			while (added < n) {
				Token t = src.nextToken();
				int type;
				int tokCh;
				if (t.getClass() == CommonToken.class) {
					CommonToken ct = (CommonToken) t;
					type = ct.type;
					tokCh = ct.channel;
					if (discardOff && type != Token.EOF && tokCh != keepCh) {
						continue;
					}
					ct.index = nextIdx++;
				}
				else {
					type = t.getType();
					if (discardOff && type != Token.EOF && t.getChannel() != keepCh) {
						continue;
					}
					if (t instanceof WritableToken) {
						((WritableToken) t).setTokenIndex(nextIdx);
					}
					nextIdx++;
				}
				list.appendFast(t);
				added++;
				if (type == Token.EOF) {
					fetchedEOF = true;
					return added;
				}
			}
			return added;
		}
		return fetchSlow(n);
    }

	private int fetchPacked(int n, @NotNull Lexer lex, @NotNull TokenList list, boolean discardOff, int keepCh) {
		for (int i = 0; i < n; i++) {
			int type = CodePointLexerRunner.appendPackedNextToken(lex, list, discardOff, keepCh);
			if (type == Token.EOF) {
				fetchedEOF = true;
				return i + 1;
			}
		}
		return n;
	}

	private int fetchSlow(int n) {
        for (int i = 0; i < n; i++) {
            Token t = tokenSource.nextToken();
            if ( t instanceof WritableToken ) {
                ((WritableToken)t).setTokenIndex(tokens.size());
            }
            tokens.add(t);
            if ( t.getType()==Token.EOF ) {
				fetchedEOF = true;
				return i + 1;
			}
        }

		return n;
	}

    @Override
    public Token get(int i) {
		int sz = tokenCount();
		if (i < 0 || i >= sz) {
			throw new IndexOutOfBoundsException("token index " + i + " out of range 0.." + (sz - 1));
		}
		return tokenAt(i);
    }

	/** Get all tokens from start..stop inclusively. */
	public List<Token> get(int start, int stop) {
		if ( start<0 || stop<0 ) return null;
		lazyInit();
		List<Token> subset = new ArrayList<>();
		if ( stop>=tokens.size() ) stop = tokens.size()-1;
		for (int i = start; i <= stop; i++) {
			Token t = tokens.get(i);
			if ( t.getType()==Token.EOF ) break;
			subset.add(t);
		}
		return subset;
	}

	@Override
	public int LA(int i) {
		// PERF: Keep LA(1) fast path <= 35B (HotSpot MaxInlineSize) and split
		// the rare i==1 cache miss (laOneSlow) from i!=1 (laSlow) so C2
		// dead-code-eliminates laSlow at constant LA(1) sites and never
		// pollutes LA(1) call sites with k!=1 lookahead / lazyInit IR.
		if (i == 1) {
			Token t = cachedLT1;
			if (t != null) {
				return t.getType();
			}
			return laOneSlow();
		}
		return laSlow(i);
	}

	int laOneSlow() {
		if (p >= 0 && isBaseBufferedStream && tokens == fastTokens && p < fastTokens.size) {
			return fastTokens.typeAtFast(p);
		}
		return laOneCold();
	}

	private int laOneCold() {
		if (!isBaseBufferedStream || tokens != fastTokens) {
			return LT(1).getType();
		}
		final TokenList list = fastTokens;
		if (p == -1) {
			syncForLA(0);
			p = 0;
			cachedLTMinus1 = null;
			cachedLT1 = null;
		}
		int sz = list.size;
		if (p < 0 || p >= sz) {
			syncForLA(p < 0 ? 0 : p);
			sz = list.size;
			if (p >= sz && sz > 0) {
				p = sz - 1;
			}
		}
		if (p >= 0 && p < sz) {
			return list.typeAtFast(p);
		}
		return LT(1).getType();
	}

	int laSlow(int i) {
		if (!isBaseBufferedStream || tokens != fastTokens) {
			return LT(i).getType();
		}
		final TokenList list = fastTokens;
		if (p == -1) {
			syncForLA(0);
			p = 0;
			cachedLTMinus1 = null;
			cachedLT1 = null;
		}
		if (i == 0) {
			return LT(0).getType();
		}
		if (i < 0) {
			if (i == -1 && cachedLTMinus1 != null) {
				return cachedLTMinus1.getType();
			}
			int idx = p + i;
			if (idx < 0) {
				return LT(i).getType();
			}
			if (idx >= list.size) {
				return list.get(idx).getType();
			}
			return list.typeAtFast(idx);
		}
		long target = (long) p + (long) i - 1L;
		if (target >= Integer.MAX_VALUE) {
			while (!fetchedEOF) {
				fetchForLA(OVERFLOW_FETCH_BATCH);
			}
			int sz = list.size;
			if (sz <= 0) {
				return tokens.get(sz - 1).getType();
			}
			return list.typeAtFast(sz - 1);
		}
		int idx = (int) target;
		if (idx < 0) {
			return tokens.get(idx).getType();
		}
		syncForLA(idx);
		int sz = list.size;
		if (idx >= sz) {
			if (sz <= 0) {
				return tokens.get(sz - 1).getType();
			}
			return list.typeAtFast(sz - 1);
		}
		return list.typeAtFast(idx);
	}

    protected Token LB(int k) {
        int idx = p - k;
        if ( idx < 0 ) return null;
        return idx < tokenCount() ? tokenAt(idx) : tokens.get(idx);
    }

	@NotNull
    @Override
    public Token LT(int k) {
		// PERF: Keep LT(1) fast path <= 35B (HotSpot MaxInlineSize) and split
		// k==1 cache misses (ltOneSlow) from k!=1 (ltSlow) to prevent MDO
		// profile pollution from inlining k!=1 lookahead IR into LT(1) sites.
		if (k == 1) {
			Token t = cachedLT1;
			if (t != null) {
				return t;
			}
			return ltOneSlow();
		}
		return ltSlow(k);
	}

	/**
	 * Compact warm-index miss path for {@code LT(1)} when {@link #cachedLT1}
	 * is {@code null} (e.g., immediately after {@link #seek}). Stays within
	 * HotSpot's {@code MaxInlineSize} (35B) while outlining initial stream
	 * setup and past-end clamping to {@link #ltOneCold()}.
	 */
	Token ltOneSlow() {
		int idx = p;
		if (idx >= 0 && idx < tokenCount()) {
			return cachedLT1 = tokenAt(idx);
		}
		return ltOneCold();
	}

	private Token ltOneCold() {
		lazyInit();
		// Miss path: p was outside the fetched buffer. sync/clamp instead
		// of indexing blindly (seek past the buffer used to throw
		// IndexOutOfBoundsException here while LT(k>1) returned EOF).
		int sz = tokenCount();
		if (p < 0 || p >= sz) {
			sync(p < 0 ? 0 : p);
			sz = tokenCount();
			if (p >= sz && sz > 0) {
				p = sz - 1;
			}
		}
		if (p >= 0 && p < sz) {
			Token t = tokenAt(p);
			cachedLT1 = t;
			return t;
		}
		int i = p;
		sync(i);
		sz = tokenCount();
		if ( i >= sz ) {
			return tokens.get(sz - 1);
		}
		return tokens.get(i);
	}

	private Token ltSlow(int k) {
        lazyInit();
        if ( k==0 ) return null;
        if ( k < 0 ) {
			if (k == -1 && cachedLTMinus1 != null && isBaseBufferedStream) {
				return cachedLTMinus1;
			}
			return LB(-k);
		}

		long target = (long) p + (long) k - 1L;
		if (target >= Integer.MAX_VALUE) {
			// Overflow guard: advance to EOF without passing a negative index to sync/getFast.
			fill();
			return tokens.get(tokenCount() - 1);
		}
		int i = (int) target;
		sync(i);
		int sz = tokenCount();
        if ( i >= sz ) { // return EOF token
            // EOF must be last token
            return sz > 0 ? tokenAt(sz - 1) : tokens.get(sz - 1);
        }
//		if ( i>range ) range = i;
        return i >= 0 ? tokenAt(i) : tokens.get(i);
    }

	/**
	 * Allowed derived classes to modify the behavior of operations which change
	 * the current stream position by adjusting the target token index of a seek
	 * operation. The default implementation simply returns {@code i}. If an
	 * exception is thrown in this method, the current stream index should not be
	 * changed.
	 *
	 * <p>For example, {@link CommonTokenStream} overrides this method to ensure that
	 * the seek target is always an on-channel token.</p>
	 *
	 * @param i The target token index.
	 * @return The adjusted target token index.
	 */
	protected int adjustSeekIndex(int i) {
		return i;
	}

	protected final void lazyInit() {
		if (p == -1) {
			setup();
		}
	}

    /**
	 * Initialize the token buffer and set {@link #p} to the first on-channel
	 * (or stream-specific) token. Leaves {@link #cachedLT1} {@code null} so
	 * {@code LA} and {@code seek} never force eager token materialization.
	 *
	 * <p>Tokens are fetched on demand ({@link #sync}(0) only). Full lexing of
	 * the input is intentionally <em>not</em> performed here: eager fill would
	 * advance the lexer to EOF before the parser runs, which reorders
	 * lexer-vs-parser error notifications (for example token recognition errors
	 * appearing before single-token deletion messages). Callers that want the
	 * complete buffer should use {@link #fill()}.</p>
	 *
	 * <p>PERF: When {@link CharStream#size()} is available, pre-size the token
	 * list capacity (~4 chars per token) so later on-demand growth avoids
	 * repeated array copies. Capacity sizing does not change fetch order or
	 * error interleaving.</p>
	 */
    protected void setup() {
		ensureTokenCapacityFromCharStream();
		sync(0);
		p = adjustSeekIndex(0);
		cachedLTMinus1 = null;
		cachedLT1 = null;
	}

	/**
	 * Pre-size {@link #tokens} from {@link CharStream#size()} when known.
	 * No-op when using the default chunked {@link TokenList} (which never
	 * copies on growth) or for streams that throw
	 * {@link UnsupportedOperationException}.
	 */
	private void ensureTokenCapacityFromCharStream() {
		if (!(tokens instanceof ArrayList)) {
			return;
		}
		CharStream chars = tokenSource.getInputStream();
		if (chars == null) {
			return;
		}
		try {
			int estimate = chars.size() >> 2; // ~4 chars per token
			if (estimate > tokens.size()) {
				((ArrayList<Token>)tokens).ensureCapacity(estimate);
			}
		}
		catch (UnsupportedOperationException ignored) {
			// Streaming / unbuffered input: keep default capacity.
		}
	}

    /** Reset this token stream by setting its token source. */
    public void setTokenSource(TokenSource tokenSource) {
        this.tokenSource = tokenSource;
        tokens.clear();
        p = -1;
        fetchedEOF = false;
		cachedLT1 = null;
		cachedLTMinus1 = null;
    }

    public List<Token> getTokens() { return tokens; }

    public List<Token> getTokens(int start, int stop) {
        return getTokens(start, stop, null);
    }

    /** Given a start and stop index, return a {@code List} of all tokens in
     *  the token type {@code BitSet}.  Return {@code null} if no tokens were found.  This
     *  method looks at both on and off channel tokens.
     */
    public List<Token> getTokens(int start, int stop, BitSet types) {
        lazyInit();
		if ( start<0 || stop>=tokens.size() ||
			 stop<0  || start>=tokens.size() )
		{
			throw new IndexOutOfBoundsException("start "+start+" or stop "+stop+
												" not in 0.."+(tokens.size()-1));
		}

        if ( start>stop ) return null;

        // list = tokens[start:stop]:{T t, t.getType() in types}
        List<Token> filteredTokens = new ArrayList<>();
        for (int i=start; i<=stop; i++) {
            Token t = tokens.get(i);
            int type = t.getType();
            if ( types==null || (type >= 0 && types.get(type)) ) {
                filteredTokens.add(t);
            }
        }
        if ( filteredTokens.isEmpty() ) {
            filteredTokens = null;
        }
        return filteredTokens;
    }

    public List<Token> getTokens(int start, int stop, int ttype) {
		// BitSet(int) rejects a negative size, so Token.EOF (-1) cannot be
		// stored as a bit. Compare the type directly. A positive type also
		// stays a one-slot check instead of a bit set sized to the type.
		if (ttype < Token.EOF) {
			throw new IllegalArgumentException("invalid token type " + ttype);
		}
		lazyInit();
		if ( start<0 || stop>=tokens.size() ||
			 stop<0  || start>=tokens.size() )
		{
			throw new IndexOutOfBoundsException("start "+start+" or stop "+stop+
												" not in 0.."+(tokens.size()-1));
		}
		if ( start>stop ) return null;

		List<Token> filteredTokens = new ArrayList<Token>();
		for (int i = start; i <= stop; i++) {
			Token t = tokens.get(i);
			if ( t.getType()==ttype ) {
				filteredTokens.add(t);
			}
		}
		if ( filteredTokens.isEmpty() ) {
			filteredTokens = null;
		}
		return filteredTokens;
    }

	/**
	 * Given a starting index, return the index of the next token on channel.
	 * Return {@code i} if {@code tokens[i]} is on channel. Return the index of
	 * the EOF token if there are no tokens on channel between {@code i} and
	 * EOF.
	 */
	protected int nextTokenOnChannel(int i, int channel) {
		// PERF: When backed by fastTokens, read channel/type directly without
		// materializing skipped tokens in packed SoA mode or making per-step
		// sync calls inside the fetched buffer.
		if (tokens == fastTokens && i >= 0) {
			final TokenList list = fastTokens;
			if (i >= list.size && !sync(i)) {
				return list.size - 1;
			}
			while (list.channelAtFast(i) != channel) {
				if (list.typeAtFast(i) == Token.EOF) {
					return i;
				}
				i++;
				if (i >= list.size && !sync(i)) {
					return list.size - 1;
				}
			}
			return i;
		}
		if (i >= 0 && i < tokenCount()) {
			Token token = tokenAt(i);
			while (token.getChannel() != channel) {
				if (token.getType() == Token.EOF) {
					return i;
				}
				i++;
				if (i >= tokenCount()) {
					if (!sync(i)) {
						return tokenCount() - 1;
					}
				}
				token = tokenAt(i);
			}
			return i;
		}

		sync(i);
		int sz = tokenCount();
		if (i >= sz) {
			return sz - 1;
		}

		Token token = i >= 0 ? tokenAt(i) : tokens.get(i);
		while ( token.getChannel()!=channel ) {
			if ( token.getType()==Token.EOF ) {
				return i;
			}

			i++;
			sync(i);
			token = (i >= 0 && i < tokenCount()) ? tokenAt(i) : tokens.get(i);
		}

		return i;
	}

	/**
	 * Given a starting index, return the index of the previous token on
	 * channel. Return {@code i} if {@code tokens[i]} is on channel. Return -1
	 * if there are no tokens on channel between {@code i} and 0.
	 *
	 * <p>
	 * If {@code i} specifies an index at or after the EOF token, the EOF token
	 * index is returned. This is due to the fact that the EOF token is treated
	 * as though it were on every channel.</p>
	 */
	protected int previousTokenOnChannel(int i, int channel) {
		// PERF: CommonTokenStream.LB / LA(-k) walk backward over already-fetched
		// tokens; inspect channel/type without materializing skipped packed slots.
		if (i < 0) {
			return -1;
		}
		if (tokens == fastTokens) {
			final TokenList list = fastTokens;
			if (i >= list.size) {
				sync(i);
				if (i >= list.size) {
					return list.size - 1;
				}
			}
			while (i >= 0) {
				if (list.typeAtFast(i) == Token.EOF || list.channelAtFast(i) == channel) {
					return i;
				}
				i--;
			}
			return i;
		}
		if (i >= tokens.size()) {
			sync(i);
			if (i >= size()) {
				// the EOF token is on every channel
				return size() - 1;
			}
		}

		while (i >= 0) {
			Token token = tokens.get(i);
			if (token.getType() == Token.EOF || token.getChannel() == channel) {
				return i;
			}

			i--;
		}

		return i;
	}

	/** Collect all tokens on specified channel to the right of
	 *  the current token up until we see a token on {@link Lexer#DEFAULT_TOKEN_CHANNEL} or
	 *  EOF. If {@code channel} is {@code -1}, find any non default channel token.
	 */
	public List<Token> getHiddenTokensToRight(int tokenIndex, int channel) {
		lazyInit();
		if ( tokenIndex<0 || tokenIndex>=tokens.size() ) {
			throw new IndexOutOfBoundsException(tokenIndex+" not in 0.."+(tokens.size()-1));
		}

		int nextOnChannel =
			nextTokenOnChannel(tokenIndex + 1, Lexer.DEFAULT_TOKEN_CHANNEL);
		int to;
		int from = tokenIndex+1;
		// if none onchannel to right, nextOnChannel=-1 so set to = last token
		if ( nextOnChannel == -1 ) to = size()-1;
		else to = nextOnChannel;

		return filterForChannel(from, to, channel);
	}

	/** Collect all hidden tokens (any off-default channel) to the right of
	 *  the current token up until we see a token on {@link Lexer#DEFAULT_TOKEN_CHANNEL}
	 *  or EOF.
	 */
	public List<Token> getHiddenTokensToRight(int tokenIndex) {
		return getHiddenTokensToRight(tokenIndex, -1);
	}

	/** Collect all tokens on specified channel to the left of
	 *  the current token up until we see a token on {@link Lexer#DEFAULT_TOKEN_CHANNEL}.
	 *  If {@code channel} is {@code -1}, find any non default channel token.
	 */
	public List<Token> getHiddenTokensToLeft(int tokenIndex, int channel) {
		lazyInit();
		if ( tokenIndex<0 || tokenIndex>=tokens.size() ) {
			throw new IndexOutOfBoundsException(tokenIndex+" not in 0.."+(tokens.size()-1));
		}

		if (tokenIndex == 0) {
			// obviously no tokens can appear before the first token
			return null;
		}

		int prevOnChannel =
			previousTokenOnChannel(tokenIndex - 1, Lexer.DEFAULT_TOKEN_CHANNEL);
		if ( prevOnChannel == tokenIndex - 1 ) return null;
		// if none onchannel to left, prevOnChannel=-1 then from=0
		int from = prevOnChannel+1;
		int to = tokenIndex-1;

		return filterForChannel(from, to, channel);
	}

	/** Collect all hidden tokens (any off-default channel) to the left of
	 *  the current token up until we see a token on {@link Lexer#DEFAULT_TOKEN_CHANNEL}.
	 */
	public List<Token> getHiddenTokensToLeft(int tokenIndex) {
		return getHiddenTokensToLeft(tokenIndex, -1);
	}

	protected List<Token> filterForChannel(int from, int to, int channel) {
		List<Token> hidden = new ArrayList<>();
		if (tokens == fastTokens) {
			final TokenList list = fastTokens;
			for (int i = from; i <= to; i++) {
				int ch = list.channelAtFast(i);
				if (channel == -1 ? ch != Lexer.DEFAULT_TOKEN_CHANNEL : ch == channel) {
					hidden.add(list.getFast(i));
				}
			}
		}
		else {
			for (int i=from; i<=to; i++) {
				Token t = tokens.get(i);
				if ( channel==-1 ) {
					if ( t.getChannel()!= Lexer.DEFAULT_TOKEN_CHANNEL ) hidden.add(t);
				}
				else {
					if ( t.getChannel()==channel ) hidden.add(t);
				}
			}
		}
		if ( hidden.isEmpty() ) return null;
		return hidden;
	}

	@Override
    public String getSourceName() {	return tokenSource.getSourceName();	}

	/** Get the text of all tokens in this buffer. */
	@NotNull
	@Override
	public String getText() {
		return getText(Interval.of(0,size()-1));
	}

	@NotNull
	@Override
	public String getText(Interval interval) {
		int start = interval.a;
		int stop = interval.b;
		if ( start<0 || stop<0 ) return "";
		sync(stop);
        if ( stop>=tokens.size() ) stop = tokens.size()-1;

		StringBuilder buf = new StringBuilder();
		for (int i = start; i <= stop; i++) {
			Token t = tokens.get(i);
			if ( t.getType()==Token.EOF ) break;
			buf.append(t.getText());
		}
		return buf.toString();
    }

	@NotNull
	@Override
	public String getText(RuleContext ctx) {
		return getText(ctx.getSourceInterval());
	}

	@NotNull
    @Override
    public String getText(Object start, Object stop) {
        if ( start instanceof Token && stop instanceof Token ) {
            return getText(Interval.of(((Token)start).getTokenIndex(), ((Token)stop).getTokenIndex()));
        }

		return "";
    }

    /** Get all tokens from lexer until EOF. */
    public void fill() {
        lazyInit();
		final int blockSize = 1000;
		while (true) {
			int fetched = fetch(blockSize);
			if (fetched < blockSize) {
				return;
			}
		}
    }
}
