/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SerializedATN;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarAST;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STErrorListener;
import org.stringtemplate.v4.STGroup;

/**
 * Abstract target language backend defining code-generation escaping, typing,
 * template loading, and opt-in runtime capability flags.
 */
public abstract class Target {
	/** For pure strings of Java 16-bit Unicode char, how can we display
	 *  it in the target language as a literal.  Useful for dumping
	 *  predicates and such that may refer to chars that need to be escaped
	 *  when represented as strings.  Also, templates need to be escaped so
	 *  that the target language can hold them as a string.
	 *  <p>
	 *  I have defined (via the constructor) the set of typical escapes,
	 *  but your {@link Target} subclass is free to alter the translated chars
	 *  or add more definitions.  This is non-static so each target can have
	 *  a different set in memory at same time.
	 */
	protected String[] targetCharValueEscape = new String[255];

	/**
	 * Code generator that owns this target.
	 */
	protected final CodeGenerator gen;
	private final String language;
	private STGroup templates;

	/**
	 * Stores the owning generator and language name, and installs the default character escapes.
	 * @param gen code generator that owns this target
	 * @param language grammar {@code language} option value
	 */
	protected Target(CodeGenerator gen, String language) {
		targetCharValueEscape['\n'] = "\\n";
		targetCharValueEscape['\r'] = "\\r";
		targetCharValueEscape['\t'] = "\\t";
		targetCharValueEscape['\b'] = "\\b";
		targetCharValueEscape['\f'] = "\\f";
		targetCharValueEscape['\\'] = "\\\\";
		targetCharValueEscape['\''] = "\\'";
		targetCharValueEscape['"'] = "\\\"";
		this.gen = gen;
		this.language = language;
	}

	/**
	 * Returns the code generator that owns this target.
	 * @return owning code generator
	 */
	public CodeGenerator getCodeGenerator() {
		return gen;
	}

	/**
	 * Returns the grammar language name this target implements.
	 * @return language name passed to the constructor
	 */
	public String getLanguage() {
		return language;
	}

	/**
	 * Returns the target template group, loading it on first use.
	 * @return code-generation templates
	 */
	@NotNull
	public STGroup getTemplates() {
		if (templates == null) {
			templates = loadTemplates();
		}

		return templates;
	}

	/**
	 * Writes one rendered template to {@code fileName}.
	 * @param g grammar being generated
	 * @param outputFileST rendered output template
	 * @param fileName target file name
	 */
	protected void genFile(Grammar g, ST outputFileST, String fileName)
	{
		getCodeGenerator().write(outputFileST, fileName);
	}

	/** Get a meaningful name for a token type useful during code generation.
	 *  Literals without associated names are converted to the string equivalent
	 *  of their integer values. Used to generate x==ID and x==34 type comparisons
	 *  etc...  Essentially we are looking for the most obvious way to refer
	 *  to a token type in the generated code.
	 */
	public String getTokenTypeAsTargetLabel(Grammar g, int ttype) {
		String name = g.getTokenName(ttype);
		// If name is not valid, return the token type instead
		if ( Grammar.INVALID_TOKEN_NAME.equals(name) ) {
			return String.valueOf(ttype);
		}

		return name;
	}

	/**
	 * Returns a target label for each token type.
	 * @param g grammar that names the token types
	 * @param ttypes token types to label
	 * @return labels parallel to {@code ttypes}
	 */
	public String[] getTokenTypesAsTargetLabels(Grammar g, int[] ttypes) {
		String[] labels = new String[ttypes.length];
		for (int i=0; i<ttypes.length; i++) {
			labels[i] = getTokenTypeAsTargetLabel(g, ttypes[i]);
		}
		return labels;
	}

