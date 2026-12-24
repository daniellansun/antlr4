/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.junit.Test;

import java.io.File;

import static org.antlr.v4.test.tool.EndToEndHarnessSupport.compileAllStrict;
import static org.antlr.v4.test.tool.EndToEndHarnessSupport.runDriver;
import static org.antlr.v4.test.tool.EndToEndHarnessSupport.runTool;
import static org.antlr.v4.test.tool.EndToEndHarnessSupport.writeUtf8;
import static org.junit.Assert.assertEquals;

/**
 * Clean-room end-to-end tests covering ANTLR 4 embedded actions, rule
 * parameters/locals/returns, semantic predicates (dialect switching, contextual
 * keywords, lexer token gating), multi-mode island grammars with
 * {@code tokenVocab}, custom lexer channels, synthetic multi-token
 * {@code INDENT}/{@code DEDENT} emission, and composite grammar {@code import}.
 */
public class TestActionsPredicatesAndLexicalModesEndToEnd extends BaseTest {

	@Test
	public void testEmbeddedActionsRuleParametersLocalsAndReturns() throws Exception {
		// Part A: Constructor-parameterized column filter with locals and buildParseTree=false
		String rowFilterGrammar =
			"grammar RowFilter;\n" +
			"@parser::members {\n" +
			"    private int targetCol;\n" +
			"    public final java.util.List<String> picked = new java.util.ArrayList<String>();\n" +
			"    public RowFilterParser(TokenStream input, int targetCol) {\n" +
			"        this(input);\n" +
			"        this.targetCol = targetCol;\n" +
			"    }\n" +
			"}\n" +
			"table : row+ EOF ;\n" +
			"row locals [int col = 0]\n" +
			"      : ( CELL {\n" +
			"            $col++;\n" +
			"            if ($col == targetCol) { picked.add($CELL.text); }\n" +
			"        } )+ '\\r'? '\\n'\n" +
			"      ;\n" +
			"TAB   : '\\t' -> skip ;\n" +
			"CELL  : ~[\\t\\r\\n]+ ;\n";

		String rowFilterDriver =
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.CommonTokenStream;\n" +
			"public class RowFilterDriver {\n" +
			"    public static String run(String input) {\n" +
			"        RowFilterLexer lexer = new RowFilterLexer(CharStreams.fromString(input));\n" +
			"        RowFilterParser parser = new RowFilterParser(new CommonTokenStream(lexer), 2);\n" +
			"        parser.setBuildParseTree(false);\n" +
			"        parser.table();\n" +
			"        if (parser.getNumberOfSyntaxErrors() != 0) {\n" +
			"            throw new AssertionError(\"Syntax errors: \" + parser.getNumberOfSyntaxErrors());\n" +
			"        }\n" +
			"        return parser.picked.toString();\n" +
			"    }\n" +
			"}\n";

		File rowDir = new File(tmpdir, "row_filter");
		writeUtf8(rowDir, "RowFilter.g4", rowFilterGrammar);
		writeUtf8(rowDir, "RowFilterDriver.java", rowFilterDriver);
		runTool(rowDir, "-no-listener", "RowFilter.g4");
		compileAllStrict(rowDir, CLASSPATH);
		assertEquals(
			"[Tokyo, Zurich, Ottawa]",
			runDriver(rowDir, "RowFilterDriver", "JP\tTokyo\t100\nCH\tZurich\t200\nCA\tOttawa\t300\n")
		);

		// Part B: Data-driven length-prefixed sequence using rule parameter + semantic predicate
		String framedGrammar =
			"grammar FramedSeq;\n" +
			"frames     : group+ EOF ;\n" +
			"group      : INT seq[$INT.int] ;\n" +
			"seq[int n] locals [int i = 1]\n" +
			"           : ( {$i <= $n}? INT { $i++; } )*\n" +
			"           ;\n" +
			"INT        : [0-9]+ ;\n" +
			"WS         : [ \\t\\r\\n]+ -> skip ;\n";

		String framedDriver =
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.CommonTokenStream;\n" +
			"public class FramedSeqDriver {\n" +
			"    public static String run(String input) {\n" +
			"        FramedSeqLexer lexer = new FramedSeqLexer(CharStreams.fromString(input));\n" +
			"        FramedSeqParser parser = new FramedSeqParser(new CommonTokenStream(lexer));\n" +
			"        FramedSeqParser.FramesContext tree = parser.frames();\n" +
			"        if (parser.getNumberOfSyntaxErrors() != 0) {\n" +
			"            throw new AssertionError(\"Syntax errors: \" + parser.getNumberOfSyntaxErrors());\n" +
			"        }\n" +
			"        return tree.toStringTree(parser);\n" +
			"    }\n" +
			"}\n";

		File framedDir = new File(tmpdir, "framed_seq");
		writeUtf8(framedDir, "FramedSeq.g4", framedGrammar);
		writeUtf8(framedDir, "FramedSeqDriver.java", framedDriver);
		runTool(framedDir, "FramedSeq.g4");
		compileAllStrict(framedDir, CLASSPATH);
		assertEquals(
			"(frames (group 2 (seq 10 20)) (group 0 seq) (group 3 (seq 30 40 50)) <EOF>)",
			runDriver(framedDir, "FramedSeqDriver", "2 10 20 0 3 30 40 50")
		);

		// Part C: Inline action-evaluated expression with returns [int v]
		String inlineGrammar =
			"grammar InlineCalc;\n" +
			"eval returns [int v] : expr EOF { $v = $expr.v; } ;\n" +
			"expr returns [int v]\n" +
			"     : a=expr '*' b=expr { $v = $a.v * $b.v; }\n" +
			"     | a=expr '+' b=expr { $v = $a.v + $b.v; }\n" +
			"     | INT               { $v = $INT.int; }\n" +
			"     | '(' inner=expr ')' { $v = $inner.v; }\n" +
			"     ;\n" +
			"INT  : [0-9]+ ;\n" +
			"WS   : [ \\t\\r\\n]+ -> skip ;\n";

		String inlineDriver =
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.CommonTokenStream;\n" +
			"public class InlineCalcDriver {\n" +
			"    public static String run(String input) {\n" +
			"        InlineCalcLexer lexer = new InlineCalcLexer(CharStreams.fromString(input));\n" +
			"        InlineCalcParser parser = new InlineCalcParser(new CommonTokenStream(lexer));\n" +
			"        int v = parser.eval().v;\n" +
			"        if (parser.getNumberOfSyntaxErrors() != 0) {\n" +
			"            throw new AssertionError(\"Syntax errors: \" + parser.getNumberOfSyntaxErrors());\n" +
			"        }\n" +
			"        return String.valueOf(v);\n" +
			"    }\n" +
			"}\n";

		File inlineDir = new File(tmpdir, "inline_calc");
		writeUtf8(inlineDir, "InlineCalc.g4", inlineGrammar);
		writeUtf8(inlineDir, "InlineCalcDriver.java", inlineDriver);
		runTool(inlineDir, "-no-listener", "InlineCalc.g4");
		compileAllStrict(inlineDir, CLASSPATH);
		assertEquals("41", runDriver(inlineDir, "InlineCalcDriver", "5 + (4 + 2) * 6"));
	}

