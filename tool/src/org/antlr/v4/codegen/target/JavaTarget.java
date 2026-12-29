/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.target;

import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.PrecompiledSTGroup;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.codegen.UnicodeEscapes;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.misc.CharSupport;
import org.antlr.v4.misc.Utils;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarAST;
import org.stringtemplate.v4.NumberRenderer;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupFile;
import org.stringtemplate.v4.StringRenderer;

import java.lang.ref.SoftReference;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Code generator target for Java. Supplies Java keywords, string escaping,
 * template groups, and the opt-in Java codegen flags.
 *
 * @author Sam Harwell
 */
public class JavaTarget extends Target {
	private static final String JAVA_TEMPLATES_BIN =
		CodeGenerator.TEMPLATE_ROOT + "/Java/Java" + STGroup.GROUP_FILE_EXTENSION + ".bin";
	private static final String JAVA_SPLIT_TEMPLATES_BIN =
		CodeGenerator.TEMPLATE_ROOT + "/Java/JavaSplitParser" + STGroup.GROUP_FILE_EXTENSION + ".bin";
	private static final char[] LOWER_HEX = "0123456789abcdef".toCharArray();
	private static final String[] ASCII_CHAR_ESCAPES = buildAsciiCharEscapes();

	private static String[] buildAsciiCharEscapes() {
		String[] table = new String[128];
		for (int v = 0; v < 128; v++) {
			if (v >= 0x20 && v < 127 && (!Character.isDigit(v) || v == '8' || v == '9')) {
				table[v] = String.valueOf((char) v);
			}
			else {
				table[v] = "\\" + Integer.toOctalString(v);
			}
		}
		return table;
	}

	/**
	 * The Java target caches code generation templates via soft references to
	 * avoid pinning classloaders on pooled threads.
	 */
	private static final ThreadLocal<SoftReference<STGroup>> targetTemplates =
		new ThreadLocal<SoftReference<STGroup>>();

	/**
	 * Lazily loaded template group importing {@code Java.stg} under
	 * {@code JavaSplitParser.stg}, allocated only when {@code -split-parser} is used.
	 */
	private static final ThreadLocal<SoftReference<STGroup>> targetSplitTemplates =
		new ThreadLocal<SoftReference<STGroup>>();

	/**
	 * Java language keywords that must not be used as generated identifiers.
	 */
	protected static final String[] javaKeywords = {
		"abstract", "assert", "boolean", "break", "byte", "case", "catch",
		"char", "class", "const", "continue", "default", "do", "double", "else",
		"enum", "extends", "false", "final", "finally", "float", "for", "goto",
		"if", "implements", "import", "instanceof", "int", "interface",
		"long", "native", "new", "null", "package", "private", "protected",
		"public", "return", "short", "static", "strictfp", "super", "switch",
		"synchronized", "this", "throw", "throws", "transient", "true", "try",
		"void", "volatile", "while"
	};

	/** Avoid grammar symbols in this set to prevent conflicts in gen'd code. */
	protected final Set<String> badWords = new HashSet<String>();
	private boolean reportedInvalidAccessLevel;

	/**
	 * Creates the Java target bound to {@code gen}.
	 *
	 * @param gen code generator that owns this target
	 */
	public JavaTarget(CodeGenerator gen) {
		super(gen, "Java");
	}

	/**
	 * Returns the fixed set of Java keywords plus {@code rule} and {@code parserRule}.
	 * The set is filled on first use and does not depend on a grammar.
	 *
	 * @return mutable set of reserved words
	 */
	public Set<String> getBadWords() {
		if (badWords.isEmpty()) {
			addBadWords();
		}

		return badWords;
	}

