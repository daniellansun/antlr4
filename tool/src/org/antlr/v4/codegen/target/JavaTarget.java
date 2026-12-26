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

	public JavaTarget(CodeGenerator gen) {
		super(gen, "Java");
	}

	public Set<String> getBadWords() {
		if (badWords.isEmpty()) {
			addBadWords();
		}

		return badWords;
	}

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

	@Override
	public int getSerializedATNSegmentLimit() {
		// 65535 is the class file format byte limit for a UTF-8 encoded string literal
		// 3 is the maximum number of bytes it takes to encode a value in the range 0-0xFFFF
		return 65535 / 3;
	}

	@Override
	protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode) {
		return getBadWords().contains(idNode.getText());
	}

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

	@Override
	public boolean supportsSplitParser() {
		return "Java".equals(getLanguage());
	}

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

	protected static class JavaStringRenderer extends StringRenderer {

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
	 * @throws IllegalArgumentException when {@code codePoint} is not a scalar.
	 *   Callers preserve an undecodable grammar escape as source text instead.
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

	@Override
	protected void appendUnicodeEscapedCodePoint(int codePoint, StringBuilder sb) {
		UnicodeEscapes.appendJavaStyleEscapedCodePoint(codePoint, sb);
	}

	@Override
	public boolean supportsCompactSingleTokenStarLoop() {
		return true;
	}

	@Override
	public boolean supportsCompactLL1AltTests() {
		return true;
	}

	@Override
	public boolean supportsFlatActionAndSempredDispatch() {
		return true;
	}

	@Override
	public boolean supportsCompactMetadataTables() {
		return true;
	}

	@Override
	public boolean supportsCompactContextClasses() {
		return true;
	}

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

	@Override
	public boolean supportsDeferredAltBlockContext() {
		return true;
	}

	@Override
	public boolean supportsFusedStateMatch() {
		return true;
	}

	@Override
	public boolean supportsCompactSingleTokenOpt() {
		return true;
	}

	@Override
	public boolean supportsExactUtf8ATNSegments() {
		return true;
	}

	@Override
	public boolean supportsCompactAltBlocks() {
		return true;
	}

	@Override
	public boolean supportsCompactRuleEntry() {
		return true;
	}

	@Override
	public boolean supportsVerifiedLL1Consume() {
		return true;
	}

	@Override
	public boolean supportsCompactSyncLa() {
		return true;
	}

	@Override
	public boolean supportsCompactBitmaskTests() {
		return true;
	}

	@Override
	public boolean supportsCompactTwoAltSwitch() {
		return true;
	}

	@Override
	public boolean supportsFusedDeferredAltEntry() {
		return true;
	}

	@Override
	public boolean supportsDeferredChoiceSync() {
		return true;
	}

	@Override
	public boolean supportsDirectPrecedenceCheck() {
		return true;
	}

	@Override
	public boolean supportsCompactListenerAndVisitor() {
		return true;
	}

	@Override
	public int getCompactLineWidth() {
		return supportsCompactControlFlow() ? 220 : super.getCompactLineWidth();
	}

	@Override
	public boolean supportsCompactControlFlow() {
		return true;
	}

	@Override
	public boolean supportsFastLeftRecursiveRule() {
		return true;
	}

	@Override
	public boolean supportsDirectPrecedenceSwitch() {
		return true;
	}

	@Override
	public boolean supportsHugeRuleOutlining() {
		return true;
	}

	@Override
	public boolean supportsCompactSwitchLowering() {
		return true;
	}

	@Override
	public boolean supportsFlatCst() {
		return gen != null && gen.g != null && gen.g.tool != null && gen.g.tool.gen_flat_cst;
	}

	@Override
	public String getListLabel(String label) {
		return getClass() == JavaTarget.class ? label : super.getListLabel(label);
	}

	@Override
	public String getRuleFunctionContextStructName(Rule r) {
		if (getClass() != JavaTarget.class) {
			return super.getRuleFunctionContextStructName(r);
		}
		return r.g.isLexer() ? "RuleContext" : Utils.capitalize(r.getBaseContext()) + "Context";
	}

	@Override
	public String getRuleFunctionContextStructName(RuleFunction function) {
		if (getClass() != JavaTarget.class) {
			return super.getRuleFunctionContextStructName(function);
		}
		Rule r = function.rule;
		return r.g.isLexer() ? "RuleContext" : Utils.capitalize(r.getBaseContext()) + "Context";
	}

	@Override
	public String getAltLabelContextStructName(String label) {
		return getClass() == JavaTarget.class ? Utils.capitalize(label) + "Context" : super.getAltLabelContextStructName(label);
	}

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

	@Override
	public String getImplicitSetLabel(String id) {
		return getClass() == JavaTarget.class ? "_tset" + id : super.getImplicitSetLabel(id);
	}

	@Override
	public String getImplicitRuleLabel(String ruleName) {
		return getClass() == JavaTarget.class ? ruleName : super.getImplicitRuleLabel(ruleName);
	}

	@Override
	public String getRecognizerFileName(boolean header) {
		return getClass() == JavaTarget.class ? gen.g.getRecognizerName() + ".java" : super.getRecognizerFileName(header);
	}

	@Override
	public String getListenerFileName(boolean header) {
		if (getClass() != JavaTarget.class) {
			return super.getListenerFileName(header);
		}
		assert gen.g.name != null;
		return gen.g.name + "Listener.java";
	}

	@Override
	public String getVisitorFileName(boolean header) {
		if (getClass() != JavaTarget.class) {
			return super.getVisitorFileName(header);
		}
		assert gen.g.name != null;
		return gen.g.name + "Visitor.java";
	}

	@Override
	public String getBaseListenerFileName(boolean header) {
		if (getClass() != JavaTarget.class) {
			return super.getBaseListenerFileName(header);
		}
		assert gen.g.name != null;
		return gen.g.name + "BaseListener.java";
	}

	@Override
	public String getBaseVisitorFileName(boolean header) {
		if (getClass() != JavaTarget.class) {
			return super.getBaseVisitorFileName(header);
		}
		assert gen.g.name != null;
		return gen.g.name + "BaseVisitor.java";
	}
}