	@Test
	public void testSemanticPredicatesDialectSwitchAndContextualKeywords() throws Exception {
		// Part A: Parser dialect switch + soft contextual keywords
		String dialectGrammar =
			"grammar DialectLang;\n" +
			"@parser::members { public boolean strictYield = false; }\n" +
			"prog  : stmt+ EOF ;\n" +
			"stmt  : 'yield' ident ';'\n" +
			"      | ident '=' INT ';'\n" +
			"      | 'from' ident 'select' ident ';'\n" +
			"      ;\n" +
			"ident : ID\n" +
			"      | {!strictYield}? 'yield'\n" +
			"      | 'from'\n" +
			"      | 'select'\n" +
			"      ;\n" +
			"ID    : [a-zA-Z_][a-zA-Z0-9_]* ;\n" +
			"INT   : [0-9]+ ;\n" +
			"WS    : [ \\t\\r\\n]+ -> skip ;\n";

		String dialectDriver =
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.CommonTokenStream;\n" +
			"public class DialectDriver {\n" +
			"    public static String run(String modeAndInput) {\n" +
			"        int sep = modeAndInput.indexOf('|');\n" +
			"        boolean strict = Boolean.parseBoolean(modeAndInput.substring(0, sep));\n" +
			"        String input = modeAndInput.substring(sep + 1);\n" +
			"        DialectLangLexer lexer = new DialectLangLexer(CharStreams.fromString(input));\n" +
			"        DialectLangParser parser = new DialectLangParser(new CommonTokenStream(lexer));\n" +
			"        parser.removeErrorListeners();\n" +
			"        parser.strictYield = strict;\n" +
			"        DialectLangParser.ProgContext tree = parser.prog();\n" +
			"        return \"errors=\" + parser.getNumberOfSyntaxErrors() + \"|\" + tree.toStringTree(parser);\n" +
			"    }\n" +
			"}\n";

		File dialectDir = new File(tmpdir, "dialect");
		writeUtf8(dialectDir, "DialectLang.g4", dialectGrammar);
		writeUtf8(dialectDir, "DialectDriver.java", dialectDriver);
		runTool(dialectDir, "DialectLang.g4");
		compileAllStrict(dialectDir, CLASSPATH);

		String legacyRes = runDriver(dialectDir, "DialectDriver",
			"false|yield = 5; yield yield; from select select from;");
		assertEquals(
			"errors=0|(prog (stmt (ident yield) = 5 ;) (stmt yield (ident yield) ;) " +
			"(stmt from (ident select) select (ident from) ;) <EOF>)",
			legacyRes
		);

		String strictValid = runDriver(dialectDir, "DialectDriver",
			"true|yield from; from select select from;");
		assertEquals(
			"errors=0|(prog (stmt yield (ident from) ;) (stmt from (ident select) select (ident from) ;) <EOF>)",
			strictValid
		);

		String strictRejected = runDriver(dialectDir, "DialectDriver", "true|yield = 5;");
		assertEquals(true, strictRejected.startsWith("errors=1|") || strictRejected.startsWith("errors=2|"));

		// Part B: Lexer semantic predicate dynamically gating a token rule
		String lexPredGrammar =
			"lexer grammar PredLex;\n" +
			"@members { public boolean allowAtIdent = false; }\n" +
			"AT_ID : {allowAtIdent}? '@' [a-z]+ ;\n" +
			"AT    : '@' ;\n" +
			"ID    : [a-z]+ ;\n" +
			"WS    : [ \\t\\r\\n]+ -> skip ;\n";

		String lexPredDriver =
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.Token;\n" +
			"import java.util.ArrayList;\n" +
			"import java.util.List;\n" +
			"public class LexPredDriver {\n" +
			"    public static String run(String modeAndInput) {\n" +
			"        int sep = modeAndInput.indexOf('|');\n" +
			"        boolean allow = Boolean.parseBoolean(modeAndInput.substring(0, sep));\n" +
			"        String input = modeAndInput.substring(sep + 1);\n" +
			"        PredLex lexer = new PredLex(CharStreams.fromString(input));\n" +
			"        lexer.allowAtIdent = allow;\n" +
			"        List<String> out = new ArrayList<String>();\n" +
			"        for (Token t = lexer.nextToken(); t.getType() != Token.EOF; t = lexer.nextToken()) {\n" +
			"            out.add(lexer.getVocabulary().getSymbolicName(t.getType()) + \":\" + t.getText());\n" +
			"        }\n" +
			"        return out.toString();\n" +
			"    }\n" +
			"}\n";

		File lexPredDir = new File(tmpdir, "lex_pred");
		writeUtf8(lexPredDir, "PredLex.g4", lexPredGrammar);
		writeUtf8(lexPredDir, "LexPredDriver.java", lexPredDriver);
		runTool(lexPredDir, "PredLex.g4");
		compileAllStrict(lexPredDir, CLASSPATH);

		assertEquals("[AT:@, ID:tag]", runDriver(lexPredDir, "LexPredDriver", "false|@tag"));
		assertEquals("[AT_ID:@tag]", runDriver(lexPredDir, "LexPredDriver", "true|@tag"));
	}