	/** Given a random string of Java unicode chars, return a new string with
	 *  optionally appropriate quote characters for target language and possibly
	 *  with some escaped characters.  For example, if the incoming string has
	 *  actual newline characters, the output of this method would convert them
	 *  to the two char sequence \n for Java, C, C++, ...  The new string has
	 *  double-quotes around it as well.  Example String in memory:
	 *
	 *     a"[newlinechar]b'c[carriagereturnchar]d[tab]e\f
	 *
	 *  would be converted to the valid Java s:
	 *
	 *     "a\"\nb'c\rd\te\\f"
	 *
	 *  or
	 *
	 *     a\"\nb'c\rd\te\\f
	 *
	 *  depending on the quoted arg.
	 */
	public String getTargetStringLiteralFromString(String s, boolean quoted) {
		if ( s==null ) {
			return null;
		}

		StringBuilder buf = new StringBuilder();
		if ( quoted ) {
			buf.append('"');
		}
		for (int i=0; i<s.length(); ) {
			int c = s.codePointAt(i);
			if ( c!='\'' && // don't escape single quotes in strings for java
				 c<targetCharValueEscape.length &&
				 targetCharValueEscape[c]!=null )
			{
				buf.append(targetCharValueEscape[c]);
			}
			else if (shouldUseUnicodeEscapeForCodePointInDoubleQuotedString(c)) {
				// c is the code point. i is only its index in the string.
				appendUnicodeEscapedCodePoint(c, buf);
			}
			else
			{
				buf.appendCodePoint(c);
			}
			i += Character.charCount(c);
		}
		if ( quoted ) {
			buf.append('"');
		}
		return buf.toString();
	}

	/**
	 * Escape the Unicode code point appropriately for this language
	 * and append the escaped value to {@code sb}.
	 */
	abstract protected void appendUnicodeEscapedCodePoint(int codePoint, StringBuilder sb);

	/**
	 * Converts {@code s} to a quoted target string literal.
	 * @param s text to convert; may be {@code null}
	 * @return quoted literal, or {@code null} when {@code s} is {@code null}
	 */
	public String getTargetStringLiteralFromString(String s) {
		return getTargetStringLiteralFromString(s, true);
	}

	/**
	 * Convert from an ANTLR string literal found in a grammar file to an
	 * equivalent string literal in the target language.
	 */
	public abstract String getTargetStringLiteralFromANTLRStringLiteral(
		CodeGenerator generator,
		String literal, boolean addQuotes);

	/**
	 * Returns whether {@code codePoint} must be Unicode-escaped inside a double-quoted string.
	 * Control characters, backslash, and non-ASCII code points are escaped.
	 * @param codePoint code point already excluded from the short-escape table
	 * @return {@code true} when a Unicode escape is required
	 */
	protected boolean shouldUseUnicodeEscapeForCodePointInDoubleQuotedString(int codePoint) {
		// We don't want anyone passing 0x0A (newline) or 0x22
		// (double-quote) here because Java treats \\u000A as
		// a literal newline and \\u0022 as a literal
		// double-quote, so Unicode escaping doesn't help.
		assert codePoint != 0x0A && codePoint != 0x22;

		return
			codePoint < 0x20  || // control characters up to but not including space
			codePoint == 0x5C || // backslash
			codePoint >= 0x7F;   // DEL and beyond (keeps source code 7-bit US-ASCII)
	}

	/** Assume 16-bit char */
	public abstract String encodeIntAsCharEscape(int v);

	/**
	 * Appends the target character escape for {@code v} directly into
	 * {@code out} without allocating an intermediate {@link String} when
	 * overridden by a target implementation.
	 *
	 * @param out destination buffer
	 * @param v 16-bit serialized ATN value ({@code 0..65535})
	 * @since 4.13.2.25
	 */
	public void appendIntAsCharEscape(StringBuilder out, int v) {
		out.append(encodeIntAsCharEscape(v));
	}

	/**
	 * Returns a loop label derived from the token index of {@code ast}.
	 * @param ast loop root
	 * @return label such as {@code loop} plus the token index
	 */
	public String getLoopLabel(GrammarAST ast) {
		return "loop"+ ast.token.getTokenIndex();
	}

	/**
	 * Returns a loop-counter name derived from the token index of {@code ast}.
	 * @param ast loop root
	 * @return name such as {@code cnt} plus the token index
	 */
	public String getLoopCounter(GrammarAST ast) {
		return "cnt"+ ast.token.getTokenIndex();
	}

