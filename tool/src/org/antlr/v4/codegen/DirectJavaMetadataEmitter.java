/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.Lexer;
import org.antlr.v4.codegen.model.LexerFile;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.Recognizer;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SerializedATN;
import org.antlr.v4.tool.Rule;

import java.io.IOException;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Direct Java emitter for top-level file wrappers ({@link ParserFile},
 * {@link LexerFile}), split-parser views ({@code DFA}, {@code Contexts},
 * {@code Lean}), vocabulary/metadata tables, and {@link SerializedATN}.
 */
final class DirectJavaMetadataEmitter {
	private DirectJavaMetadataEmitter() {
	}

	/**
	 * Writes a monolithic, lean, context, or DFA parser file.
	 *
	 * @param w destination writer
	 * @param file parser file model
	 * @param sourceType output flavor
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitParserFile(DirectJavaWriter w, ParserFile file, SourceType sourceType) throws IOException {
		if (sourceType == SourceType.SOURCE_DFA) {
			emitParserFileDFA(w, file);
		}
		else if (sourceType == SourceType.SOURCE_CONTEXTS) {
			emitParserFileContexts(w, file);
		}
		else {
			boolean lean = sourceType == SourceType.SOURCE_LEAN;
			emitFileHeaderAndPkg(w, file.grammarFileName, file.ANTLRVersion, file.genPackage);
			emitNamedAction(w, file.namedActions, "header", "");
			w.ln("import org.antlr.v4.runtime.atn.*;").ln("import org.antlr.v4.runtime.dfa.DFA;")
				.ln("import org.antlr.v4.runtime.*;").ln("import org.antlr.v4.runtime.misc.*;")
				.ln("import org.antlr.v4.runtime.tree.*;");
			if (file.parser != null && file.parser.flatCstEnabled) {
				w.ln("import org.antlr.v4.runtime.tree.flat.FlatCst;")
					.ln("import org.antlr.v4.runtime.tree.flat.FlatCstBuilder;");
			}
			w.ln("import java.util.List;").ln("import java.util.ArrayList;").nl();
			emitParserClass(w, file, lean);
		}
	}

	private static void emitParserFileDFA(DirectJavaWriter w, ParserFile file) throws IOException {
		Parser p = file.parser;
		emitFileHeaderAndPkg(w, file.grammarFileName, file.ANTLRVersion, file.genPackage);
		emitNamedAction(w, file.namedActions, "header", "");
		w.ln("import org.antlr.v4.runtime.atn.*;").ln("import org.antlr.v4.runtime.misc.*;").nl();
		w.s(p.accessLevel).s("final class ").s(p.name).ln("DFA {")
			.s("\tprivate ").s(p.name).ln("DFA() { }").nl().push("\t");
		emitSerializedATN(w, p.atn);
		w.pop().nl().nl().ln("\tstatic String getSerializedATN() { return _serializedATN; }");
		if (p.staticDfaSegments != null && !p.staticDfaSegments.isEmpty()) {
			DirectJavaStaticDfaEmitter.emitStaticDfaBlock(w, p.staticDfaSegments, false);
		}
		w.c('}');
	}

	private static void emitParserFileContexts(DirectJavaWriter w, ParserFile file) throws IOException {
		Parser p = file.parser;
		String tokenLabelType = file.TokenLabelType != null ? file.TokenLabelType : "Token";
		emitFileHeaderAndPkg(w, file.grammarFileName, file.ANTLRVersion, file.genPackage);
		emitNamedAction(w, file.namedActions, "header", "");
		w.ln("import org.antlr.v4.runtime.*;").ln("import org.antlr.v4.runtime.misc.*;")
			.ln("import org.antlr.v4.runtime.tree.*;").ln("import java.util.List;")
			.ln("import java.util.ArrayList;").nl()
			.ln("@SuppressWarnings(\"this-escape\")").s(p.accessLevel).s("final class ").s(p.name).ln("Contexts {")
			.s("\tprivate ").s(p.name).ln("Contexts() { }").push("\t");
		boolean first = true;
		for (RuleFunction rf : p.funcs) {
			if (!first) w.nl();
			first = false;
			DirectJavaRuleEmitter.emitRuleFunctionContexts(w, p, file.contextSuperClass, rf, tokenLabelType);
		}
		w.pop().nl().c('}');
	}

	private static void emitParserClass(DirectJavaWriter w, ParserFile file, boolean lean) throws IOException {
		Parser p = file.parser;
		String ctxPrefix = p.ctxPrefix != null ? p.ctxPrefix : "";
		String tokenLabelType = file.TokenLabelType != null ? file.TokenLabelType : "Token";
		w.ln("@SuppressWarnings(\"this-escape\")").s(p.accessLevel);
		if (p.abstractRecognizer) w.s("abstract ");
		w.s("class ").s(p.name).s(" extends ");
		if (p.superClass != null) DirectJavaActionEmitter.emitChunk(w, p.superClass, ctxPrefix);
		else w.s("Parser");
		w.ln(" {");

		if (p.tokens != null && !p.tokens.isEmpty()) {
			emitWrappedIntDecl(w, p.tokens, null, null);
		}
		emitWrappedIntDecl(w, null, p.rules, null);

		emitRuleNames(w, p);
		w.push("\t");
		emitVocabulary(w, p);
		w.pop().nl().nl().nl();

		String atnExpr = p.splitParser ? (p.name + "DFA.getSerializedATN()") : "_serializedATN";
		if (p.compactMetadataTables) {
			w.s("\t@Override public String getGrammarFileName() { return \"").s(DirectJavaWriter.escapeJava(p.grammarFileName)).ln("\"; }")
				.ln("\t@Override public String[] getRuleNames() { return ruleNames; }")
				.s("\t@Override public String getSerializedATN() { return ").s(atnExpr).ln("; }")
				.ln("\t@NotNull private FailedPredicateException createFailedPredicateException() { return createFailedPredicateException(null); }")
				.ln("\t@NotNull private FailedPredicateException createFailedPredicateException(@Nullable String predicate) { return createFailedPredicateException(predicate, null); }")
				.ln("\t@NotNull protected FailedPredicateException createFailedPredicateException(@Nullable String predicate, @Nullable String message) { return new FailedPredicateException(this, predicate, message); }");
		}
		else {
			w.ln("\t@Override").s("\tpublic String getGrammarFileName() { return \"").s(DirectJavaWriter.escapeJava(p.grammarFileName)).ln("\"; }").nl()
				.ln("\t@Override").ln("\tpublic String[] getRuleNames() { return ruleNames; }").nl()
				.ln("\t@Override").s("\tpublic String getSerializedATN() { return ").s(atnExpr).ln("; }").nl()
				.ln("\t@NotNull").ln("\tprivate FailedPredicateException createFailedPredicateException() {").ln("\t\treturn createFailedPredicateException(null);").ln("\t}").nl()
				.ln("\t@NotNull").ln("\tprivate FailedPredicateException createFailedPredicateException(@Nullable String predicate) {").ln("\t\treturn createFailedPredicateException(predicate, null);").ln("\t}").nl()
				.ln("\t@NotNull").ln("\tprotected FailedPredicateException createFailedPredicateException(@Nullable String predicate, @Nullable String message) {").ln("\t\treturn new FailedPredicateException(this, predicate, message);").ln("\t}").nl();
		}

		Action members = file.namedActions != null ? file.namedActions.get("members") : null;
		if (members != null) {
			w.push("\t");
			DirectJavaActionEmitter.emitAction(w, members, ctxPrefix);
			w.pop().nl();
		}

		w.s("\tpublic ").s(p.name).ln("(TokenStream input) {").ln("\t\tsuper(input);");
		if (lean) w.s("\t\t_interp = new ParserATNSimulator(this, ").s(p.name).ln("DFA._ATN);");
		else w.ln("\t\t_interp = new ParserATNSimulator(this,_ATN);");
		w.ln("\t}").push("\t");
		boolean first = true;
		for (RuleFunction rf : p.funcs) {
			if (!first) w.nl();
			first = false;
			DirectJavaRuleEmitter.emitRuleFunction(w, p, file.contextSuperClass, rf, tokenLabelType, !lean);
		}
		w.pop().nl();
		if (p.flatCstMethods != null && !p.flatCstMethods.isEmpty()) {
			w.nl().push("\t");
			for (int i = 0, n = p.flatCstMethods.size(); i < n; i++) {
				if (i > 0) w.nl();
				w.w(p.flatCstMethods.get(i));
			}
			w.pop().nl();
		}

		boolean hasSempreds = (p.flatSempreds != null && !p.flatSempreds.isEmpty())
			|| (p.sempredFuncs != null && !p.sempredFuncs.isEmpty());
		if (hasSempreds) {
			w.nl().push("\t");
			DirectJavaActionEmitter.emitSempredDispatch(w, p, false, ctxPrefix);
			w.pop().nl();
		}
		boolean hasAllowListed = p.allowListedSempredTexts != null && !p.allowListedSempredTexts.isEmpty();
		if (hasAllowListed) {
			w.nl().ln("\t@Override").ln("\tpublic String getSempredText(int ruleIndex, int predIndex) {")
				.ln("\t\tswitch (predIndex) {").push("\t\t");
			for (int i = 0, n = p.allowListedSempredTexts.size(); i < n; i++) {
				if (i > 0) w.nl();
				Recognizer.SempredTextEntry e = p.allowListedSempredTexts.get(i);
				w.s("case ").i(e.predIndex).s(": return ruleIndex == ").i(e.ruleIndex).s(" ? ").s(e.textLiteral).s(" : null;");
			}
			w.pop().nl().ln("\t\t}").ln("\t\treturn null;").ln("\t}").nl();
		}

		if (!lean && p.atn != null) {
			if (!hasSempreds && !hasAllowListed) {
				w.nl();
			}
			w.push("\t");
			emitSerializedATN(w, p.atn);
			w.pop().nl();
			if (!p.splitParser && p.staticDfaSegments != null && !p.staticDfaSegments.isEmpty()) {
				DirectJavaStaticDfaEmitter.emitStaticDfaBlock(w, p.staticDfaSegments, false);
			}
		}
		else if (!hasSempreds && !hasAllowListed) {
			w.nl();
		}
		w.c('}');
	}

	/**
	 * Writes a lexer source file.
	 *
	 * @param w destination writer
	 * @param file lexer file model
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitLexerFile(DirectJavaWriter w, LexerFile file) throws IOException {
		Lexer lx = file.lexer;
		emitFileHeaderAndPkg(w, file.grammarFileName, file.ANTLRVersion, file.genPackage);
		emitNamedAction(w, file.namedActions, "header", "");
		w.ln("import org.antlr.v4.runtime.Lexer;").ln("import org.antlr.v4.runtime.CharStream;")
			.ln("import org.antlr.v4.runtime.Token;").ln("import org.antlr.v4.runtime.TokenStream;")
			.ln("import org.antlr.v4.runtime.*;").ln("import org.antlr.v4.runtime.atn.*;")
			.ln("import org.antlr.v4.runtime.dfa.DFA;").ln("import org.antlr.v4.runtime.misc.*;").nl()
			.ln("@SuppressWarnings(\"this-escape\")").s(lx.accessLevel);
		if (lx.abstractRecognizer) w.s("abstract ");
		w.s("class ").s(lx.name).s(" extends ");
		if (lx.superClass != null) DirectJavaActionEmitter.emitChunk(w, lx.superClass, "");
		else w.s("Lexer");
		w.ln(" {");

		if (lx.tokens != null && !lx.tokens.isEmpty()) {
			emitWrappedIntDecl(w, lx.tokens, null, null);
		}
		if (lx.channels != null && !lx.channels.isEmpty()) {
			emitWrappedIntDecl(w, lx.channels, null, null);
		}
		if (lx.modes != null && lx.modes.size() > 1) {
			emitWrappedIntDecl(w, null, null, lx.modes);
		}

		w.ln("\tpublic static String[] channelNames = {").s("\t\t\"DEFAULT_TOKEN_CHANNEL\", \"HIDDEN\"");
		if (lx.channels != null && !lx.channels.isEmpty()) {
			w.s(", ");
			emitWrappedStrings(w, lx.channels.keySet(), true);
		}
		w.nl().ln("\t};").nl().ln("\tpublic static String[] modeNames = {").push("\t\t");
		emitWrappedStrings(w, lx.modes, true);
		w.pop().nl().ln("\t};").nl();

		emitRuleNames(w, lx);
		w.push("\t");
		emitVocabulary(w, lx);
		w.pop().nl().nl().nl();

		Action members = file.namedActions != null ? file.namedActions.get("members") : null;
		if (members != null) {
			w.push("\t");
			DirectJavaActionEmitter.emitAction(w, members, "");
			w.pop().nl().nl();
		}

		w.s("\tpublic ").s(lx.name).ln("(CharStream input) {").ln("\t\tsuper(input);")
			.ln("\t\t_interp = new LexerATNSimulator(this,_ATN);")
			.ln("\t\tvalidateInputStream(_ATN, input);").ln("\t}").nl();

		if (lx.compactMetadataTables) {
			w.s("\t@Override public String getGrammarFileName() { return \"").s(DirectJavaWriter.escapeJava(lx.grammarFileName)).ln("\"; }")
				.ln("\t@Override public String[] getRuleNames() { return ruleNames; }")
				.ln("\t@Override public String getSerializedATN() { return _serializedATN; }")
				.ln("\t@Override @NotNull public String[] getChannelNames() { return channelNames; }")
				.ln("\t@Override @NotNull public String[] getModeNames() { return modeNames; }");
		}
		else {
			w.ln("\t@Override").s("\tpublic String getGrammarFileName() { return \"").s(DirectJavaWriter.escapeJava(lx.grammarFileName)).ln("\"; }").nl()
				.ln("\t@Override").ln("\tpublic String[] getRuleNames() { return ruleNames; }").nl()
				.ln("\t@Override").ln("\tpublic String getSerializedATN() { return _serializedATN; }").nl()
				.ln("\t@Override").ln("\t@NotNull").ln("\tpublic String[] getChannelNames() { return channelNames; }").nl()
				.ln("\t@Override").ln("\t@NotNull").ln("\tpublic String[] getModeNames() { return modeNames; }").nl();
		}

		boolean hasActionsOrPreds = (lx.flatActions != null && !lx.flatActions.isEmpty())
			|| (lx.actionFuncs != null && !lx.actionFuncs.isEmpty())
			|| (lx.flatSempreds != null && !lx.flatSempreds.isEmpty())
			|| (lx.sempredFuncs != null && !lx.sempredFuncs.isEmpty());
		if (hasActionsOrPreds) {
			w.push("\t");
			DirectJavaActionEmitter.emitDumpActions(w, lx, "");
			w.pop().nl().nl().nl();
		}
		else {
			w.nl();
		}

		w.push("\t");
		emitSerializedATN(w, lx.atn);
		w.pop().nl();
		if (lx.staticDfaSegments != null && !lx.staticDfaSegments.isEmpty()) {
			DirectJavaStaticDfaEmitter.emitStaticDfaBlock(w, lx.staticDfaSegments, true);
		}
		w.c('}');
	}

	/**
	 * Writes the generated-from comment and an optional package declaration.
	 *
	 * @param w destination writer
	 * @param gfn grammar file name
	 * @param ver ANTLR version
	 * @param pkg package name, or {@code null}
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitFileHeaderAndPkg(DirectJavaWriter w, String gfn, String ver, String pkg) throws IOException {
		w.s("// Generated from ").s(DirectJavaWriter.escapeJava(gfn)).s(" by ANTLR ").ln(ver);
		if (pkg != null && !pkg.isEmpty()) w.s("package ").s(pkg).ln(";");
	}

	private static void emitNamedAction(DirectJavaWriter w, Map<String, Action> actions, String key, String ctxPrefix)
			throws IOException {
		Action act = actions != null ? actions.get(key) : null;
		if (act != null) { DirectJavaActionEmitter.emitAction(w, act, ctxPrefix); w.nl(); }
	}

	private static void emitWrappedIntDecl(DirectJavaWriter w, Map<String, Integer> map,
										   Collection<Rule> rules, Collection<String> modes) throws IOException {
		w.ln("\tpublic static final int").push("\t\t").anchor();
		boolean first = true;
		if (map != null) {
			for (Map.Entry<String, Integer> e : map.entrySet()) {
				if (!first) w.s(", ").wrapNl();
				first = false;
				w.s(e.getKey()).c('=').i(e.getValue().intValue());
			}
		}
		else if (rules != null) {
			for (Rule r : rules) {
				if (!first) w.s(", ").wrapNl();
				first = false;
				w.s("RULE_").s(r.name).s(" = ").i(r.index);
			}
		}
		else if (modes != null) {
			Iterator<String> it = modes.iterator();
			if (it.hasNext()) it.next();
			int idx = 1;
			while (it.hasNext()) {
				if (idx > 1) w.s(", ").wrapNl();
				w.s(it.next()).c('=').i(idx++);
			}
		}
		w.unanchor().pop().ln(";");
	}

	private static void emitWrappedStrings(DirectJavaWriter w, Collection<String> items, boolean quote)
			throws IOException {
		w.anchor();
		boolean first = true;
		for (String item : items) {
			if (!first) w.s(", ").wrapNl();
			first = false;
			if (quote) w.c('"').s(item).c('"');
			else w.s(item != null ? item : "null");
		}
		w.unanchor();
	}

	private static void emitPackedOrMakeNameArray(DirectJavaWriter w, String indent, String modifiers,
												  String fieldName, String methodName, String packed,
												  Collection<String> items, boolean quote) throws IOException {
		if (packed != null && !packed.isEmpty()) {
			w.s(indent).s(modifiers).s(" String[] ").s(fieldName)
				.s(" = org.antlr.v4.runtime.misc.Utils.unpackNames(").w(packed).ln(");");
		}
		else {
			w.s(indent).s("private static String[] ").s(methodName).ln("() {")
				.s(indent).ln("\treturn new String[] {").push(indent + "\t\t");
			if (items != null && !items.isEmpty()) {
				emitWrappedStrings(w, items, quote);
				w.nl();
			}
			w.pop().s(indent).ln("\t};").s(indent).ln("}")
				.s(indent).s(modifiers).s(" String[] ").s(fieldName).s(" = ").s(methodName).ln("();");
		}
	}

	private static void emitRuleNames(DirectJavaWriter w, Recognizer recog) throws IOException {
		emitPackedOrMakeNameArray(w, "\t", "public static final", "ruleNames", "makeRuleNames",
			recog.packedRuleNames, recog.ruleNames, true);
		if (recog.packedRuleNames == null || recog.packedRuleNames.isEmpty()) {
			w.nl();
		}
	}

	private static void emitVocabulary(DirectJavaWriter w, Recognizer recog) throws IOException {
		emitPackedOrMakeNameArray(w, "", "private static final", "_LITERAL_NAMES", "makeLiteralNames",
			recog.packedLiteralNames, recog.literalNames, false);
		emitPackedOrMakeNameArray(w, "", "private static final", "_SYMBOLIC_NAMES", "makeSymbolicNames",
			recog.packedSymbolicNames, recog.symbolicNames, false);
		w.ln("public static final Vocabulary VOCABULARY = new VocabularyImpl(_LITERAL_NAMES, _SYMBOLIC_NAMES);").nl()
			.ln("/**").ln(" * @deprecated Use {@link #VOCABULARY} instead.").ln(" */").ln("@Deprecated");
		if (recog.compactMetadataTables) {
			w.ln("public static final String[] tokenNames = org.antlr.v4.runtime.VocabularyImpl.buildTokenNames(VOCABULARY, _SYMBOLIC_NAMES.length);")
				.ln("@Override @Deprecated public String[] getTokenNames() { return tokenNames; }")
				.s("@Override @NotNull public Vocabulary getVocabulary() { return VOCABULARY; }");
		}
		else {
			w.ln("public static final String[] tokenNames;").ln("static {")
				.ln("\ttokenNames = new String[_SYMBOLIC_NAMES.length];")
				.ln("\tfor (int i = 0; i < tokenNames.length; i++) {")
				.ln("\t\ttokenNames[i] = VOCABULARY.getLiteralName(i);")
				.ln("\t\tif (tokenNames[i] == null) {").ln("\t\t\ttokenNames[i] = VOCABULARY.getSymbolicName(i);").ln("\t\t}").nl()
				.ln("\t\tif (tokenNames[i] == null) {").ln("\t\t\ttokenNames[i] = \"<INVALID>\";").ln("\t\t}")
				.ln("\t}").ln("}").nl()
				.ln("@Override").ln("@Deprecated").ln("public String[] getTokenNames() {").ln("\treturn tokenNames;").ln("}").nl()
				.ln("@Override").ln("@NotNull").ln("public Vocabulary getVocabulary() {").ln("\treturn VOCABULARY;").c('}');
		}
	}

	/**
	 * Writes the serialized ATN field and the deserialized {@code _ATN}.
	 *
	 * @param w destination writer
	 * @param model serialized ATN model
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitSerializedATN(DirectJavaWriter w, SerializedATN model) throws IOException {
		List<String[]> compactSegments = model.getCompactSegments();
		if (compactSegments != null && !compactSegments.isEmpty()) {
			emitCompactSerializedATN(w, compactSegments);
		}
		else {
			emitLegacySerializedATN(w, model);
		}
		w.ln("public static final ATN _ATN =").s("\tnew ATNDeserializer().deserialize(_serializedATN);");
	}

	private static void emitCompactSerializedATN(DirectJavaWriter w, List<String[]> compactSegments)
			throws IOException {
		int count = compactSegments.size();
		if (count == 1) {
			w.ln("public static final String _serializedATN =").push("\t");
			emitQuotedLines(w, compactSegments.get(0));
			w.pop().ln(";");
			return;
		}
		for (int s = 0; s < count; s++) {
			if (s > 0) w.nl();
			w.s("private static final String _serializedATNSegment").i(s).ln(" =").push("\t");
			emitQuotedLines(w, compactSegments.get(s));
			w.pop().c(';');
		}
		w.nl().s("public static final String _serializedATN = Utils.join(new String[] { ");
		for (int s = 0; s < count; s++) {
			if (s > 0) w.s(", ");
			w.s("_serializedATNSegment").i(s);
		}
		w.ln(" }, \"\");");
	}

	private static void emitLegacySerializedATN(DirectJavaWriter w, SerializedATN model) throws IOException {
		String[][] segments = model.getSegments();
		if (segments.length == 1) {
			w.ln("public static final String _serializedATN =").s("\t\"");
			List<String> ser = model.serialized;
			for (int i = 0, n = ser.size(); i < n; i++) {
				if (i > 0) w.wrap("\"+\n\t\"");
				w.s(ser.get(i));
			}
			w.ln("\";");
			return;
		}
		for (int s = 0; s < segments.length; s++) {
			if (s > 0) w.nl();
			w.s("private static final String _serializedATNSegment").i(s).ln(" =").s("\t\"");
			emitWrappedSegmentChars(w, segments[s]);
			w.s("\";");
		}
		w.nl().ln("public static final String _serializedATN = Utils.join(").ln("\tnew String[] {").push("\t\t");
		for (int s = 0; s < segments.length; s++) {
			if (s > 0) w.ln(",");
			w.s("_serializedATNSegment").i(s);
		}
		w.pop().nl().ln("\t},").ln("\t\"\"").ln(");");
	}

	private static void emitWrappedSegmentChars(DirectJavaWriter w, String[] chars) throws IOException {
		for (int i = 0; i < chars.length; i++) {
			if (i > 0) w.wrap("\"+\n\t\"");
			w.s(chars[i]);
		}
	}

	private static void emitQuotedLines(DirectJavaWriter w, String[] lines) throws IOException {
		for (int i = 0; i < lines.length; i++) {
			if (i > 0) w.ln(" +");
			w.c('"').s(lines[i]).c('"');
		}
	}
}