	/**
	 * Adds the Java keywords plus {@code rule} and {@code parserRule}.
	 */
	protected void addBadWords() {
		badWords.addAll(Arrays.asList(javaKeywords));
		badWords.add("rule");
		badWords.add("parserRule");
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * For Java, this is the translation {@code 'a\n"'} &rarr; {@code "a\n\""}.
	 * Expect single quotes around the incoming literal. Just flip the quotes
	 * and replace double quotes with {@code \"}.
	 * </p>
	 * <p>
	 * Note that we have decided to allow people to use '\"' without penalty, so
	 * we must build the target string in a loop as {@link String#replace}
	 * cannot handle both {@code \"} and {@code "} without a lot of messing
	 * around.
	 * </p>
	 *
	 * @param generator code generator owning this target
	 * @param literal ANTLR single-quoted string literal
	 * @param addQuotes {@code true} to wrap the result in double quotes
	 * @return Java string literal text
	 */
	@Override
	public String getTargetStringLiteralFromANTLRStringLiteral(
		CodeGenerator generator,
		String literal, boolean addQuotes)
	{
		StringBuilder sb = new StringBuilder();
		String is = literal;

		if ( addQuotes ) sb.append('"');

		for (int i = 1; i < is.length() -1; ) {
			int codePoint = is.codePointAt(i);
			int toAdvance = Character.charCount(codePoint);
			if  (codePoint == '\\') {
				// Anything escaped is what it is! We assume that
				// people know how to escape characters correctly. However
				// we catch anything that does not need an escape in Java (which
				// is what the default implementation is dealing with and remove
				// the escape. The C target does this for instance.
				//
				if (i + toAdvance >= is.length() - 1) {
					sb.append("\\\\");
					i += toAdvance;
					continue;
				}
				int escapedCodePoint = is.codePointAt(i+toAdvance);
				toAdvance += Character.charCount(escapedCodePoint);
				switch (escapedCodePoint) {
					// Pass through any escapes that Java also needs
					//
					case    'n':
					case    'r':
					case    't':
					case    'b':
					case    'f':
					case    '"':
					case    '\\':
						// Pass the escape through
						sb.append('\\');
						sb.appendCodePoint(escapedCodePoint);
						break;

					case    'u':    // Either unnnn or u{nnnnnn}
						int closer = is.length() - 1;
						boolean braced = i + toAdvance < closer && is.charAt(i + toAdvance) == '{';
						if ( braced ) {
							while ( i + toAdvance < closer && is.charAt(i + toAdvance) != '}' ) {
								toAdvance++;
							}
							if ( i + toAdvance < closer && is.charAt(i + toAdvance) == '}' ) {
								toAdvance++;
							}
						}
						else {
							int hex = 0;
							while ( hex < 4 && i + toAdvance < closer && isHexDigit(is.charAt(i + toAdvance)) ) {
								toAdvance++;
								hex++;
							}
						}
						if ( i + toAdvance <= closer ) {
							String fullEscape = is.substring(i, i + toAdvance);
							int decoded = CharSupport.getCharValueFromCharInGrammarLiteral(fullEscape);
							if ( decoded < 0 || decoded > Character.MAX_CODE_POINT ) {
								// Keep the grammar text. Each character is encoded
								// so a later quote or unicode escape stays data.
								appendJavaStringLiteralText(fullEscape, sb);
							}
							else {
								// javac rewrites U+000A, U+000D, U+0022, and U+005C
								// before it tokenizes the string, so those code
								// points must use the short escapes.
								appendJavaStringCodePoint(decoded, sb);
							}
						}
						break;
					default:
						appendJavaStringCodePoint(escapedCodePoint, sb);
						break;
				}
			} else {
				appendJavaStringCodePoint(codePoint, sb);
			}
			i += toAdvance;
		}

		if ( addQuotes ) sb.append('"');

		return sb.toString();
	}

	/**
	 * Encodes a serialized ATN value as a Java character literal body.
	 * Printable ASCII is the character itself. Special and non-printable values
	 * through 127 use a short escape. Values above 127 use {@code \\uXXXX}.
	 *
	 * @param v value in the 16-bit character range
	 * @return Java character escape for {@code v}
	 * @throws IllegalArgumentException when {@code v} is outside the {@code char} range
	 */
	@Override
	public String encodeIntAsCharEscape(int v) {
		if (v < Character.MIN_VALUE || v > Character.MAX_VALUE) {
			throw new IllegalArgumentException(String.format("Cannot encode the specified value: %d", v));
		}

		if (v < targetCharValueEscape.length && targetCharValueEscape[v] != null) {
			return targetCharValueEscape[v];
		}

		if (v <= 127) {
			return ASCII_CHAR_ESCAPES[v];
		}

		char[] buf = new char[6];
		buf[0] = '\\';
		buf[1] = 'u';
		buf[2] = LOWER_HEX[(v >>> 12) & 0xF];
		buf[3] = LOWER_HEX[(v >>> 8) & 0xF];
		buf[4] = LOWER_HEX[(v >>> 4) & 0xF];
		buf[5] = LOWER_HEX[v & 0xF];
		return new String(buf);
	}

	/**
	 * Returns how many serialized ATN values fit in one Java string constant.
	 * The limit is the UTF-8 class-file maximum divided by the widest BMP encoding.
	 *
	 * @return {@code 65535 / 3}
	 */
	@Override
	public int getSerializedATNSegmentLimit() {
		// 65535 is the class file format byte limit for a UTF-8 encoded string literal
		// 3 is the maximum number of bytes it takes to encode a value in the range 0-0xFFFF
		return 65535 / 3;
	}

	/**
	 * Returns whether {@code idNode} text is a Java reserved word.
	 *
	 * @param idNode grammar identifier
	 * @return {@code true} when the text is in {@link #getBadWords()}
	 */
	@Override
	protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode) {
		return getBadWords().contains(idNode.getText());
	}

	/**
	 * Loads {@code Java.stg}, preferring the precompiled group for an exact
	 * {@code JavaTarget} when StringTemplate debugging is off.
	 *
	 * @return Java code-generation template group
	 */
	@Override
	protected STGroup loadTemplates() {
		boolean isBaseJava = getClass() == JavaTarget.class;
		boolean debugTemplates = STGroup.trackCreationEvents || STGroup.verbose;
		if (isBaseJava && !debugTemplates) {
			SoftReference<STGroup> ref = targetTemplates.get();
			STGroup cached = ref != null ? ref.get() : null;
			if (cached != null) {
				cached.setListener(createTemplateErrorListener());
				return cached;
			}
			PrecompiledSTGroup precompiled = PrecompiledSTGroup.loadResource(JAVA_TEMPLATES_BIN);
			if (precompiled != null) {
				precompiled.registerRenderer(Integer.class, new NumberRenderer());
				precompiled.registerRenderer(String.class, new JavaStringRenderer(), true);
				precompiled.setListener(createTemplateErrorListener());
				targetTemplates.set(new SoftReference<STGroup>(precompiled));
				return precompiled;
			}
		}
		STGroup result = super.loadTemplates();
		result.registerRenderer(String.class, new JavaStringRenderer(), true);
		if (isBaseJava) {
			PrecompiledSTGroup.registerFastAdaptor(result);
			if (!debugTemplates) {
				targetTemplates.set(new SoftReference<STGroup>(result));
			}
		}
		return result;
	}

	/**
	 * Returns whether this target implements opt-in {@code -split-parser} output.
	 *
	 * @return {@code true} when {@link #getLanguage()} is {@code Java}
	 * @since 4.13.2.25
	 */
	@Override
	public boolean supportsSplitParser() {
		return "Java".equals(getLanguage());
	}

	/**
	 * Loads the split-parser group over {@link #getTemplates()}.
	 * An exact {@code JavaTarget} with debugging off loads
	 * {@code JavaSplitParser.stg.bin} first and falls back to the {@code .stg} file.
	 *
	 * @return split-parser template group
	 * @since 4.13.2.25
	 */
	@Override
	public STGroup getSplitTemplates() {
		if (!supportsSplitParser()) {
			return super.getSplitTemplates();
		}
		boolean isBaseJava = getClass() == JavaTarget.class;
		boolean debugTemplates = STGroup.trackCreationEvents || STGroup.verbose;
		if (isBaseJava && !debugTemplates) {
			SoftReference<STGroup> ref = targetSplitTemplates.get();
			STGroup cached = ref != null ? ref.get() : null;
			if (cached != null) {
				return cached;
			}
		}
		STGroup base = getTemplates();
		STGroup split = null;
		if (isBaseJava && !debugTemplates) {
			split = PrecompiledSTGroup.loadResource(JAVA_SPLIT_TEMPLATES_BIN);
		}
		if (split == null) {
			split = new STGroupFile(
				CodeGenerator.TEMPLATE_ROOT + "/Java/JavaSplitParser" + STGroup.GROUP_FILE_EXTENSION);
			if (isBaseJava) {
				PrecompiledSTGroup.registerFastAdaptor(split);
			}
		}
		split.setListener(base.getListener());
		split.registerRenderer(Integer.class, new NumberRenderer());
		split.registerRenderer(String.class, new JavaStringRenderer(), true);
		split.importTemplates(base);
		split.load();
		if (isBaseJava && !debugTemplates) {
			targetSplitTemplates.set(new SoftReference<STGroup>(split));
		}
		return split;
	}

	/**
	 * StringTemplate renderer that rewrites {@code \\u} as {@code \\u005Cu}
	 * so generated Java does not reinterpret Unicode escapes.
	 */
	protected static class JavaStringRenderer extends StringRenderer {

		/**
		 * Renders {@code o}. The {@code java-escape} format doubles Unicode escapes.
		 *
		 * @param o value to render
		 * @param formatString format name, or {@code null}
		 * @param locale locale passed to the superclass renderer
		 * @return rendered text
		 */
		@Override
		public String toString(Object o, String formatString, Locale locale) {
			if ("java-escape".equals(formatString)) {
				// 5C is the hex code for the \ itself
				return ((String)o).replace("\\u", "\\u005Cu");
			}

			return super.toString(o, formatString, locale);
		}

	}

	/**
	 * Append grammar text that is not a Unicode scalar. Backslash and quote
	 * are escaped so javac does not treat a later quote or unicode escape as syntax.
	 *
	 * @param text grammar text to copy
	 * @param sb buffer that receives the escaped text
	 */
	private void appendJavaStringLiteralText(String text, StringBuilder sb) {
		for (int k = 0; k < text.length(); ) {
			int cp = text.codePointAt(k);
			appendJavaStringCodePoint(cp, sb);
			k += Character.charCount(cp);
		}
	}

	private static boolean isHexDigit(char c) {
		return (c >= '0' && c <= '9')
			|| (c >= 'a' && c <= 'f')
			|| (c >= 'A' && c <= 'F');
	}

	/**
	 * Append one code point inside a Java double-quoted literal.
	 * Code points that javac treats as raw characters even inside a {@code \\u}
	 * escape use a short escape instead.
	 *
	 * @param codePoint a Unicode scalar value, {@code 0..Character.MAX_CODE_POINT}
	 * @param sb buffer that receives the escape or character
	 * @throws IllegalArgumentException when {@code codePoint} is not a scalar.
	 * Callers preserve an undecodable grammar escape as source text instead.
	 */
	private void appendJavaStringCodePoint(int codePoint, StringBuilder sb) {
		if (codePoint < 0 || codePoint > Character.MAX_CODE_POINT) {
			throw new IllegalArgumentException("invalid Java string code point " + codePoint);
		}
		switch (codePoint) {
			case '\n':
				sb.append("\\n");
				return;
			case '\r':
				sb.append("\\r");
				return;
			case '"':
				sb.append("\\\"");
				return;
			case '\\':
				sb.append("\\\\");
				return;
			default:
				break;
		}
		if (shouldUseUnicodeEscapeForCodePointInDoubleQuotedString(codePoint)) {
			appendUnicodeEscapedCodePoint(codePoint, sb);
		}
		else {
			sb.appendCodePoint(codePoint);
		}
	}

	/**
	 * Appends {@code codePoint} with Java {@code \\u} escapes.
	 *
	 * @param codePoint code point to escape
	 * @param sb buffer that receives the escape
	 */
	@Override
	protected void appendUnicodeEscapedCodePoint(int codePoint, StringBuilder sb) {
		UnicodeEscapes.appendJavaStyleEscapedCodePoint(codePoint, sb);
	}

	/**
	 * Returns whether Java emits a compact single-token star loop.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsCompactSingleTokenStarLoop() {
		return true;
	}

	/**
	 * Returns whether Java emits compact inline LL(1) alternative tests.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsCompactLL1AltTests() {
		return true;
	}

	/**
	 * Returns whether Java emits flat {@code action} and {@code sempred} switches.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsFlatActionAndSempredDispatch() {
		return true;
	}

	/**
	 * Returns whether Java emits packed recognizer name tables.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsCompactMetadataTables() {
		return true;
	}

	/**
	 * Returns whether Java emits compact context classes.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsCompactContextClasses() {
		return true;
	}

	/**
	 * Normalizes the Java {@code accessLevel} option to {@code "public "} or
	 * an empty package-private modifier. An unrecognized value is reported once
	 * and treated as {@code public}.
	 *
	 * @param g grammar that declared the option
	 * @param accessLevel raw option text, or {@code null}
	 * @return {@code "public "} or an empty string
	 */
	@Override
	public String normalizeAccessLevel(Grammar g, String accessLevel) {
		if (accessLevel == null) {
			return "public ";
		}
		String trimmed = accessLevel.trim();
		if ("public".equals(trimmed)) {
			return "public ";
		}
		if (trimmed.isEmpty() || "package".equals(trimmed) || "package-private".equals(trimmed)) {
			return "";
		}
		reportInvalidAccessLevel(g, accessLevel);
		return "public ";
	}

	private void reportInvalidAccessLevel(Grammar g, String accessLevel) {
		if (reportedInvalidAccessLevel || g == null || g.tool == null) {
			return;
		}
		reportedInvalidAccessLevel = true;
		GrammarAST optionAST = (g.ast != null) ? g.ast.getOptionAST("accessLevel") : null;
		boolean fromCmdLine = g.ast != null && g.ast.cmdLineOptions != null
			&& g.ast.cmdLineOptions.containsKey("accessLevel");
		if (!fromCmdLine && optionAST != null && optionAST.getToken() != null) {
			g.tool.errMgr.grammarError(ErrorType.INVALID_TARGET_OPTION_VALUE,
									   g.fileName, optionAST.getToken(),
									   "accessLevel", accessLevel, getLanguage());
		}
		else {
			g.tool.errMgr.toolError(ErrorType.INVALID_TARGET_OPTION_VALUE,
									"accessLevel", accessLevel, getLanguage());
		}
	}

	/**
	 * Returns whether Java can defer context allocation for an alt-block rule.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsDeferredAltBlockContext() {
		return true;
	}

	/**
	 * Returns whether Java fuses {@code setState} with a following match.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsFusedStateMatch() {
		return true;
	}

	/**
	 * Returns whether Java emits a compact single-token optional.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsCompactSingleTokenOpt() {
		return true;
	}

	/**
	 * Returns whether Java splits the serialized ATN on exact Modified-UTF-8 limits.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsExactUtf8ATNSegments() {
		return true;
	}

	/**
	 * Returns whether Java emits compact alternative blocks.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsCompactAltBlocks() {
		return true;
	}

	/**
	 * Returns whether Java emits compact {@code _enter} rule entry.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsCompactRuleEntry() {
		return true;
	}

	/**
	 * Returns whether Java emits verified LL(1) consume helpers.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsVerifiedLL1Consume() {
		return true;
	}

	/**
	 * Returns whether Java emits fused {@code _syncLa} lookahead capture.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsCompactSyncLa() {
		return true;
	}

	/**
	 * Returns whether Java emits compact bitmask set tests.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsCompactBitmaskTests() {
		return true;
	}

	/**
	 * Returns whether Java emits a two-alternative choice as {@code if / else if}.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsCompactTwoAltSwitch() {
		return true;
	}

	/**
	 * Returns whether Java fuses deferred alternative entry and context swap.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsFusedDeferredAltEntry() {
		return true;
	}

	/**
	 * Returns whether Java emits deferred choice sync for a non-nullable LL(1) block.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsDeferredChoiceSync() {
		return true;
	}

	/**
	 * Returns whether Java lowers a precedence predicate to {@code _p > N}.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsDirectPrecedenceCheck() {
		return true;
	}

	/**
	 * Returns whether Java emits concise listener and visitor files.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsCompactListenerAndVisitor() {
		return true;
	}

	/**
	 * Returns the Java wrapping width used for packed metadata tables.
	 *
	 * @return {@code 220} when compact control flow is enabled, otherwise the superclass width
	 */
	@Override
	public int getCompactLineWidth() {
		return supportsCompactControlFlow() ? 220 : super.getCompactLineWidth();
	}

	/**
	 * Returns whether Java emits compact control-flow layout.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsCompactControlFlow() {
		return true;
	}

	/**
	 * Returns whether Java may omit an unread left-recursive {@code _prevctx}.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsFastLeftRecursiveRule() {
		return true;
	}

	/**
	 * Returns whether Java may emit a direct precedence switch.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean supportsDirectPrecedenceSwitch() {
		return true;
	}

	/**
	 * Returns whether Java may outline oversized parser rule methods.
	 *
	 * @return {@code true}
	 * @since 4.13.2.25
	 */
	@Override
	public boolean supportsHugeRuleOutlining() {
		return true;
	}

	/**
	 * Returns whether Java folds contiguous token ranges and extracts giant switch arms.
	 *
	 * @return {@code true}
	 * @since 4.13.2.25
	 */
	@Override
	public boolean supportsCompactSwitchLowering() {
		return true;
	}

	/**
	 * Returns whether opt-in flat CST parse entry is enabled on the tool.
	 *
	 * @return {@code true} when the grammar tool has {@code gen_flat_cst} set
	 * @since 4.13.2.25
	 */
	@Override
	public boolean supportsFlatCst() {
		return gen != null && gen.g != null && gen.g.tool != null && gen.g.tool.gen_flat_cst;
	}

	/**
	 * Returns whether opt-in AOT static lexer DFA generation is enabled on the tool.
	 *
	 * @return {@code true} when the grammar tool has {@code gen_static_lexer_dfa} set
	 * @since 4.13.2.25
	 */
	@Override
	public boolean supportsStaticLexerDfa() {
		return gen != null && gen.g != null && gen.g.tool != null && gen.g.tool.gen_static_lexer_dfa;
	}

	/**
	 * Returns whether opt-in AOT bounded hybrid parser SLL DFA generation is enabled on the tool.
	 *
	 * @return {@code true} when the grammar tool has {@code gen_static_parser_dfa} set
	 * @since 4.13.2.25
	 */
	@Override
	public boolean supportsStaticParserDfa() {
		return gen != null && gen.g != null && gen.g.tool != null && gen.g.tool.gen_static_parser_dfa;
	}

	/**
	 * Returns the list-label name. An exact {@code JavaTarget} keeps {@code label};
	 * a subclass uses the superclass spelling.
	 *
	 * @param label element label
	 * @return list variable name
	 */
	@Override
	public String getListLabel(String label) {
		return getClass() == JavaTarget.class ? label : super.getListLabel(label);
	}

	/**
	 * Returns the context type for {@code r}. An exact {@code JavaTarget} uses
	 * {@code RuleContext} for a lexer and {@code <Base>Context} for a parser.
	 *
	 * @param r rule whose context type is required
	 * @return context type name
	 */
	@Override
	public String getRuleFunctionContextStructName(Rule r) {
		if (getClass() != JavaTarget.class) {
			return super.getRuleFunctionContextStructName(r);
		}
		return r.g.isLexer() ? "RuleContext" : Utils.capitalize(r.getBaseContext()) + "Context";
	}

	/**
	 * Returns the context type for {@code function}'s rule, using the same
	 * spelling as {@link #getRuleFunctionContextStructName(Rule)}.
	 *
	 * @param function rule function whose context type is required
	 * @return context type name
	 */
	@Override
	public String getRuleFunctionContextStructName(RuleFunction function) {
		if (getClass() != JavaTarget.class) {
			return super.getRuleFunctionContextStructName(function);
		}
		Rule r = function.rule;
		return r.g.isLexer() ? "RuleContext" : Utils.capitalize(r.getBaseContext()) + "Context";
	}

	/**
	 * Returns the alt-label context name. An exact {@code JavaTarget} capitalizes
	 * {@code label} and appends {@code Context}.
	 *
	 * @param label alternative label
	 * @return context type name
	 */
	@Override
	public String getAltLabelContextStructName(String label) {
		return getClass() == JavaTarget.class ? Utils.capitalize(label) + "Context" : super.getAltLabelContextStructName(label);
	}

	/**
	 * Returns the implicit label for an unlabeled token. String literals use
	 * {@code s} plus the token type; named tokens use the target token label.
	 *
	 * @param tokenName token name or literal
	 * @return implicit label
	 */
	@Override
	public String getImplicitTokenLabel(String tokenName) {
		if (getClass() != JavaTarget.class) {
			return super.getImplicitTokenLabel(tokenName);
		}
		int ttype = getCodeGenerator().g.getTokenType(tokenName);
		if (tokenName.startsWith("'")) {
			return "s" + ttype;
		}
		return getTokenTypeAsTargetLabel(getCodeGenerator().g, ttype);
	}

	/**
	 * Returns the implicit label for an unlabeled set. An exact {@code JavaTarget}
	 * uses {@code _tset} plus {@code id}.
	 *
	 * @param id set identifier
	 * @return implicit label
	 */
	@Override
	public String getImplicitSetLabel(String id) {
		return getClass() == JavaTarget.class ? "_tset" + id : super.getImplicitSetLabel(id);
	}

	/**
	 * Returns the implicit label for an unlabeled rule reference.
	 * An exact {@code JavaTarget} uses {@code ruleName} unchanged.
	 *
	 * @param ruleName referenced rule name
	 * @return implicit label
	 */
	@Override
	public String getImplicitRuleLabel(String ruleName) {
		return getClass() == JavaTarget.class ? ruleName : super.getImplicitRuleLabel(ruleName);
	}

	/**
	 * Returns the recognizer source file name. An exact {@code JavaTarget}
	 * ignores {@code header} and appends {@code .java} to the recognizer name.
	 *
	 * @param header {@code true} when a header-based target wants a header file
	 * @return recognizer file name
	 */
	@Override
	public String getRecognizerFileName(boolean header) {
		return getClass() == JavaTarget.class ? gen.g.getRecognizerName() + ".java" : super.getRecognizerFileName(header);
	}

	/**
	 * Returns the listener file name. An exact {@code JavaTarget} ignores
	 * {@code header} and uses {@code <grammar>Listener.java}.
	 *
	 * @param header {@code true} when a header-based target wants a header file
	 * @return listener file name
	 */
	@Override
	public String getListenerFileName(boolean header) {
		if (getClass() != JavaTarget.class) {
			return super.getListenerFileName(header);
		}
		assert gen.g.name != null;
		return gen.g.name + "Listener.java";
	}

	/**
	 * Returns the visitor file name. An exact {@code JavaTarget} ignores
	 * {@code header} and uses {@code <grammar>Visitor.java}.
	 *
	 * @param header {@code true} when a header-based target wants a header file
	 * @return visitor file name
	 */
	@Override
	public String getVisitorFileName(boolean header) {
		if (getClass() != JavaTarget.class) {
			return super.getVisitorFileName(header);
		}
		assert gen.g.name != null;
		return gen.g.name + "Visitor.java";
	}

	/**
	 * Returns the base listener file name. An exact {@code JavaTarget} ignores
	 * {@code header} and uses {@code <grammar>BaseListener.java}.
	 *
	 * @param header {@code true} when a header-based target wants a header file
	 * @return base listener file name
	 */
	@Override
	public String getBaseListenerFileName(boolean header) {
		if (getClass() != JavaTarget.class) {
			return super.getBaseListenerFileName(header);
		}
		assert gen.g.name != null;
		return gen.g.name + "BaseListener.java";
	}

	/**
	 * Returns the base visitor file name. An exact {@code JavaTarget} ignores
	 * {@code header} and uses {@code <grammar>BaseVisitor.java}.
	 *
	 * @param header {@code true} when a header-based target wants a header file
	 * @return base visitor file name
	 */
	@Override
	public String getBaseVisitorFileName(boolean header) {
		if (getClass() != JavaTarget.class) {
			return super.getBaseVisitorFileName(header);
		}
		assert gen.g.name != null;
		return gen.g.name + "BaseVisitor.java";
	}
}