	/**
	 * Renders the {@code ListLabelName} template for {@code label}.
	 * @param label element label
	 * @return target list variable name
	 */
	public String getListLabel(String label) {
		return TargetTemplateSupport.getListLabel(this, label);
	}

	/**
	 * Returns the context type name for {@code r}, using the lexer or parser template suffix.
	 * @param r rule whose context type is required
	 * @return context type name
	 */
	public String getRuleFunctionContextStructName(Rule r) {
		return TargetTemplateSupport.getRuleFunctionContextStructName(this, r);
	}

	/**
	 * Returns the context type name for an alternative label.
	 * @param label alternative label
	 * @return capitalized label plus the rule-context suffix
	 */
	public String getAltLabelContextStructName(String label) {
		return TargetTemplateSupport.getAltLabelContextStructName(this, label);
	}

	/** If we know which actual function, we can provide the actual ctx type.
	 *  This will contain implicit labels etc...  From outside, though, we
	 *  see only ParserRuleContext unless there are externally visible stuff
	 *  like args, locals, explicit labels, etc...
	 */
	public String getRuleFunctionContextStructName(RuleFunction function) {
		return TargetTemplateSupport.getRuleFunctionContextStructName(this, function);
	}

	// should be same for all refs to same token like ctx.ID within single rule function
	// for literals like 'while', we gen _s<ttype>
	/**
	 * Returns the implicit label for an unlabeled token reference.
	 * String literals use {@code s} plus the token type.
	 * @param tokenName token name or literal
	 * @return implicit label
	 */
	public String getImplicitTokenLabel(String tokenName) {
		return TargetTemplateSupport.getImplicitTokenLabel(this, tokenName);
	}

	// x=(A|B)
	/**
	 * Returns the implicit label for an unlabeled set such as {@code x=(A|B)}.
	 * @param id set identifier
	 * @return rendered {@code ImplicitSetLabel} template
	 */
	public String getImplicitSetLabel(String id) {
		return TargetTemplateSupport.getImplicitSetLabel(this, id);
	}

	/**
	 * Returns the implicit label for an unlabeled rule reference.
	 * @param ruleName referenced rule
	 * @return rendered {@code ImplicitRuleLabel} template
	 */
	public String getImplicitRuleLabel(String ruleName) {
		return TargetTemplateSupport.getImplicitRuleLabel(this, ruleName);
	}

	/**
	 * Returns the list name for element {@code name}.
	 * @param name element name
	 * @return rendered {@code ElementListName} template
	 */
	public String getElementListName(String name) {
		ST st = getTemplates().getInstanceOf("ElementListName");
		st.add("elemName", getElementName(name));
		return st.render();
	}

	/**
	 * Returns the target name for a wildcard, rule, or token element.
	 * A wildcard becomes {@code _wild}.
	 * @param name element text
	 * @return target element name
	 */
	public String getElementName(String name) {
		if (".".equals(name)) {
			return "_wild";
		}

		if ( getCodeGenerator().g.getRule(name)!=null ) return name;
		int ttype = getCodeGenerator().g.getTokenType(name);
		if ( ttype==Token.INVALID_TYPE ) return name;
		return getTokenTypeAsTargetLabel(getCodeGenerator().g, ttype);
	}

	/** Generate TParser.java and TLexer.java from T.g4 if combined, else
	 *  just use T.java as output regardless of type.
	 */
	public String getRecognizerFileName(boolean header) {
		return TargetTemplateSupport.getFileName(this, gen.g.getRecognizerName());
	}

	/** A given grammar T, return the listener name such as
	 *  TListener.java, if we're using the Java target.
 	 */
	public String getListenerFileName(boolean header) {
		assert gen.g.name != null;
		return TargetTemplateSupport.getFileName(this, gen.g.name + "Listener");
	}

	/** A given grammar T, return the visitor name such as
	 *  TVisitor.java, if we're using the Java target.
 	 */
	public String getVisitorFileName(boolean header) {
		assert gen.g.name != null;
		return TargetTemplateSupport.getFileName(this, gen.g.name + "Visitor");
	}

