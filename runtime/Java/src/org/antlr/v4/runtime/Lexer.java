/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.dfa.DfaStats;
import org.antlr.v4.runtime.misc.IntegerStack;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;

import java.util.ArrayList;
import java.util.EmptyStackException;
import java.util.List;

/** A lexer is recognizer that draws input symbols from a character stream.
 *  lexer grammars result in a subclass of this object. A Lexer object
 *  uses simplified match() and error recovery mechanisms in the interest
 *  of speed.
 */
public abstract class Lexer extends Recognizer<Integer, LexerATNSimulator>
	implements TokenSource
{
	public static final int DEFAULT_MODE = 0;
	public static final int MORE = -2;
	public static final int SKIP = -3;

	public static final int DEFAULT_TOKEN_CHANNEL = Token.DEFAULT_CHANNEL;
	public static final int HIDDEN = Token.HIDDEN_CHANNEL;
	public static final int MIN_CHAR_VALUE = 0x0000;
	public static final int MAX_CHAR_VALUE = 0x10FFFF;

	private static final int FLAG_DEFAULT_SKIP = 1;
	private static final int FLAG_DEFAULT_PACKED = 2;
	private static final int FLAG_DEFAULT_CHANNEL = 4;
	private static final int FLAG_DEFAULT_LINE_POS = 8;

	/**
	 * Cached per-{@link Lexer} subclass capability bitmask:
	 * <ul>
	 *   <li>{@link #FLAG_DEFAULT_SKIP}: {@link #skip()} is inherited unmodified
	 *       from {@link Lexer}, allowing register-resident {@code -> skip} fusion.</li>
	 *   <li>{@link #FLAG_DEFAULT_PACKED}: {@link #nextToken()}, {@link #emit()},
	 *       {@link #emit(Token)}, {@link #emitEOF()}, and {@link #getCharIndex()}
	 *       are inherited unmodified from {@link Lexer}, allowing
	 *       {@link BufferedTokenStream} / {@link CommonTokenStream} to emit
	 *       packed SoA token metadata directly into {@link TokenList}.</li>
	 *   <li>{@link #FLAG_DEFAULT_CHANNEL}: {@link #setChannel(int)} is inherited
	 *       unmodified from {@link Lexer}, allowing discarded off-channel
	 *       {@code -> channel(c)} fast-skip and in-place advancement.</li>
	 *   <li>{@link #FLAG_DEFAULT_LINE_POS}: {@link #getLine()}, {@link #setLine(int)},
	 *       {@link #getCharPositionInLine()}, and {@link #setCharPositionInLine(int)}
	 *       are inherited unmodified from {@link Lexer}, allowing lazy line-free
	 *       packed scanning.</li>
	 * </ul>
	 */
	private static final ClassValue<Integer> LEXER_FAST_FLAGS = new ClassValue<Integer>() {
		@Override
		protected Integer computeValue(Class<?> type) {
			int flags = 0;
			try {
				if (type.getMethod("skip").getDeclaringClass() == Lexer.class) {
					flags |= FLAG_DEFAULT_SKIP;
				}
				if (type.getMethod("nextToken").getDeclaringClass() == Lexer.class
					&& type.getMethod("emit").getDeclaringClass() == Lexer.class
					&& type.getMethod("emit", Token.class).getDeclaringClass() == Lexer.class
					&& type.getMethod("emitEOF").getDeclaringClass() == Lexer.class
					&& type.getMethod("getCharIndex").getDeclaringClass() == Lexer.class) {
					flags |= FLAG_DEFAULT_PACKED;
				}
				if (type.getMethod("setChannel", int.class).getDeclaringClass() == Lexer.class) {
					flags |= FLAG_DEFAULT_CHANNEL;
				}
				if (type.getMethod("getLine").getDeclaringClass() == Lexer.class
					&& type.getMethod("setLine", int.class).getDeclaringClass() == Lexer.class
					&& type.getMethod("getCharPositionInLine").getDeclaringClass() == Lexer.class
					&& type.getMethod("setCharPositionInLine", int.class).getDeclaringClass() == Lexer.class) {
					flags |= FLAG_DEFAULT_LINE_POS;
				}
			}
			catch (NoSuchMethodException | SecurityException | LinkageError ignored) {
				// Conservatively leave bits unset.
			}
			return Integer.valueOf(flags);
		}
	};

	/** Per-instance cached fast-path bitmask for this concrete {@link Lexer} subclass. */
	private final int lexerFastFlags = LEXER_FAST_FLAGS.get(getClass()).intValue();

	final boolean isDefaultSkipEligible() { return (lexerFastFlags & FLAG_DEFAULT_SKIP) != 0; }
	final boolean isDefaultChannelEligible() { return (lexerFastFlags & FLAG_DEFAULT_CHANNEL) != 0; }
	final boolean isDefaultLinePosEligible() { return (lexerFastFlags & FLAG_DEFAULT_LINE_POS) != 0; }

	/**
	 * Compact (&lt;= 35 B {@code MaxInlineSize}) guard for in-place leading
	 * hidden-channel pre-scanning inside {@link CodePointLexerRunner}, where
	 * {@code _input} and {@code _interp} fast-DFA eligibility are already
	 * established by the enclosing matcher.
	 */
	final boolean isFastHiddenChannelEligible() {
		return (lexerFastFlags & (FLAG_DEFAULT_CHANNEL | FLAG_DEFAULT_PACKED))
				== (FLAG_DEFAULT_CHANNEL | FLAG_DEFAULT_PACKED)
			&& _factory == CommonTokenFactory.DEFAULT
			&& !LexerATNSimulator.debug;
	}

	/**
	 * Returns {@code true} if this {@link Lexer} subclass did not override the
	 * standard token-emission lifecycle methods ({@link #nextToken},
	 * {@link #emit()}, {@link #emit(Token)}, {@link #emitEOF},
	 * {@link #getCharIndex}). Immutable per lexer class.
	 */
	final boolean isDefaultPackedSubclass() {
		return (lexerFastFlags & FLAG_DEFAULT_PACKED) != 0;
	}

	/**
	 * Compact runtime-state check ({@code <= 35 B MaxInlineSize}) for callers
	 * that already verified {@link #isDefaultPackedSubclass()} and check
	 * {@code _input instanceof CodePointCharStream} immediately after entry.
	 */
	final boolean isDirectPackedRuntimeReady() {
		LexerATNSimulator interp = _interp;
		return _factory == CommonTokenFactory.DEFAULT
			&& interp != null
			&& interp.isFastDFAEligible()
			&& !LexerATNSimulator.debug;
	}

	/**
	 * Returns {@code true} when this lexer can safely emit 16-byte packed SoA
	 * token records directly into {@link TokenList} (unoverridden standard
	 * token lifecycle, {@link CommonTokenFactory#DEFAULT}, fast DFA eligible).
	 */
	final boolean isDirectPackedTokenEligible() {
		return (lexerFastFlags & FLAG_DEFAULT_PACKED) != 0
			&& _factory == CommonTokenFactory.DEFAULT
			&& _input instanceof CodePointCharStream
			&& _interp != null
			&& _interp.isFastDFAEligible()
			&& !LexerATNSimulator.debug;
	}

	/**
	 * Compact guard and token-start advance for in-place {@code -> skip} fusion
	 * in {@link CodePointLexerRunner}.
	 */
	final boolean tryFastSkipAdvance(org.antlr.v4.runtime.dfa.DFAState ds0,
									 int startIndex, int acceptIndex, int limit,
									 int acceptLine, int acceptCharPos)
	{
		if ((lexerFastFlags & FLAG_DEFAULT_SKIP) != 0 && ds0.isStaticLexerStart()
			&& acceptIndex > startIndex && acceptIndex < limit
			&& !_hitEOF && _type == Token.INVALID_TYPE && _token == null
			&& _channel == Token.DEFAULT_CHANNEL && _text == null
			&& _tokenStartCharIndex == startIndex) {
			_tokenStartCharIndex = acceptIndex;
			_tokenStartLine = acceptLine;
			_tokenStartCharPositionInLine = acceptCharPos;
			return true;
		}
		return false;
	}

	/**
	 * Compact guard and token-start advance for in-place discarded
	 * {@code -> channel(c)} fusion in {@link CodePointLexerRunner}.
	 */
	final boolean tryFastHiddenSkipAdvance(org.antlr.v4.runtime.dfa.DFAState ds0,
										   org.antlr.v4.runtime.dfa.DFAState acceptState,
										   org.antlr.v4.runtime.atn.LexerActionExecutor exec,
										   int keepChannel,
										   int startIndex, int acceptIndex, int limit,
										   int acceptLine, int acceptCharPos)
	{
		int singleCh = exec.getSingleChannel();
		if (singleCh < 0 || singleCh == keepChannel || acceptState.getPrediction() == Token.EOF) {
			return false;
		}
		if (isDirectPackedTokenEligible() && isDefaultChannelEligible()
			&& ds0.isStaticLexerStart()
			&& acceptIndex > startIndex && acceptIndex < limit
			&& !_hitEOF && _type == Token.INVALID_TYPE && _token == null
			&& _channel == Token.DEFAULT_CHANNEL && _text == null
			&& _tokenStartCharIndex == startIndex) {
			_tokenStartCharIndex = acceptIndex;
			_tokenStartLine = acceptLine;
			_tokenStartCharPositionInLine = acceptCharPos;
			return true;
		}
		return false;
	}

	public CharStream _input;
	protected Tuple2<? extends TokenSource, CharStream> _tokenFactorySourcePair;

	/** How to create token objects */
	protected TokenFactory _factory = CommonTokenFactory.DEFAULT;

	/** The goal of all lexer rules/methods is to create a token object.
	 *  This is an instance variable as multiple rules may collaborate to
	 *  create a single token.  nextToken will return this object after
	 *  matching lexer rule(s).  If you subclass to allow multiple token
	 *  emissions, then set this to the last token to be matched or
	 *  something nonnull so that the auto token emit mechanism will not
	 *  emit another token.
	 */
	public Token _token;

	/** What character index in the stream did the current token start at?
	 *  Needed, for example, to get the text for current token.  Set at
	 *  the start of nextToken.
	 */
	public int _tokenStartCharIndex = -1;

	/** The line on which the first character of the token resides */
	public int _tokenStartLine;

	/** The character position of first character within the line */
	public int _tokenStartCharPositionInLine;

	/** Once we see EOF on char stream, next token will be EOF.
	 *  If you have DONE : EOF ; then you see DONE EOF.
	 */
	public boolean _hitEOF;

	/** The channel number for the current token */
	public int _channel;

	/** The token type for the current token */
	public int _type;

	public final IntegerStack _modeStack = new IntegerStack();
	public int _mode = Lexer.DEFAULT_MODE;

	/** You can set the text for the current token to override what is in
	 *  the input char buffer.  Use setText() or can set this instance var.
	 */
	public String _text;

	/**
	 * Constructs a {@link Lexer} without an initial input stream. Callers must
	 * install an input stream via {@link #setInputStream(CharStream)} before
	 * tokenizing.
	 *
	 * @since 4.13.2.25
	 */
	public Lexer() {
		this._tokenFactorySourcePair = CommonToken.EMPTY_SOURCE;
	}

	/**
	 * Constructs a lexer that reads {@code input}.
	 *
	 * @param input character stream to tokenize
	 */
	public Lexer(CharStream input) {
		this._input = input;
		this._tokenFactorySourcePair = Tuple.create(this, input);
	}

	/**
	 * Rewinds {@link #_input} to 0 and clears the token, mode, and text state.
	 */
	public void reset() {
		// wack Lexer state variables
		if ( _input !=null ) {
			_input.seek(0); // rewind the input
		}
		_token = null;
		_type = Token.INVALID_TYPE;
		_channel = Token.DEFAULT_CHANNEL;
		_tokenStartCharIndex = -1;
		_tokenStartCharPositionInLine = -1;
		_tokenStartLine = -1;
		_text = null;

		_hitEOF = false;
		_mode = Lexer.DEFAULT_MODE;
		_modeStack.clear();

		if (_interp != null) {
			_interp.reset();
		}
	}

	/** Return a token from this source; i.e., match a token on the char
	 *  stream.
	 */
	@Override
	public Token nextToken() {
		final CharStream input = _input;
		if (input instanceof CodePointCharStream) {
			int res = CodePointLexerRunner.matchAndPrepare(this, (CodePointCharStream) input, -1);
			if (res == CodePointLexerRunner.NEEDS_EMIT) {
				emit();
				return _token;
			}
			return finishCodePointSlow((CodePointCharStream) input, res);
		}
		return nextTokenSlow(input);
	}

	private Token nextTokenSlow(CharStream input) {
		if (input == null) {
			throw new IllegalStateException("nextToken requires a non-null input stream.");
		}
		return nextTokenGeneric(input);
	}

	/**
	 * Cold continuation when {@link #nextToken()} hits EOF, requires fallback
	 * matching, unfused {@link #SKIP}/{@link #MORE}, error recovery, mid-token
	 * {@link #_input} swap, or custom {@link #_token}.
	 *
	 * <p>PERF: Kept as a single method above HotSpot's {@code FreqInlineSize}
	 * (325 bytes) so C2 never inlines cold EOF/recovery IR into
	 * {@link #nextToken()}.</p>
	 */
	final Token finishCodePointSlowForPacked(CodePointCharStream input, int res) {
		return finishCodePointSlow(input, res);
	}

	private Token finishCodePointSlow(CodePointCharStream input, int res) {
		if (res == CodePointLexerRunner.HIT_EOF) {
			emitEOF();
			return _token;
		}
		boolean continueMore = false;
		boolean skipFast = false;
		if (res == CodePointLexerRunner.FALLBACK_MATCH) {
			skipFast = true;
		}
		else {
			CharStream currentInput = _input;
			if (currentInput != input) {
				Token swapped = handleSwappedInput(currentInput, res);
				if (swapped != null) {
					return swapped;
				}
				input = (CodePointCharStream) currentInput;
				continueMore = _type != SKIP;
			}
			else {
				if (input.position >= input.size) {
					_hitEOF = true;
				}
				if (_type == Token.INVALID_TYPE) {
					_type = res;
				}
				if (_type != SKIP && _type != MORE) {
					if (_token == null) {
						emit();
					}
					return _token;
				}
				continueMore = _type == MORE;
			}
		}

		outer:
		while (true) {
			boolean useFallback = continueMore || skipFast;
			if (!continueMore) {
				if (_hitEOF) {
					emitEOF();
					return _token;
				}
				if (skipFast) {
					initFallbackTokenState(input);
				}
			}
			continueMore = false;
			skipFast = false;
			do {
				int ttype = Token.INVALID_TYPE;
				if (!useFallback) {
					try {
						ttype = CodePointLexerRunner.matchAndPrepare(this, input, -1);
					}
					catch (LexerNoViableAltException e) {
						ttype = handleNoViableAlt(e);
					}
					if (ttype == CodePointLexerRunner.NEEDS_EMIT) {
						emit();
						return _token;
					}
					if (ttype == CodePointLexerRunner.FALLBACK_MATCH) {
						useFallback = true;
						initFallbackTokenState(input);
					}
				}
				if (useFallback) {
					_type = Token.INVALID_TYPE;
					try {
						ttype = _interp.match(input, _mode);
					}
					catch (LexerNoViableAltException e) {
						ttype = handleNoViableAlt(e);
					}
				}
				CharStream currentInput = _input;
				if (currentInput != input) {
					Token swapped = handleSwappedInput(currentInput, ttype);
					if (swapped != null) {
						return swapped;
					}
					input = (CodePointCharStream) currentInput;
					if (_type == SKIP) {
						continue outer;
					}
					useFallback = true;
					continue;
				}
				if (input.position >= input.size) {
					_hitEOF = true;
				}
				if (_type == Token.INVALID_TYPE) {
					_type = ttype;
				}
				if (_type == SKIP) {
					continue outer;
				}
				useFallback = true;
			} while (_type == MORE);
			if (_token == null) {
				emit();
			}
			return _token;
		}
	}

	private void initFallbackTokenState(CodePointCharStream input) {
		final LexerATNSimulator interp = _interp;
		_token = null;
		_channel = Token.DEFAULT_CHANNEL;
		_tokenStartCharIndex = input.position;
		_tokenStartCharPositionInLine = interp.getCharPositionInLine();
		_tokenStartLine = interp.getLine();
		if (_text != null) {
			_text = null;
		}
	}

	/**
	 * Cold handler when a lexer action replaced {@link #_input} mid-token.
	 * Returns the finished token, or {@code null} to keep looping on the new
	 * {@link CodePointCharStream}.
	 */
	private Token handleSwappedInput(CharStream currentInput, int ttype) {
		if (currentInput.LA(1) == IntStream.EOF) {
			_hitEOF = true;
		}
		if (_type == Token.INVALID_TYPE) {
			_type = ttype;
		}
		if (_type == SKIP) {
			return currentInput instanceof CodePointCharStream ? null : nextTokenGeneric(currentInput);
		}
		if (_type == MORE) {
			return currentInput instanceof CodePointCharStream ? null : finishMoreGeneric(currentInput, _interp);
		}
		if (_token == null) {
			emit();
		}
		return _token;
	}

	private Token finishMoreGeneric(final CharStream markedInput, final LexerATNSimulator interp) {
		int tokenStartMarker = markedInput.mark();
		try {
			do {
				_type = Token.INVALID_TYPE;
				int ttype;
				try {
					ttype = interp.match(_input, _mode);
				}
				catch (LexerNoViableAltException e) {
					ttype = handleNoViableAlt(e);
				}
				if (_input.LA(1) == IntStream.EOF) {
					_hitEOF = true;
				}
				if (_type == Token.INVALID_TYPE) {
					_type = ttype;
				}
				if (_type == SKIP) {
					return nextToken();
				}
			} while (_type == MORE);
			if (_token == null) {
				emit();
			}
			return _token;
		}
		finally {
			markedInput.release(tokenStartMarker);
		}
	}

	private Token nextTokenGeneric(final CharStream markedInput) {
		// Mark start location in char stream so unbuffered streams are
		// guaranteed at least have text of current token
		int tokenStartMarker = markedInput.mark();
		try {
			final LexerATNSimulator interp = _interp;
			outer:
			while (true) {
				if (_hitEOF) {
					emitEOF();
					return _token;
				}

				_token = null;
				_channel = Token.DEFAULT_CHANNEL;
				_tokenStartCharIndex = _input.index();
				_tokenStartCharPositionInLine = interp.getCharPositionInLine();
				_tokenStartLine = interp.getLine();
				_text = null;
				do {
					_type = Token.INVALID_TYPE;
					int ttype;
					try {
						ttype = interp.match(_input, _mode);
					}
					catch (LexerNoViableAltException e) {
						ttype = handleNoViableAlt(e);
					}
					if (_input.LA(1) == IntStream.EOF) {
						_hitEOF = true;
					}
					if (_type == Token.INVALID_TYPE) {
						_type = ttype;
					}
					if (_type == SKIP) {
						continue outer;
					}
				} while (_type == MORE);
				if (_token == null) {
					emit();
				}
				return _token;
			}
		}
		finally {
			// make sure we release marker after match or
			// unbuffered char stream will keep buffering
			markedInput.release(tokenStartMarker);
		}
	}

	int handleNoViableAlt(LexerNoViableAltException e) {
		notifyListeners(e); // report error
		recover(e);
		return SKIP;
	}

	/** Instruct the lexer to skip creating a token for current lexer rule
	 *  and look for another token.  nextToken() knows to keep looking when
	 *  a lexer rule finishes with token set to SKIP_TOKEN.  Recall that
	 *  if token==null at end of any token rule, it creates one for you
	 *  and emits it.
	 */
	public void skip() {
		_type = SKIP;
	}

	/**
	 * Marks the current rule so the next rule continues the same token.
	 */
	public void more() {
		_type = MORE;
	}

	/**
	 * Sets the current lexer mode to {@code m}.
	 *
	 * @param m mode to make current
	 */
	public void mode(int m) {
		_mode = m;
	}

	/**
	 * Pushes the current mode and makes {@code m} current.
	 *
	 * @param m mode to push
	 */
	public void pushMode(int m) {
		if ( LexerATNSimulator.debug ) System.out.println("pushMode "+m);
		_modeStack.push(_mode);
		mode(m);
	}

	/**
	 * Pops a mode and makes it current.
	 *
	 * @return the mode now in effect
	 * @throws EmptyStackException when the mode stack is empty
	 */
	public int popMode() {
		if ( _modeStack.isEmpty() ) throw new EmptyStackException();
		if ( LexerATNSimulator.debug ) System.out.println("popMode back to "+ _modeStack.peek());
		mode( _modeStack.pop() );
		return _mode;
	}

	/**
	 * Returns {@link #_factory}.
	 *
	 * @return the token factory
	 */
	@Override
	public TokenFactory getTokenFactory() {
		return _factory;
	}

	/**
	 * Stores {@code factory} as {@link #_factory}.
	 *
	 * @param factory factory used by {@link #emit()}
	 */
	@Override
	public void setTokenFactory(TokenFactory factory) {
		this._factory = factory;
	}

	/** Set the char stream and reset the lexer */
	public void setInputStream(CharStream input) {
		LexerATNSimulator interp = getInterpreter();
		validateInputStream(interp != null ? interp.atn : null, input);

		this._input = null;
		this._tokenFactorySourcePair = CommonToken.EMPTY_SOURCE;
		reset();
		this._input = input;
		this._tokenFactorySourcePair = Tuple.create(this, _input);
	}

	protected void validateInputStream(ATN atn, CharStream input) {
		if (input == null || atn == null || !atn.hasUnicodeSMPTransitions()) {
			// This grammar should work with inputs that stream UTF-16 or Unicode code points.
			return;
		}

		if (!(input instanceof UnicodeCharStream) || !((UnicodeCharStream)input).supportsUnicodeCodePoints()) {
			throw new UnsupportedOperationException("The input stream does not support code points required for this grammar.");
		}
	}

	/**
	 * Returns {@link CharStream#getSourceName()} of {@link #_input}.
	 *
	 * @return the input source name
	 */
	@Override
	public String getSourceName() {
		return _input.getSourceName();
	}

	/**
	 * Returns {@link #_input}.
	 *
	 * @return the character stream
	 */
	@Override
	public CharStream getInputStream() {
		return _input;
	}

	/** By default does not support multiple emits per nextToken invocation
	 *  for efficiency reasons.  Subclass and override this method, nextToken,
	 *  and getToken (to push tokens into a list and pull from that list
	 *  rather than a single variable as this implementation does).
	 */
	public void emit(Token token) {
		//System.err.println("emit "+token);
		this._token = token;
	}

	/** The standard method called to automatically emit a token at the
	 *  outermost lexical rule.  The token object should point into the
	 *  char buffer start..stop.  If there is a text override in 'text',
	 *  use that to set the token's text.  Override this method to emit
	 *  custom Token objects or provide a new factory.
	 */
	public Token emit() {
		if (_factory != CommonTokenFactory.DEFAULT) {
			return emitWithFactory();
		}
		// PERF: Bypass invokeinterface TokenFactory.create -> covariant bridge ->
		// CommonTokenFactory.create (2 stack frames off the MaxInlineLevel cliff),
		// while still honoring getCharIndex() overrides via HotSpot CHA inlining.
		CommonToken ct = new CommonToken(_tokenFactorySourcePair, _type, _channel,
			_tokenStartCharIndex, getCharIndex() - 1,
			_tokenStartLine, _tokenStartCharPositionInLine);
		if (_text != null) {
			ct.text = _text;
		}
		emit(ct);
		return ct;
	}

	private Token emitWithFactory() {
		Token t = _factory.create(_tokenFactorySourcePair, _type, _text, _channel, _tokenStartCharIndex, getCharIndex() - 1,
			_tokenStartLine, _tokenStartCharPositionInLine);
		emit(t);
		return t;
	}

	/**
	 * Builds an EOF token at the current position and passes it to {@link #emit(Token)}.
	 *
	 * @return the EOF token
	 */
	public Token emitEOF() {
		int cpos = getCharPositionInLine();
		int line = getLine();
		int idx = _input instanceof CodePointCharStream
			? ((CodePointCharStream) _input).position
			: _input.index();
		Token eof;
		if (_factory == CommonTokenFactory.DEFAULT) {
			eof = new CommonToken(_tokenFactorySourcePair, Token.EOF, Token.DEFAULT_CHANNEL, idx, idx - 1, line, cpos);
		}
		else {
			eof = _factory.create(_tokenFactorySourcePair, Token.EOF, null, Token.DEFAULT_CHANNEL, idx, idx - 1, line, cpos);
		}
		emit(eof);
		return eof;
	}

	/**
	 * Returns the line reported by the lexer interpreter.
	 *
	 * @return the current line
	 */
	@Override
	public int getLine() {
		return _interp.getLine();
	}

	/**
	 * Returns the character position reported by the lexer interpreter.
	 *
	 * @return the character position in the line
	 */
	@Override
	public int getCharPositionInLine() {
		return _interp.getCharPositionInLine();
	}

	/**
	 * Sets the interpreter line to {@code line}.
	 *
	 * @param line line number to store
	 */
	public void setLine(int line) {
		_interp.setLine(line);
	}

	/**
	 * Sets the interpreter character position to {@code charPositionInLine}.
	 *
	 * @param charPositionInLine character position in the line
	 */
	public void setCharPositionInLine(int charPositionInLine) {
		_interp.setCharPositionInLine(charPositionInLine);
	}

	/** What is the index of the current character of lookahead? */
	public int getCharIndex() {
		CharStream input = _input;
		return input instanceof CodePointCharStream
			? ((CodePointCharStream) input).position
			: input.index();
	}

	/** Return the text matched so far for the current token or any
	 *  text override.
	 */
	public String getText() {
		if ( _text !=null ) {
			return _text;
		}
		return getInterpreter().getText(_input);
	}

	/** Set the complete text of this token; it wipes any previous
	 *  changes to the text.
	 */
	public void setText(String text) {
		this._text = text;
	}

	/** Override if emitting multiple tokens. */
	public Token getToken() { return _token; }

	/**
	 * Stores {@code _token} as the current token.
	 *
	 * @param _token token returned by {@link #getToken()}
	 */
	public void setToken(Token _token) {
		this._token = _token;
	}

	/**
	 * Sets the type of the token currently being matched.
	 *
	 * @param ttype token type to store
	 */
	public void setType(int ttype) {
		_type = ttype;
	}

	/**
	 * Returns the type of the token currently being matched.
	 *
	 * @return {@link #_type}
	 */
	public int getType() {
		return _type;
	}

	/**
	 * Sets the channel of the token currently being matched.
	 *
	 * @param channel channel to store
	 */
	public void setChannel(int channel) {
		_channel = channel;
	}

	/**
	 * Returns the channel of the token currently being matched.
	 *
	 * @return {@link #_channel}
	 */
	public int getChannel() {
		return _channel;
	}

	/**
	 * Returns channel names. This implementation returns {@code null}.
	 *
	 * @return {@code null}
	 */
	@Nullable
	public String[] getChannelNames() {
		return null;
	}

	/**
	 * Returns mode names. This implementation returns {@code null}.
	 *
	 * @return {@code null}
	 */
	@Nullable
	public String[] getModeNames() {
		return null;
	}

	/** Used to print out token names like ID during debugging and
	 *  error reporting.  The generated parsers implement a method
	 *  that overrides this to point to their String[] tokenNames.
	 */
	@Override
	@Deprecated
	public String[] getTokenNames() {
		return null;
	}

	/** Return a list of all Token objects in input char stream.
	 *  Forces load of all tokens. Does not include EOF token.
	 */
	public List<? extends Token> getAllTokens() {
		List<Token> tokens = new ArrayList<>();
		Token t = nextToken();
		while ( t.getType()!=Token.EOF ) {
			tokens.add(t);
			t = nextToken();
		}
		return tokens;
	}

	/**
	 * Consumes one character after a lexer match failure, unless the input is at EOF.
	 * @param e the match failure being recovered from
	 */
	public void recover(LexerNoViableAltException e) {
		if (_input.LA(1) != IntStream.EOF) {
			// skip a char and try again
			getInterpreter().consume(_input);
		}
	}

	/**
	 * Reports {@code e} to the error listeners with the text from the token start through the input index.
	 * @param e the match failure to report
	 */
	public void notifyListeners(LexerNoViableAltException e) {
		String text = _input.getText(Interval.of(_tokenStartCharIndex, _input.index()));
		String msg = "token recognition error at: '"+ getErrorDisplay(text) + "'";

		ANTLRErrorListener<? super Integer> listener = getErrorListenerDispatch();
		listener.syntaxError(this, null, _tokenStartLine, _tokenStartCharPositionInLine, msg, e);
	}

	/**
	 * Returns {@code s} with each character passed through {@link #getErrorDisplay(int)}.
	 * @param s text to display
	 * @return the escaped text
	 */
	public String getErrorDisplay(String s) {
		StringBuilder buf = new StringBuilder();
		for (char c : s.toCharArray()) {
			buf.append(getErrorDisplay(c));
		}
		return buf.toString();
	}

	/**
	 * Returns a display form of {@code c}. EOF, newline, tab, and CR use {@code <EOF>}, {@code \\n}, {@code \\t}, and {@code \\r}.
	 *
	 * @param c character to display
	 * @return the display text
	 */
	public String getErrorDisplay(int c) {
		String s = String.valueOf((char)c);
		switch ( c ) {
			case Token.EOF :
				s = "<EOF>";
				break;
			case '\n' :
				s = "\\n";
				break;
			case '\t' :
				s = "\\t";
				break;
			case '\r' :
				s = "\\r";
				break;
		}
		return s;
	}

	/**
	 * Returns {@link #getErrorDisplay(int)} of {@code c} wrapped in single quotes.
	 *
	 * @param c character to display
	 * @return the quoted display text
	 */
	public String getCharErrorDisplay(int c) {
		String s = getErrorDisplay(c);
		return "'"+s+"'";
	}

	/** Lexers can normally match any char in it's vocabulary after matching
	 *  a token, so do the easy thing and just kill a character and hope
	 *  it all works out.  You can instead use the rule invocation stack
	 *  to do sophisticated error recovery if you are in a fragment rule.
	 */
	/**
	 * Consume one character and resync. Uses
	 * {@link LexerATNSimulator#consume(CharStream)} so line and column advance
	 * the same way as {@link #recover(LexerNoViableAltException)}. Does not
	 * consume EOF.
	 */
	public void recover(RecognitionException re) {
		if (_input.LA(1) != IntStream.EOF) {
			getInterpreter().consume(_input);
		}
	}

	/**
	 * Collects an immutable pull-based {@link DfaStats} telemetry snapshot over
	 * this lexer's mode DFAs with mode names attached.
	 *
	 * @return pull-based lexer DFA statistics snapshot
	 * @since 4.13.2.24
	 */
	@NotNull
	public DfaStats getDfaStats() {
		ATN atn = getATN();
		return atn != null ? atn.getDfaStats(getModeNames()) : DfaStats.fromDfas(null, true, null, 0, 0L, 0L);
	}
}