	@Test
	public void testIslandGrammarWithLexerModesAndTokenVocab() throws Exception {
		String markupLexer =
			"lexer grammar MarkupLexer;\n" +
			"COMMENT     : '<!--' .*? '-->' ;\n" +
			"CDATA       : '<![CDATA[' .*? ']]>' ;\n" +
			"PI_OPEN     : '<?' -> more, pushMode(PROC_INSTR) ;\n" +
			"OPEN        : '<' -> pushMode(INSIDE_TAG) ;\n" +
			"ENTITY_REF  : '&' Name ';' ;\n" +
			"CHAR_REF    : '&#' [0-9]+ ';' | '&#x' [0-9a-fA-F]+ ';' ;\n" +
			"SEA_WS      : [ \\t\\r\\n]+ ;\n" +
			"TEXT        : ~[<&]+ ;\n" +
			"fragment Name : [a-zA-Z_][a-zA-Z0-9_:-]* ;\n" +
			"\n" +
			"mode INSIDE_TAG;\n" +
			"CLOSE       : '>' -> popMode ;\n" +
			"SLASH_CLOSE : '/>' -> popMode ;\n" +
			"SLASH       : '/' ;\n" +
			"EQUALS      : '=' ;\n" +
			"ATTR_VAL    : '\"' ~[<\"\\r\\n]* '\"' | '\\'' ~[<'\\r\\n]* '\\'' ;\n" +
			"NAME        : Name ;\n" +
			"TAG_WS      : [ \\t\\r\\n]+ -> skip ;\n" +
			"\n" +
			"mode PROC_INSTR;\n" +
			"PI          : '?>' -> popMode ;\n" +
			"PI_CHAR     : . -> more ;\n";

		String markupParser =
			"parser grammar MarkupParser;\n" +
			"options { tokenVocab = MarkupLexer; }\n" +
			"document : misc* element misc* EOF ;\n" +
			"element  : OPEN NAME attr* CLOSE content OPEN SLASH NAME CLOSE # PairedElem\n" +
			"         | OPEN NAME attr* SLASH_CLOSE                         # EmptyElem\n" +
			"         ;\n" +
			"attr     : NAME EQUALS ATTR_VAL ;\n" +
			"content  : chardata? ((element | ref | CDATA | PI | COMMENT) chardata?)* ;\n" +
			"ref      : ENTITY_REF | CHAR_REF ;\n" +
			"chardata : TEXT | SEA_WS ;\n" +
			"misc     : COMMENT | PI | SEA_WS ;\n";

		String driver =
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.CommonTokenStream;\n" +
			"import org.antlr.v4.runtime.tree.ParseTreeWalker;\n" +
			"import java.util.ArrayList;\n" +
			"import java.util.List;\n" +
			"public class MarkupDriver {\n" +
			"    public static String run(String input) {\n" +
			"        MarkupLexer lexer = new MarkupLexer(CharStreams.fromString(input));\n" +
			"        MarkupParser parser = new MarkupParser(new CommonTokenStream(lexer));\n" +
			"        MarkupParser.DocumentContext tree = parser.document();\n" +
			"        if (parser.getNumberOfSyntaxErrors() != 0) {\n" +
			"            throw new AssertionError(\"Markup syntax errors: \" + parser.getNumberOfSyntaxErrors());\n" +
			"        }\n" +
			"        final List<String> summary = new ArrayList<String>();\n" +
			"        ParseTreeWalker.DEFAULT.walk(new MarkupParserBaseListener() {\n" +
			"            @Override public void enterPairedElem(MarkupParser.PairedElemContext ctx) {\n" +
			"                String open = ctx.NAME(0).getText();\n" +
			"                String close = ctx.NAME(1).getText();\n" +
			"                if (!open.equals(close)) {\n" +
			"                    throw new AssertionError(\"Mismatched tag: \" + open + \" vs \" + close);\n" +
			"                }\n" +
			"                summary.add(\"open:\" + open + \"(attrs=\" + ctx.attr().size() + \")\");\n" +
			"            }\n" +
			"            @Override public void enterEmptyElem(MarkupParser.EmptyElemContext ctx) {\n" +
			"                summary.add(\"empty:\" + ctx.NAME().getText());\n" +
			"            }\n" +
			"            @Override public void enterRef(MarkupParser.RefContext ctx) {\n" +
			"                summary.add(\"ref:\" + ctx.getText());\n" +
			"            }\n" +
			"        }, tree);\n" +
			"        return summary.toString();\n" +
			"    }\n" +
			"}\n";

		File workDir = new File(tmpdir, "island_markup");
		writeUtf8(workDir, "MarkupLexer.g4", markupLexer);
		writeUtf8(workDir, "MarkupParser.g4", markupParser);
		writeUtf8(workDir, "MarkupDriver.java", driver);
		runTool(workDir, "MarkupLexer.g4");
		runTool(workDir, "MarkupParser.g4");
		compileAllStrict(workDir, CLASSPATH);

		String xml =
			"<?xml version=\"1.0\"?>\n" +
			"<!-- header -->\n" +
			"<doc lang=\"en\" rev='2'><p>Hi &amp; &#65;<br/><![CDATA[a < b & c]]></p></doc>\n";
		assertEquals(
			"[open:doc(attrs=2), open:p(attrs=0), ref:&amp;, ref:&#65;, empty:br]",
			runDriver(workDir, "MarkupDriver", xml)
		);
	}

