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
 * {@link LexerFile}, {@link ListenerFile}, {@link BaseListenerFile},
 * {@link VisitorFile}, {@link BaseVisitorFile}), split-parser views
 * ({@code DFA}, {@code Contexts}, {@code Lean}), vocabulary/metadata tables,
 * and {@link SerializedATN}.
 */
final class DirectJavaMetadataEmitter {
	private DirectJavaMetadataEmitter() {
	}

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
		w.pop().nl().nl().ln("\tstatic String getSerializedATN() { return _serializedATN; }").c('}');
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
			w.ln("\tpublic static final int").push("\t\t");
			emitWrappedTokenMap(w, p.tokens);
			w.pop().ln(";");
		}
		w.ln("\tpublic static final int").push("\t\t");
		emitWrappedRuleConstants(w, p.rules);
		w.pop().ln(";");

		emitRuleNames(w, p);
		// Java.stg:258-260: <endif>\n\n\t<vocabulary> emits no extra blank line after ruleNames.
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
				.ln("\t@Override").s("\tpublic String getSerializedATN() { return ").s(atnExpr).ln("; }")
				.ln("\t@NotNull").ln("\tprivate FailedPredicateException createFailedPredicateException() {").ln("\t\treturn createFailedPredicateException(null);").ln("\t}").nl()
				.ln("\t@NotNull").ln("\tprivate FailedPredicateException createFailedPredicateException(@Nullable String predicate) {").ln("\t\treturn createFailedPredicateException(predicate, null);").ln("\t}").nl()
				.ln("\t@NotNull").ln("\tprotected FailedPredicateException createFailedPredicateException(@Nullable String predicate, @Nullable String message) {").ln("\t\treturn new FailedPredicateException(this, predicate, message);").ln("\t}");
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
		}
		else if (!hasSempreds && !hasAllowListed) {
			w.nl();
		}
		w.c('}');
	}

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
			w.ln("\tpublic static final int").push("\t\t");
			emitWrappedTokenMap(w, lx.tokens);
			w.pop().ln(";");
		}
		if (lx.channels != null && !lx.channels.isEmpty()) {
			w.ln("\tpublic static final int").push("\t\t");
			emitWrappedTokenMap(w, lx.channels);
			w.pop().ln(";");
		}
		if (lx.modes != null && lx.modes.size() > 1) {
			w.ln("\tpublic static final int").push("\t\t");
			emitWrappedModeConstants(w, lx.modes);
			w.pop().ln(";");
		}

		w.ln("\tpublic static String[] channelNames = {").s("\t\t\"DEFAULT_TOKEN_CHANNEL\", \"HIDDEN\"");
		if (lx.channels != null && !lx.channels.isEmpty()) {
			w.s(", ").anchor();
			boolean first = true;
			for (String ch : lx.channels.keySet()) {
				if (!first) w.s(", ").wrapNl();
				first = false;
				w.c('"').s(ch).c('"');
			}
			w.unanchor();
		}
		w.nl().ln("\t};").nl().ln("\tpublic static String[] modeNames = {").push("\t\t");
		emitWrappedQuotedStrings(w, lx.modes);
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
				.ln("\t@Override").ln("\t@NotNull").ln("\tpublic String[] getModeNames() { return modeNames; }");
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
		w.pop().nl().c('}');
	}

	static void emitFileHeaderAndPkg(DirectJavaWriter w, String gfn, String ver, String pkg) throws IOException {
		w.s("// Generated from ").s(DirectJavaWriter.escapeJava(gfn)).s(" by ANTLR ").ln(ver);
		if (pkg != null && !pkg.isEmpty()) w.s("package ").s(pkg).ln(";");
	}

	private static void emitNamedAction(DirectJavaWriter w, Map<String, Action> actions, String key, String ctxPrefix)
			throws IOException {
		Action act = actions != null ? actions.get(key) : null;
		if (act != null) { DirectJavaActionEmitter.emitAction(w, act, ctxPrefix); w.nl(); }
	}

	private static void emitWrappedTokenMap(DirectJavaWriter w, Map<String, Integer> map) throws IOException {
		w.anchor();
		boolean first = true;
		for (Map.Entry<String, Integer> e : map.entrySet()) {
			if (!first) w.s(", ").wrapNl();
			first = false;
			w.s(e.getKey()).c('=').i(e.getValue().intValue());
		}
		w.unanchor();
	}

	private static void emitWrappedRuleConstants(DirectJavaWriter w, Collection<Rule> rules) throws IOException {
		w.anchor();
		boolean first = true;
		for (Rule r : rules) {
			if (!first) w.s(", ").wrapNl();
			first = false;
			w.s("RULE_").s(r.name).s(" = ").i(r.index);
		}
		w.unanchor();
	}

	private static void emitWrappedModeConstants(DirectJavaWriter w, Collection<String> modes) throws IOException {
		w.anchor();
		Iterator<String> it = modes.iterator();
		if (it.hasNext()) it.next();
		int idx = 1;
		while (it.hasNext()) {
			if (idx > 1) w.s(", ").wrapNl();
			w.s(it.next()).c('=').i(idx++);
		}
		w.unanchor();
	}

	private static void emitWrappedQuotedStrings(DirectJavaWriter w, Collection<String> items) throws IOException {
		w.anchor();
		boolean first = true;
		for (String item : items) {
			if (!first) w.s(", ").wrapNl();
			first = false;
			w.c('"').s(item).c('"');
		}
		w.unanchor();
	}

	private static void emitWrappedNullableItems(DirectJavaWriter w, List<String> items) throws IOException {
		w.anchor();
		for (int i = 0, n = items.size(); i < n; i++) {
			if (i > 0) w.s(", ").wrapNl();
			String item = items.get(i);
			w.s(item != null ? item : "null");
		}
		w.unanchor();
	}

	private static void emitRuleNames(DirectJavaWriter w, Recognizer recog) throws IOException {
		if (recog.packedRuleNames != null && !recog.packedRuleNames.isEmpty()) {
			w.s("\tpublic static final String[] ruleNames = org.antlr.v4.runtime.misc.Utils.unpackNames(")
				.w(recog.packedRuleNames).ln(");");
		}
		else {
			w.ln("\tprivate static String[] makeRuleNames() {").ln("\t\treturn new String[] {").push("\t\t\t");
			emitWrappedQuotedStrings(w, recog.ruleNames);
			w.pop().nl().ln("\t\t};").ln("\t}").ln("\tpublic static final String[] ruleNames = makeRuleNames();");
		}
	}

	private static void emitVocabulary(DirectJavaWriter w, Recognizer recog) throws IOException {
		if (recog.packedLiteralNames != null && !recog.packedLiteralNames.isEmpty()) {
			w.s("private static final String[] _LITERAL_NAMES = org.antlr.v4.runtime.misc.Utils.unpackNames(")
				.w(recog.packedLiteralNames).ln(");");
		}
		else {
			w.ln("private static String[] makeLiteralNames() {").ln("\treturn new String[] {").push("\t\t");
			emitWrappedNullableItems(w, recog.literalNames);
			w.pop().nl().ln("\t};").ln("}").ln("private static final String[] _LITERAL_NAMES = makeLiteralNames();");
		}
		if (recog.packedSymbolicNames != null && !recog.packedSymbolicNames.isEmpty()) {
			w.s("private static final String[] _SYMBOLIC_NAMES = org.antlr.v4.runtime.misc.Utils.unpackNames(")
				.w(recog.packedSymbolicNames).ln(");");
		}
		else {
			w.ln("private static String[] makeSymbolicNames() {").ln("\treturn new String[] {").push("\t\t");
			emitWrappedNullableItems(w, recog.symbolicNames);
			w.pop().nl().ln("\t};").ln("}").ln("private static final String[] _SYMBOLIC_NAMES = makeSymbolicNames();");
		}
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

	static void emitSerializedATN(DirectJavaWriter w, SerializedATN model) throws IOException {
		List<String[]> compactSegments = model.getCompactSegments();
		if (compactSegments != null && !compactSegments.isEmpty()) {
			if (compactSegments.size() > 1) {
				for (int s = 0, ns = compactSegments.size(); s < ns; s++) {
					if (s > 0) w.nl();
					w.s("private static final String _serializedATNSegment").i(s).ln(" =").push("\t");
					emitQuotedLines(w, compactSegments.get(s));
					w.pop().c(';');
				}
				w.nl().s("public static final String _serializedATN = Utils.join(new String[] { ");
				for (int s = 0, ns = compactSegments.size(); s < ns; s++) {
					if (s > 0) w.s(", ");
					w.s("_serializedATNSegment").i(s);
				}
				w.ln(" }, \"\");");
			}
			else {
				w.ln("public static final String _serializedATN =").push("\t");
				emitQuotedLines(w, compactSegments.get(0));
				w.pop().ln(";");
			}
		}
		else {
			String[][] segments = model.getSegments();
			if (segments.length > 1) {
				for (int s = 0; s < segments.length; s++) {
					if (s > 0) w.nl();
					w.s("private static final String _serializedATNSegment").i(s).ln(" =").s("\t\"");
					for (int i = 0; i < segments[s].length; i++) {
						if (i > 0) w.wrap("\"+\n\t\"");
						w.s(segments[s][i]);
					}
					w.s("\";");
				}
				w.nl().ln("public static final String _serializedATN = Utils.join(").ln("\tnew String[] {").push("\t\t");
				for (int s = 0; s < segments.length; s++) {
					if (s > 0) w.ln(",");
					w.s("_serializedATNSegment").i(s);
				}
				w.pop().nl().ln("\t},").ln("\t\"\"").ln(");");
			}
			else {
				w.ln("public static final String _serializedATN =").s("\t\"");
				List<String> ser = model.serialized;
				for (int i = 0, n = ser.size(); i < n; i++) {
					if (i > 0) w.wrap("\"+\n\t\"");
					w.s(ser.get(i));
				}
				w.ln("\";");
			}
		}
		w.ln("public static final ATN _ATN =").s("\tnew ATNDeserializer().deserialize(_serializedATN);");
	}

	private static void emitQuotedLines(DirectJavaWriter w, String[] lines) throws IOException {
		for (int i = 0; i < lines.length; i++) {
			if (i > 0) w.ln(" +");
			w.c('"').s(lines[i]).c('"');
		}
	}
}