	/** A given grammar T, return a blank listener implementation
	 *  such as TBaseListener.java, if we're using the Java target.
 	 */
	public String getBaseListenerFileName(boolean header) {
		assert gen.g.name != null;
		return TargetTemplateSupport.getFileName(this, gen.g.name + "BaseListener");
	}

	/** A given grammar T, return a blank listener implementation
	 *  such as TBaseListener.java, if we're using the Java target.
 	 */
	public String getBaseVisitorFileName(boolean header) {
		assert gen.g.name != null;
		return TargetTemplateSupport.getFileName(this, gen.g.name + "BaseVisitor");
	}

	/**
	 * Gets the maximum number of 16-bit unsigned integers that can be encoded
	 * in a single segment of the serialized ATN.
	 *
	 * @see SerializedATN#getSegments
	 *
	 * @return the serialized ATN segment limit
	 */
	public int getSerializedATNSegmentLimit() {
		return Integer.MAX_VALUE;
	}

	/** How many bits should be used to do inline token type tests? Java assumes
	 *  a 64-bit word for bitsets.  Must be a valid wordsize for your target like
	 *  8, 16, 32, 64, etc...
	 *
	 *  @since 4.5
	 */
	public int getInlineTestSetWordSize() {
		return 64;
	}

	/**
	 * Returns whether {@code idNode} is a visible name that clashes in generated code.
	 * Option names and lexer-command names are ignored.
	 * @param idNode grammar identifier
	 * @return {@code true} when the identifier must be avoided
	 */
	public boolean grammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode) {
		switch (idNode.getParent().getType()) {
			case ANTLRParser.ASSIGN:
				switch (idNode.getParent().getParent().getType()) {
					case ANTLRParser.ELEMENT_OPTIONS:
					case ANTLRParser.OPTIONS:
						return false;

					default:
						break;
				}

				break;

			case ANTLRParser.AT:
			case ANTLRParser.ELEMENT_OPTIONS:
				return false;

			case ANTLRParser.LEXER_ACTION_CALL:
				if (idNode.getChildIndex() == 0) {
					// first child is the command name which is part of the ANTLR language
					return false;
				}

				// arguments to the command should be checked
				break;

			default:
				break;
		}

		return visibleGrammarSymbolCausesIssueInGeneratedCode(idNode);
	}

	/**
	 * Returns whether a visible identifier clashes with a target reserved word.
	 * @param idNode grammar identifier that is not an option or command name
	 * @return {@code true} when the identifier clashes
	 */
	protected abstract boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode);

	/**
	 * Creates the {@link STErrorListener} forwarding StringTemplate diagnostics
	 * to this target's {@link org.antlr.v4.tool.ErrorManager}.
	 *
	 * @return error listener bound to this target's code generator
	 * @since 4.13.2.25
	 */
	@NotNull
	protected STErrorListener createTemplateErrorListener() {
		return TargetTemplateSupport.createErrorListener(this);
	}

	/**
	 * Loads {@code <language>.stg} and registers the default number and string renderers.
	 * @return newly loaded template group
	 */
	@NotNull
	protected STGroup loadTemplates() {
		return TargetTemplateSupport.loadTemplates(this);
	}

	/**
	 * Returns whether this target generates a default base listener class.
	 *
	 * @return {@code true} if a base listener implementation should be emitted
	 * @since 4.3
	 */
	public boolean wantsBaseListener() {
		return true;
	}

	/**
	 * Returns whether this target generates a default base visitor class.
	 *
	 * @return {@code true} if a base visitor implementation should be emitted
	 * @since 4.3
	 */
	public boolean wantsBaseVisitor() {
		return true;
	}

	/**
	 * Returns whether the target language supports method overloading.
	 *
	 * @return {@code true} if overloaded methods are supported by this target
	 * @since 4.3
	 */
	public boolean supportsOverloadedMethods() {
		return true;
	}

	/**
	 * Returns whether this target requires separate header files (for example
	 * C/C++ {@code .h} files). Override in targets that emit headers.
	 *
	 * @return {@code true} if header files are required; {@code false} by default
	 * @since 4.6
	 */
	public boolean needsHeader() {
		return false;
	}

	/**
	 * Returns {@code true} if this target's templates support compact
	 * single-token LL(1) star-loop emission (suppressing {@code loopExpr} when
	 * {@link org.antlr.v4.codegen.model.LL1StarBlockSingleAlt#getSingleTokenMatch()}
	 * is non-null).
	 *
	 * @return {@code true} if compact single-token LL(1) star loops are supported
	 * @since 4.13.2.19
	 */
	public boolean supportsCompactSingleTokenStarLoop() {
		return false;
	}

	/**
	 * Returns {@code true} if this target's templates consume
	 * {@link org.antlr.v4.codegen.model.LL1AltBlock#altTests} (and its
	 * accompanying {@code _la} local declaration).
	 *
	 * @return {@code true} if compact LL(1) alternative tests are supported
	 * @since 4.13.2.19
	 */
	public boolean supportsCompactLL1AltTests() {
		return false;
	}

	/**
	 * Returns {@code true} if this target's templates support flat single-switch
	 * {@code action()} and {@code sempred()} dispatch via
	 * {@link org.antlr.v4.codegen.model.Recognizer#flatSempreds} and
	 * {@link org.antlr.v4.codegen.model.Lexer#flatActions}.
	 *
	 * @return {@code true} if flat action/sempred dispatch is supported
	 * @since 4.13.2.20
	 */
	public boolean supportsFlatActionAndSempredDispatch() {
		return false;
	}

	/**
	 * Returns {@code true} if this target's templates support compact packed
	 * metadata string tables ({@code packedRuleNames}, {@code packedLiteralNames},
	 * {@code packedSymbolicNames}) and helper-built {@code tokenNames}.
	 *
	 * @return {@code true} if compact packed metadata tables are supported
	 * @since 4.13.2.20
	 */
	public boolean supportsCompactMetadataTables() {
		return false;
	}

	/**
	 * Returns {@code true} if this target's templates support compact
	 * single-line context class getters, constructors, and dispatch methods.
	 *
	 * @return {@code true} if compact context-class formatting is supported
	 * @since 4.13.2.20
	 */
	public boolean supportsCompactContextClasses() {
		return false;
	}

	/**
	 * Returns {@code true} if this target's templates support deferred context
	 * allocation for LL(*) {@code AltBlock} and left-recursive rules via
	 * {@code _syncPredictDeferred}.
	 *
	 * @return {@code true} if deferred alt-block context allocation is supported
	 * @since 4.13.2.20
	 */
	public boolean supportsDeferredAltBlockContext() {
		return false;
	}

	/**
	 * Returns {@code true} if this target's templates support fused
	 * {@code setState} + match helpers ({@code _match(state, ttype)},
	 * {@code _matchEOF(state)}, {@code _matchWildcard(state)},
	 * {@code _matchSet2}, {@code _matchSetMask}, and {@code _lt1(state)}).
	 *
	 * @return {@code true} if fused state-and-match helpers are supported
	 * @since 4.13.2.20
	 */
	public boolean supportsFusedStateMatch() {
		return false;
	}

	/**
	 * Returns {@code true} if this target's templates support compact
	 * single-token optional matching via {@code _matchOpt(...)} and
	 * {@code _matchOptPredict(...)}.
	 *
	 * @return {@code true} if compact single-token optional matching is supported
	 * @since 4.13.2.20
	 */
	public boolean supportsCompactSingleTokenOpt() {
		return false;
	}

	/**
	 * Returns {@code true} if this target's templates support exact
	 * Modified-UTF-8 65535-byte {@link org.antlr.v4.codegen.model.SerializedATN}
	 * segmentation and wider literal line wrapping.
	 *
	 * @return {@code true} if exact Modified-UTF-8 ATN segmentation is supported
	 * @since 4.13.2.20
	 */
	public boolean supportsExactUtf8ATNSegments() {
		return false;
	}

	/**
	 * Returns {@code true} if this target's templates support compact
	 * alternative block emission (omitting redundant nested braces inside
	 * already-braced blocks, blank template slots, and verbose switch-case
	 * formatting).
	 *
	 * @return {@code true} if compact alternative blocks are supported
	 * @since 4.13.2.20
	 */
	public boolean supportsCompactAltBlocks() {
		return false;
	}

	/**
	 * Returns {@code true} if this target's templates support compact rule
	 * entry via {@code _enter} / {@code _enter1}.
	 *
	 * @return {@code true} if compact rule-entry helpers are supported
	 * @since 4.13.2.20
	 */
	public boolean supportsCompactRuleEntry() {
		return false;
	}

	/**
	 * Returns {@code true} if this target's templates support verified LL(1)
	 * consumption ({@code _consumeVerified(state, ttype)} for verified non-EOF
	 * token matches and {@code _consume(state)} for verified inner non-EOF set
	 * matches where no {@code enterOuterAlt} call intervenes).
	 *
	 * @return {@code true} if verified LL(1) consumption helpers are supported
	 * @since 4.13.2.21
	 */
	public boolean supportsVerifiedLL1Consume() {
		return false;
	}

	/**
	 * Returns {@code true} if this target's templates support fused
	 * {@code _syncLa(state)} lookahead capture on LL(1) choices and loops.
	 *
	 * @return {@code true} if fused {@code _syncLa} capture is supported
	 * @since 4.13.2.21
	 */
	public boolean supportsCompactSyncLa() {
		return false;
	}

	/**
	 * Returns {@code true} if this target's templates support compact
	 * {@code _inMask(...)} bitmask helpers and inline-equality-first ordering
	 * in {@link org.antlr.v4.codegen.model.TestSetInline}.
	 *
	 * @return {@code true} if compact bitmask set tests are supported
	 * @since 4.13.2.21
	 */
	public boolean supportsCompactBitmaskTests() {
		return false;
	}

	/**
	 * Returns {@code true} if this target's templates support emitting 2-arm
	 * {@link org.antlr.v4.codegen.model.AltBlock} choices as compact
	 * {@code if / else if} branches instead of a {@code switch}.
	 *
	 * @return {@code true} if 2-alternative {@code if / else if} lowering is supported
	 * @since 4.13.2.21
	 */
	public boolean supportsCompactTwoAltSwitch() {
		return false;
	}

	/**
	 * Returns {@code true} if this target's templates support fused
	 * {@code _enterDeferredAlt} / {@code _enterDeferredSyncAlt} /
	 * {@code _enterRecAlt} / {@code _enterDeferredError} /
	 * {@code _enterRecDeferredError} helpers.
	 *
	 * @return {@code true} if fused deferred alternative-entry helpers are supported
	 * @since 4.13.2.21
	 */
	public boolean supportsFusedDeferredAltEntry() {
		return false;
	}

	/**
	 * Returns {@code true} if this target's templates support deferred choice
	 * sync ({@code _laAt(state)} / {@code _syncChoiceMiss()}) on non-nullable
	 * {@link org.antlr.v4.codegen.model.LL1AltBlock} choices (locked in P1.5
	 * to exact non-nullable {@code LL1AltBlock}s; never extended to loops,
	 * optionals, or epsilon blocks).
	 *
	 * @return {@code true} if deferred choice sync is supported
	 * @since 4.13.2.21
	 */
	public boolean supportsDeferredChoiceSync() {
		return false;
	}

	/**
	 * Returns {@code true} if this target's templates support lowering
	 * left-recursive precedence predicates directly to inline {@code _p > N}
	 * checks and pruning synthetic precedence predicates from generated
	 * {@code sempred()} dispatch tables.
	 *
	 * @return {@code true} if direct inline precedence checks are supported
	 * @since 4.13.2.24
	 */
	public boolean supportsDirectPrecedenceCheck() {
		return false;
	}

	/**
	 * Returns {@code true} if this target's templates emit concise listener and
	 * visitor files (keeping class-level Javadoc while omitting repetitive
	 * per-method boilerplate Javadoc).
	 *
	 * @return {@code true} if concise listener and visitor emission is supported
	 * @since 4.13.2.24
	 */
	public boolean supportsCompactListenerAndVisitor() {
		return false;
	}

	/**
	 * Returns the preferred target line-wrapping width (in characters) used
	 * when rendering wrapped token, rule, channel, and mode tables.
	 *
	 * @return target line-wrapping width in characters (defaults to {@code 72})
	 * @since 4.13.2.24
	 */
	public int getCompactLineWidth() {
		return 72;
	}

	/**
	 * Returns {@code true} if this target's templates support compact
	 * bytecode-equivalent control-flow formatting (cuddled {@code catch/finally}
	 * and {@code else}, packed {@code case} labels, {@code for}-form LL(1)/LL(*)
	 * star loops, dead {@code int _alt} pruning, and safe single-line statement
	 * grouping via {@link org.antlr.v4.codegen.model.InlineOpGroup}).
	 *
	 * @return {@code true} if compact bytecode-equivalent control-flow formatting is supported
	 * @since 4.13.2.24
	 */
	public boolean supportsCompactControlFlow() {
		return false;
	}

	/**
	 * Returns {@code true} if the target supports optimized left-recursive rule
	 * lowering ({@link org.antlr.v4.runtime.Parser#_setRecStop()} in place of
	 * {@code _ctx.stop = _input.LT(-1);} when user actions do not reference
	 * {@code _input}, and eliding dead {@code _prevctx} locals when no
	 * left-recursive rule reference labels, labeled primary alternatives, or
	 * user actions reference {@code _prevctx}). Defaults to {@code false} so
	 * non-Java targets remain bit-identical.
	 *
	 * @return {@code true} when fast left-recursive rule lowering is supported
	 * @since 4.13.2.24
	 */
	public boolean supportsFastLeftRecursiveRule() {
		return false;
	}

	/**
	 * Returns {@code true} if the target supports statically proven direct
	 * precedence-switch dispatch in left-recursive {@link org.antlr.v4.codegen.model.StarBlock}
	 * loops (bypassing {@code adaptivePredict} for disjoint non-FOLLOW
	 * operators when {@code _canDirectPrecSwitch()} is {@code true}). Defaults
	 * to {@code false} so non-Java targets remain bit-identical.
	 *
	 * @return {@code true} when direct precedence-switch lowering is supported
	 * @since 4.13.2.24
	 */
	public boolean supportsDirectPrecedenceSwitch() {
		return false;
	}

	/**
	 * Returns {@code true} if this target supports opt-in {@code -split-parser}
	 * emission splitting parser, context classes, and DFA/ATN metadata into
	 * separate source files. Defaults to {@code false}.
	 *
	 * @return {@code true} if split-parser generation is supported
	 * @since 4.13.2.25
	 */
	public boolean supportsSplitParser() {
		return false;
	}

	/**
	 * Returns {@code true} if the target supports automatic bytecode-size
	 * guarding ({@code HugeRuleOutliner}) for generated parser rule methods
	 * approaching HotSpot's {@code 8,000 B} {@code DontCompileHugeMethods}
	 * limit. Defaults to {@code false} so non-Java targets remain
	 * bit-identical.
	 *
	 * @return {@code true} when huge-rule outlining is supported
	 * @since 4.13.2.25
	 */
	public boolean supportsHugeRuleOutlining() {
		return false;
	}

	/**
	 * Returns {@code true} if the target supports contiguous-range folding in
	 * {@link org.antlr.v4.codegen.model.TestSetInline} and giant-arm extraction
	 * for large sparse {@code lookupswitch}
	 * {@link org.antlr.v4.codegen.model.LL1AltBlock} choices. Defaults to
	 * {@code false} so non-Java targets remain bit-identical.
	 *
	 * @return {@code true} when compact switch lowering is supported
	 * @since 4.13.2.25
	 */
	public boolean supportsCompactSwitchLowering() {
		return false;
	}

	/**
	 * Returns {@code true} if the target supports hoisting invariant dispatch
	 * prologues out of switch arms: unlabeled left-recursive
	 * {@code pushNewRecursionContext} creation and unlabeled non-LL(1)
	 * {@code enterOuterAlt(_localctx, _alt)} calls. Defaults to {@code false}
	 * so non-Java targets remain bit-identical.
	 *
	 * @return {@code true} when compact rule dispatch hoisting is supported
	 * @since 4.13.2.25
	 */
	public boolean supportsCompactRuleDispatch() {
		return false;
	}

	/**
	 * Returns {@code true} if the target supports strictly bounded sparse
	 * strong-{@code SLL(2)} direct dispatch helpers ({@code BoundedLL2Optimizer})
	 * for non-LL(1) {@link org.antlr.v4.codegen.model.AltBlock} and
	 * {@link org.antlr.v4.codegen.model.OptionalBlock} decisions. Defaults to
	 * {@code false} so non-Java targets remain bit-identical.
	 *
	 * @return {@code true} when bounded strong-SLL(2) dispatch is supported
	 * @since 4.13.2.25
	 */
	public boolean supportsBoundedLL2Dispatch() {
		return false;
	}

	/**
	 * Returns {@code true} if this target supports opt-in data-oriented
	 * flat-array SoA CST parse-entry generation ({@code -flat-cst}) for
	 * statically verified pure grammars. Defaults to {@code false} so
	 * non-Java targets and default Java builds remain byte-identical.
	 *
	 * @return {@code true} when flat CST code generation is supported
	 * @since 4.13.2.25
	 */
	public boolean supportsFlatCst() {
		return false;
	}

	/**
	 * Returns {@code true} if this target supports opt-in AOT static lexer DFA
	 * generation ({@code -static-lexer-dfa}). Defaults to {@code false} so
	 * non-Java targets and default Java builds remain byte-identical.
	 *
	 * @return {@code true} when static lexer DFA code generation is supported
	 * @since 4.13.2.25
	 */
	public boolean supportsStaticLexerDfa() {
		return false;
	}

	/**
	 * Returns {@code true} if this target supports opt-in AOT bounded hybrid
	 * parser SLL DFA generation ({@code -static-parser-dfa}). Defaults to
	 * {@code false} so non-Java targets and default Java builds remain
	 * byte-identical.
	 *
	 * @return {@code true} when static parser DFA code generation is supported
	 * @since 4.13.2.25
	 */
	public boolean supportsStaticParserDfa() {
		return false;
	}

	/**
	 * Returns {@code true} if this target supports first-class zero-allocation
	 * contextual/soft keywords ({@code TOKEN_REF<text='...'>}). Defaults to
	 * {@code false} so non-Java targets reject unsupported soft-keyword options
	 * cleanly.
	 *
	 * @return {@code true} when soft-keyword code generation is supported
	 * @since 4.13.2.25
	 */
	public boolean supportsSoftKeywords() {
		return false;
	}

	/**
	 * Returns {@code true} if this target supports opt-in declarative typed AST
	 * projection ({@code -gen-ast} / {@code -ast-spec}). Defaults to {@code false}.
	 *
	 * @return {@code true} when typed AST projection code generation is supported
	 * @since 4.13.2.25
	 */
	public boolean supportsAstProjection() {
		return false;
	}

	/**
	 * Returns {@code true} if this target supports opt-in compiled incremental
	 * {@code GreenCst} parser methods ({@code -green-cst}). Defaults to
	 * {@code false} so default builds remain byte-identical.
	 *
	 * @return {@code true} when {@code GreenCst} code generation is supported
	 * @since 4.13.2.25
	 */
	public boolean supportsGreenCst() {
		return false;
	}

	/**
	 * Returns the {@link STGroup} used for {@code -split-parser} template walks.
	 * Targets that support split-parser generation override this method to load
	 * split templates lazily so default monolithic builds incur zero overhead.
	 *
	 * @return the split-parser template group, defaulting to {@link #getTemplates()}
	 * @since 4.13.2.25
	 */
	public STGroup getSplitTemplates() {
		return getTemplates();
	}

	/**
	 * Normalize and validate the grammar {@code accessLevel} option for this
	 * target. Subclasses may override this method to normalize target-specific
	 * visibility modifiers or report invalid values; the default implementation
	 * returns {@code accessLevel} unchanged.
	 *
	 * @param g The grammar being generated.
	 * @param accessLevel The raw {@code accessLevel} option value, or {@code null} if unset.
	 * @return The normalized access-level modifier text for target templates.
	 * @since 4.13.2.24
	 */
	public String normalizeAccessLevel(Grammar g, String accessLevel) {
		return accessLevel;
	}
}