	@Test
	public void testMultiChannelLexerRoutingAndHiddenChannelInspection() throws Exception {
		String lexerGrammar =
			"lexer grammar ChannelDemoLexer;\n" +
			"channels { DOC_CH, PRAGMA_CH }\n" +
			"VAL    : 'val' ;\n" +
			"EQ     : '=' ;\n" +
			"SEMI   : ';' ;\n" +
			"ID     : [a-zA-Z_][a-zA-Z0-9_]* ;\n" +
			"INT    : [0-9]+ ;\n" +
			"DOC    : '/**' .*? '*/' -> channel(DOC_CH) ;\n" +
			"PRAGMA : '#' ~[\\r\\n]* -> channel(PRAGMA_CH) ;\n" +
			"WS     : [ \\t\\r\\n]+ -> channel(HIDDEN) ;\n";

		String parserGrammar =
			"parser grammar ChannelDemoParser;\n" +
			"options { tokenVocab = ChannelDemoLexer; }\n" +
			"file   : decl+ EOF ;\n" +
			"decl   : VAL ID EQ INT SEMI ;\n";

		String driver =
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.CommonTokenStream;\n" +
			"import org.antlr.v4.runtime.Token;\n" +
			"import java.util.ArrayList;\n" +
			"import java.util.List;\n" +
			"public class ChannelDriver {\n" +
			"    public static String run(String input) {\n" +
			"        ChannelDemoLexer lexer = new ChannelDemoLexer(CharStreams.fromString(input));\n" +
			"        CommonTokenStream tokens = new CommonTokenStream(lexer);\n" +
			"        ChannelDemoParser parser = new ChannelDemoParser(tokens);\n" +
			"        ChannelDemoParser.FileContext tree = parser.file();\n" +
			"        if (parser.getNumberOfSyntaxErrors() != 0) {\n" +
			"            throw new AssertionError(\"Channel parse errors: \" + parser.getNumberOfSyntaxErrors());\n" +
			"        }\n" +
			"        List<String> docs = new ArrayList<String>();\n" +
			"        for (ChannelDemoParser.DeclContext d : tree.decl()) {\n" +
			"            List<Token> left = tokens.getHiddenTokensToLeft(d.getStart().getTokenIndex(), ChannelDemoLexer.DOC_CH);\n" +
			"            String docText = (left != null && !left.isEmpty()) ? left.get(left.size() - 1).getText() : \"none\";\n" +
			"            docs.add(d.ID().getText() + \"<-\" + docText);\n" +
			"        }\n" +
			"        List<String> pragmas = new ArrayList<String>();\n" +
			"        for (Token t : tokens.getTokens()) {\n" +
			"            if (t.getChannel() == ChannelDemoLexer.PRAGMA_CH) {\n" +
			"                pragmas.add(t.getText());\n" +
			"            }\n" +
			"        }\n" +
			"        return \"docs=\" + docs + \"|pragmas=\" + pragmas;\n" +
			"    }\n" +
			"}\n";

		File workDir = new File(tmpdir, "channels");
		writeUtf8(workDir, "ChannelDemoLexer.g4", lexerGrammar);
		writeUtf8(workDir, "ChannelDemoParser.g4", parserGrammar);
		writeUtf8(workDir, "ChannelDriver.java", driver);
		runTool(workDir, "ChannelDemoLexer.g4");
		runTool(workDir, "ChannelDemoParser.g4");
		compileAllStrict(workDir, CLASSPATH);

		String src =
			"#pragma strict\n" +
			"/** first value */\n" +
			"val alpha = 1;\n" +
			"#pragma inline\n" +
			"val beta = 2;\n";
		assertEquals(
			"docs=[alpha<-/** first value */, beta<-none]|pragmas=[#pragma strict, #pragma inline]",
			runDriver(workDir, "ChannelDriver", src)
		);
	}

	@Test
	public void testCustomLexerIndentDedentQueueAndCompositeGrammarImport() throws Exception {
		// Part A: Indentation-sensitive block language with multi-token emit queue
		String indentLexer =
			"lexer grammar IndentLangLexer;\n" +
			"tokens { INDENT, DEDENT }\n" +
			"@members {\n" +
			"    private final java.util.LinkedList<Token> pending = new java.util.LinkedList<Token>();\n" +
			"    private final java.util.ArrayDeque<Integer> indents = new java.util.ArrayDeque<Integer>();\n" +
			"    private boolean initialized = false;\n" +
			"    private void ensureInit() {\n" +
			"        if (!initialized) {\n" +
			"            indents.push(0);\n" +
			"            initialized = true;\n" +
			"        }\n" +
			"    }\n" +
			"    @Override public void emit(Token t) {\n" +
			"        super.setToken(t);\n" +
			"        pending.offer(t);\n" +
			"    }\n" +
			"    @Override public Token nextToken() {\n" +
			"        ensureInit();\n" +
			"        if (_input.LA(1) == IntStream.EOF && indents.size() > 1) {\n" +
			"            while (indents.size() > 1) {\n" +
			"                indents.pop();\n" +
			"                pending.offer(new CommonToken(DEDENT, \"<DEDENT>\"));\n" +
			"            }\n" +
			"            pending.offer(new CommonToken(Token.EOF, \"<EOF>\"));\n" +
			"        }\n" +
			"        Token next = pending.isEmpty() ? super.nextToken() : pending.poll();\n" +
			"        if (!pending.isEmpty() && next == getToken()) {\n" +
			"            return pending.poll();\n" +
			"        }\n" +
			"        return next;\n" +
			"    }\n" +
			"    private void handleNewline(String text) {\n" +
			"        ensureInit();\n" +
			"        int nextChar = _input.LA(1);\n" +
			"        if (nextChar == '\\r' || nextChar == '\\n' || nextChar == IntStream.EOF) {\n" +
			"            skip();\n" +
			"            return;\n" +
			"        }\n" +
			"        int spaces = 0;\n" +
			"        for (int i = text.length() - 1; i >= 0 && text.charAt(i) == ' '; i--) {\n" +
			"            spaces++;\n" +
			"        }\n" +
			"        emit(new CommonToken(NL, \"<NL>\"));\n" +
			"        int prev = indents.peek();\n" +
			"        if (spaces > prev) {\n" +
			"            indents.push(spaces);\n" +
			"            emit(new CommonToken(INDENT, \"<INDENT>\"));\n" +
			"        }\n" +
			"        else {\n" +
			"            while (spaces < indents.peek()) {\n" +
			"                indents.pop();\n" +
			"                emit(new CommonToken(DEDENT, \"<DEDENT>\"));\n" +
			"            }\n" +
			"        }\n" +
			"    }\n" +
			"}\n" +
			"IF    : 'if' ;\n" +
			"COLON : ':' ;\n" +
			"ID    : [a-z]+ ;\n" +
			"NL    : '\\r'? '\\n' ' '* { handleNewline(getText()); } ;\n" +
			"WS    : [ \\t]+ -> skip ;\n";

		String indentParser =
			"parser grammar IndentLangParser;\n" +
			"options { tokenVocab = IndentLangLexer; }\n" +
			"file  : stmt+ EOF ;\n" +
			"stmt  : IF ID COLON NL INDENT stmt+ DEDENT # IfBlock\n" +
			"      | ID NL?                              # ActionStmt\n" +
			"      ;\n";

		String indentDriver =
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.CommonTokenStream;\n" +
			"public class IndentDriver {\n" +
			"    public static String run(String input) {\n" +
			"        IndentLangLexer lexer = new IndentLangLexer(CharStreams.fromString(input));\n" +
			"        IndentLangParser parser = new IndentLangParser(new CommonTokenStream(lexer));\n" +
			"        IndentLangParser.FileContext tree = parser.file();\n" +
			"        if (parser.getNumberOfSyntaxErrors() != 0) {\n" +
			"            throw new AssertionError(\"Indent parse errors: \" + parser.getNumberOfSyntaxErrors());\n" +
			"        }\n" +
			"        return tree.toStringTree(parser);\n" +
			"    }\n" +
			"}\n";

		File indentDir = new File(tmpdir, "indent_lang");
		writeUtf8(indentDir, "IndentLangLexer.g4", indentLexer);
		writeUtf8(indentDir, "IndentLangParser.g4", indentParser);
		writeUtf8(indentDir, "IndentDriver.java", indentDriver);
		runTool(indentDir, "IndentLangLexer.g4");
		runTool(indentDir, "IndentLangParser.g4");
		compileAllStrict(indentDir, CLASSPATH);

		String indentedInput =
			"if a:\n" +
			"  stepone\n" +
			"\n" +
			"  if b:\n" +
			"    deep\n" +
			"    deeper\n" +
			"done\n";
		assertEquals(
			"(file (stmt if a : <NL> <INDENT> (stmt stepone <NL>) " +
			"(stmt if b : <NL> <INDENT> (stmt deep <NL>) (stmt deeper <NL>) <DEDENT>) <DEDENT>) " +
			"(stmt done) <EOF>)",
			runDriver(indentDir, "IndentDriver", indentedInput)
		);

		// Part B: Composite grammar import + lexer type/more/skip commands
		String baseLex =
			"lexer grammar CommonTokens;\n" +
			"NUM       : [0-9]+ ;\n" +
			"HEX_NUM   : '0x' [0-9a-fA-F]+ -> type(NUM) ;\n" +
			"STR_PREF  : 'r' -> more ;\n" +
			"STR       : '\"' ~'\"'* '\"' ;\n" +
			"WS        : [ \\t\\r\\n]+ -> skip ;\n";

		String compositeGrammar =
			"grammar CompositeCalc;\n" +
			"import CommonTokens;\n" +
			"list : item (',' item)* EOF ;\n" +
			"item : NUM | STR ;\n";

		String compositeDriver =
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.CommonTokenStream;\n" +
			"public class CompositeDriver {\n" +
			"    public static String run(String input) {\n" +
			"        CompositeCalcLexer lexer = new CompositeCalcLexer(CharStreams.fromString(input));\n" +
			"        CompositeCalcParser parser = new CompositeCalcParser(new CommonTokenStream(lexer));\n" +
			"        CompositeCalcParser.ListContext tree = parser.list();\n" +
			"        if (parser.getNumberOfSyntaxErrors() != 0) {\n" +
			"            throw new AssertionError(\"Composite parse errors: \" + parser.getNumberOfSyntaxErrors());\n" +
			"        }\n" +
			"        return tree.toStringTree(parser);\n" +
			"    }\n" +
			"}\n";

		File compDir = new File(tmpdir, "composite_import");
		writeUtf8(compDir, "CommonTokens.g4", baseLex);
		writeUtf8(compDir, "CompositeCalc.g4", compositeGrammar);
		writeUtf8(compDir, "CompositeDriver.java", compositeDriver);
		runTool(compDir, "CompositeCalc.g4");
		compileAllStrict(compDir, CLASSPATH);
		assertEquals(
			"(list (item 42) , (item 0xFF) , (item r\"hello\") <EOF>)",
			runDriver(compDir, "CompositeDriver", "42, 0xFF, r\"hello\"")
		);
	}
}
