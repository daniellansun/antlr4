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
import static org.junit.Assert.assertTrue;

/**
 * Clean-room end-to-end tests for ANTLR 4 error reporting, recovery strategies,
 * two-stage {@code SLL -> LL} parsing, diagnostic ambiguity/context-sensitivity
 * detection, custom {@link org.antlr.v4.runtime.TokenFactory}, and constant-memory
 * unbuffered streaming ({@code setBuildParseTree(false)} + parse listener).
 */
public class TestErrorRecoveryAndCustomRuntimeEndToEnd extends BaseTest {

	@Test
	public void testCustomErrorListenerRuleStackAndUnderlineDiagnostics() throws Exception {
		String grammar =
			"grammar ScriptLang;\n" +
			"prog : stmt+ EOF ;\n" +
			"stmt : 'let' ID '=' INT ';'\n" +
			"     | 'call' ID '(' INT ')' ';'\n" +
			"     ;\n" +
			"ID   : [a-zA-Z_][a-zA-Z0-9_]* ;\n" +
			"INT  : [0-9]+ ;\n" +
			"WS   : [ \\t\\r\\n]+ -> skip ;\n";

		String driver =
			"import org.antlr.v4.runtime.BaseErrorListener;\n" +
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.CommonTokenStream;\n" +
			"import org.antlr.v4.runtime.Parser;\n" +
			"import org.antlr.v4.runtime.RecognitionException;\n" +
			"import org.antlr.v4.runtime.Recognizer;\n" +
			"import org.antlr.v4.runtime.Token;\n" +
			"import java.util.ArrayList;\n" +
			"import java.util.Collections;\n" +
			"import java.util.List;\n" +
			"public class UnderlineErrorDriver {\n" +
			"    private static final class Collector extends BaseErrorListener {\n" +
			"        final List<String> entries = new ArrayList<String>();\n" +
			"        @Override\n" +
			"        public <T extends Token> void syntaxError(Recognizer<T, ?> recognizer, T offendingSymbol,\n" +
			"                                int line, int charPositionInLine, String msg,\n" +
			"                                RecognitionException e) {\n" +
			"            List<String> stack = ((Parser) recognizer).getRuleInvocationStack();\n" +
			"            Collections.reverse(stack);\n" +
			"            CommonTokenStream tokens = (CommonTokenStream) recognizer.getInputStream();\n" +
			"            String[] lines = tokens.getTokenSource().getInputStream().toString().split(\"\\r?\\n\");\n" +
			"            String srcLine = line >= 1 && line <= lines.length ? lines[line - 1] : \"\";\n" +
			"            StringBuilder caret = new StringBuilder();\n" +
			"            for (int i = 0; i < charPositionInLine; i++) { caret.append(' '); }\n" +
			"            Token tok = offendingSymbol;\n" +
			"            int width = (tok != null && tok.getStartIndex() >= 0 && tok.getStopIndex() >= tok.getStartIndex())\n" +
			"                ? (tok.getStopIndex() - tok.getStartIndex() + 1) : 1;\n" +
			"            for (int i = 0; i < width; i++) { caret.append('^'); }\n" +
			"            entries.add(stack + \"@\" + line + \":\" + charPositionInLine + \"|\" + srcLine + \"|\" + caret + \"|\" + msg);\n" +
			"        }\n" +
			"    }\n" +
			"    public static String run(String input) {\n" +
			"        ScriptLangLexer lexer = new ScriptLangLexer(CharStreams.fromString(input));\n" +
			"        CommonTokenStream tokens = new CommonTokenStream(lexer);\n" +
			"        ScriptLangParser parser = new ScriptLangParser(tokens);\n" +
			"        parser.removeErrorListeners();\n" +
			"        Collector collector = new Collector();\n" +
			"        parser.addErrorListener(collector);\n" +
			"        ScriptLangParser.ProgContext tree = parser.prog();\n" +
			"        StringBuilder sb = new StringBuilder();\n" +
			"        sb.append(\"stmts=\").append(tree.stmt().size()).append(\";errors=\").append(collector.entries.size());\n" +
			"        for (String entry : collector.entries) {\n" +
			"            sb.append('\\n').append(entry);\n" +
			"        }\n" +
			"        return sb.toString();\n" +
			"    }\n" +
			"}\n";

		File workDir = new File(tmpdir, "underline_err");
		writeUtf8(workDir, "ScriptLang.g4", grammar);
		writeUtf8(workDir, "UnderlineErrorDriver.java", driver);
		runTool(workDir, "ScriptLang.g4");
		compileAllStrict(workDir, CLASSPATH);

		String input =
			"let a = 10\n" +       // missing ';' -> single-token insertion before 'call'
			"call ok(1);\n" +
			"let ; b = 20;\n" +    // extraneous ';' -> single-token deletion
			"call run(99);\n";     // cleanly recovered
		String out = runDriver(workDir, "UnderlineErrorDriver", input);
		assertTrue("Expected 4 recovered statements and 2 syntax errors, got:\n" + out,
			out.startsWith("stmts=4;errors=2\n"));
		assertTrue("Expected rule stack [prog, stmt] insertion diagnostic, got:\n" + out,
			out.contains("[prog, stmt]@2:0|call ok(1);|^^^^|missing ';' at 'call'"));
		assertTrue("Expected extraneous ';' caret underline at col 4, got:\n" + out,
			out.contains("[prog, stmt]@3:4|let ; b = 20;|    ^|extraneous input ';' expecting ID"));
	}

	@Test
	public void testBailErrorStrategyTwoStageSllToLlFallback() throws Exception {
		// On "p a x", SLL without caller context greedily picks sub alt 1 ('a' 'x')
		// and fails at outer 'x'; LL uses caller context and picks sub alt 2 ('a').
		// On "q a x y", SLL succeeds directly in Stage 1 without falling back.
		String grammar =
			"grammar TwoStage;\n" +
			"prog : 'p' sub 'x' EOF\n" +
			"     | 'q' sub 'y' EOF\n" +
			"     ;\n" +
			"sub  : 'a' 'x'\n" +
			"     | 'a'\n" +
			"     ;\n" +
			"WS   : [ \\t\\r\\n]+ -> skip ;\n";

		String driver =
			"import org.antlr.v4.runtime.BailErrorStrategy;\n" +
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.CommonTokenStream;\n" +
			"import org.antlr.v4.runtime.DefaultErrorStrategy;\n" +
			"import org.antlr.v4.runtime.atn.PredictionMode;\n" +
			"import org.antlr.v4.runtime.misc.ParseCancellationException;\n" +
			"public class TwoStageDriver {\n" +
			"    public static String run(String input) {\n" +
			"        TwoStageLexer lexer = new TwoStageLexer(CharStreams.fromString(input));\n" +
			"        CommonTokenStream tokens = new CommonTokenStream(lexer);\n" +
			"        TwoStageParser parser = new TwoStageParser(tokens);\n" +
			"        parser.removeErrorListeners();\n" +
			"        parser.setErrorHandler(new BailErrorStrategy());\n" +
			"        parser.getInterpreter().setPredictionMode(PredictionMode.SLL);\n" +
			"        try {\n" +
			"            TwoStageParser.ProgContext tree = parser.prog();\n" +
			"            return \"SLL:\" + tree.toStringTree(parser);\n" +
			"        }\n" +
			"        catch (ParseCancellationException ex) {\n" +
			"            tokens.seek(0);\n" +
			"            parser.reset();\n" +
			"            parser.setErrorHandler(new DefaultErrorStrategy());\n" +
			"            parser.getInterpreter().setPredictionMode(PredictionMode.LL);\n" +
			"            TwoStageParser.ProgContext tree = parser.prog();\n" +
			"            if (parser.getNumberOfSyntaxErrors() != 0) {\n" +
			"                throw new AssertionError(\"LL fallback errors: \" + parser.getNumberOfSyntaxErrors());\n" +
			"            }\n" +
			"            return \"LL:\" + tree.toStringTree(parser);\n" +
			"        }\n" +
			"    }\n" +
			"}\n";

		File workDir = new File(tmpdir, "two_stage");
		writeUtf8(workDir, "TwoStage.g4", grammar);
		writeUtf8(workDir, "TwoStageDriver.java", driver);
		runTool(workDir, "TwoStage.g4");
		compileAllStrict(workDir, CLASSPATH);

		assertEquals("SLL:(prog q (sub a x) y <EOF>)", runDriver(workDir, "TwoStageDriver", "q a x y"));
		assertEquals("LL:(prog p (sub a) x <EOF>)", runDriver(workDir, "TwoStageDriver", "p a x"));
	}

	@Test
	public void testCustomErrorStrategyAndErrorAlternativeRecovery() throws Exception {
		String grammar =
			"grammar AssignSpec;\n" +
			"file   : assign+ EOF ;\n" +
			"assign : ID '=' INT ';'\n" +
			"       | ID '=' ';' { notifyErrorListeners(\"missing right-hand integer\"); }\n" +
			"       ;\n" +
			"ID     : [a-zA-Z]+ ;\n" +
			"INT    : [0-9]+ ;\n" +
			"WS     : [ \\t\\r\\n]+ -> skip ;\n";

		String driver =
			"import org.antlr.v4.runtime.BaseErrorListener;\n" +
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.CommonTokenStream;\n" +
			"import org.antlr.v4.runtime.DefaultErrorStrategy;\n" +
			"import org.antlr.v4.runtime.InputMismatchException;\n" +
			"import org.antlr.v4.runtime.Parser;\n" +
			"import org.antlr.v4.runtime.RecognitionException;\n" +
			"import org.antlr.v4.runtime.Recognizer;\n" +
			"import org.antlr.v4.runtime.Token;\n" +
			"import java.util.ArrayList;\n" +
			"import java.util.List;\n" +
			"public class CustomStrategyDriver {\n" +
			"    private static final class StrictNoRecoverStrategy extends DefaultErrorStrategy {\n" +
			"        @Override public void recover(Parser recognizer, RecognitionException e) {\n" +
			"            throw new IllegalStateException(\"abort-recover:\" + e.getOffendingToken().getText(), e);\n" +
			"        }\n" +
			"        @Override public Token recoverInline(Parser recognizer) throws RecognitionException {\n" +
			"            throw new IllegalStateException(\"abort-inline:\" + recognizer.getCurrentToken().getText(),\n" +
			"                new InputMismatchException(recognizer));\n" +
			"        }\n" +
			"        @Override public void sync(Parser recognizer) {\n" +
			"        }\n" +
			"    }\n" +
			"    public static String run(String modeAndInput) {\n" +
			"        int sep = modeAndInput.indexOf('|');\n" +
			"        String mode = modeAndInput.substring(0, sep);\n" +
			"        String input = modeAndInput.substring(sep + 1);\n" +
			"        AssignSpecLexer lexer = new AssignSpecLexer(CharStreams.fromString(input));\n" +
			"        AssignSpecParser parser = new AssignSpecParser(new CommonTokenStream(lexer));\n" +
			"        parser.removeErrorListeners();\n" +
			"        final List<String> msgs = new ArrayList<String>();\n" +
			"        parser.addErrorListener(new BaseErrorListener() {\n" +
			"            @Override public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int line, int col,\n" +
			"                                              String msg, RecognitionException e) {\n" +
			"                msgs.add(line + \":\" + msg);\n" +
			"            }\n" +
			"        });\n" +
			"        if (\"STRICT\".equals(mode)) {\n" +
			"            parser.setErrorHandler(new StrictNoRecoverStrategy());\n" +
			"            try {\n" +
			"                parser.file();\n" +
			"                return \"OK\";\n" +
			"            }\n" +
			"            catch (IllegalStateException ex) {\n" +
			"                return ex.getMessage();\n" +
			"            }\n" +
			"        }\n" +
			"        AssignSpecParser.FileContext tree = parser.file();\n" +
			"        return \"count=\" + tree.assign().size() + \";msgs=\" + msgs;\n" +
			"    }\n" +
			"}\n";

		File workDir = new File(tmpdir, "custom_strategy");
		writeUtf8(workDir, "AssignSpec.g4", grammar);
		writeUtf8(workDir, "CustomStrategyDriver.java", driver);
		runTool(workDir, "AssignSpec.g4");
		compileAllStrict(workDir, CLASSPATH);

		assertEquals(
			"count=2;msgs=[1:missing right-hand integer]",
			runDriver(workDir, "CustomStrategyDriver", "ALT|x = ; y = 7;")
		);
		assertEquals(
			"abort-recover:bad",
			runDriver(workDir, "CustomStrategyDriver", "STRICT|x = bad;")
		);
		assertEquals(
			"abort-inline:bad",
			runDriver(workDir, "CustomStrategyDriver", "STRICT|x = 1 bad;")
		);
	}

	@Test
	public void testAmbiguityAndContextSensitivityDiagnosticListener() throws Exception {
		String grammar =
			"grammar AmbigAndCtx;\n" +
			"ambigRoot : (expr ';' | ID '(' ')' ';') EOF ;\n" +
			"expr      : ID '(' ')' | ID ;\n" +
			"ctxRoot   : ('p' sub 'x' | 'q' sub 'y') EOF ;\n" +
			"sub       : 'a' 'x' | 'a' ;\n" +
			"ID        : [a-z]+ ;\n" +
			"WS        : [ \\t\\r\\n]+ -> skip ;\n";

		String driver =
			"import org.antlr.v4.runtime.BaseErrorListener;\n" +
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.CommonTokenStream;\n" +
			"import org.antlr.v4.runtime.DiagnosticErrorListener;\n" +
			"import org.antlr.v4.runtime.Parser;\n" +
			"import org.antlr.v4.runtime.RecognitionException;\n" +
			"import org.antlr.v4.runtime.Recognizer;\n" +
			"import org.antlr.v4.runtime.Token;\n" +
			"import org.antlr.v4.runtime.atn.ATNConfigSet;\n" +
			"import org.antlr.v4.runtime.atn.PredictionMode;\n" +
			"import org.antlr.v4.runtime.atn.SimulatorState;\n" +
			"import org.antlr.v4.runtime.dfa.DFA;\n" +
			"import java.util.ArrayList;\n" +
			"import java.util.BitSet;\n" +
			"import java.util.List;\n" +
			"public class DiagListenerDriver {\n" +
			"    public static String run(String modeAndInput) {\n" +
			"        int sep = modeAndInput.indexOf('|');\n" +
			"        String mode = modeAndInput.substring(0, sep);\n" +
			"        String input = modeAndInput.substring(sep + 1);\n" +
			"        AmbigAndCtxLexer lexer = new AmbigAndCtxLexer(CharStreams.fromString(input));\n" +
			"        AmbigAndCtxParser parser = new AmbigAndCtxParser(new CommonTokenStream(lexer));\n" +
			"        parser.removeErrorListeners();\n" +
			"        parser.getInterpreter().reportAmbiguities = true;\n" +
			"        parser.getInterpreter().setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);\n" +
			"        final List<String> events = new ArrayList<String>();\n" +
			"        // Ensure DiagnosticErrorListener does not throw when composed alongside custom spy\n" +
			"        parser.addErrorListener(new DiagnosticErrorListener(true) {\n" +
			"            @Override public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym,\n" +
			"                                              int line, int col, String msg,\n" +
			"                                              RecognitionException e) {\n" +
			"                events.add(\"diag:\" + msg);\n" +
			"            }\n" +
			"        });\n" +
			"        parser.addErrorListener(new BaseErrorListener() {\n" +
			"            @Override public void reportAmbiguity(Parser r, DFA dfa, int start, int stop, boolean exact,\n" +
			"                                                  BitSet ambigAlts, ATNConfigSet configs) {\n" +
			"                events.add(\"ambig:exact=\" + exact + \":alts=\" + ambigAlts + \":\" + start + \"..\" + stop);\n" +
			"            }\n" +
			"            @Override public void reportAttemptingFullContext(Parser r, DFA dfa, int start, int stop,\n" +
			"                                                              BitSet conflictingAlts, SimulatorState conflictState) {\n" +
			"                events.add(\"fullctx:\" + start + \"..\" + stop);\n" +
			"            }\n" +
			"            @Override public void reportContextSensitivity(Parser r, DFA dfa, int start, int stop,\n" +
			"                                                           int prediction, SimulatorState acceptState) {\n" +
			"                events.add(\"ctxsens:pred=\" + prediction + \":\" + start + \"..\" + stop);\n" +
			"            }\n" +
			"        });\n" +
			"        if (\"AMBIG\".equals(mode)) {\n" +
			"            parser.ambigRoot();\n" +
			"        }\n" +
			"        else {\n" +
			"            parser.ctxRoot();\n" +
			"        }\n" +
			"        return events.toString();\n" +
			"    }\n" +
			"}\n";

		File workDir = new File(tmpdir, "diag_listener");
		writeUtf8(workDir, "AmbigAndCtx.g4", grammar);
		writeUtf8(workDir, "DiagListenerDriver.java", driver);
		runTool(workDir, "AmbigAndCtx.g4");
		compileAllStrict(workDir, CLASSPATH);

		String ambigEvents = runDriver(workDir, "DiagListenerDriver", "AMBIG|foo();");
		assertTrue("Expected exact ambiguity on alts {1, 2}, got: " + ambigEvents,
			ambigEvents.contains("ambig:exact=true:alts={1, 2}:0..3"));
		assertTrue("Expected DiagnosticErrorListener ambiguity report, got: " + ambigEvents,
			ambigEvents.contains("diag:reportAmbiguity"));

		String ctxEvents = runDriver(workDir, "DiagListenerDriver", "CTX|p a x");
		assertTrue("Expected full-context attempt on 'p a x', got: " + ctxEvents,
			ctxEvents.contains("fullctx:"));
		assertTrue("Expected context-sensitivity resolution to alt 2 on 'p a x', got: " + ctxEvents,
			ctxEvents.contains("ctxsens:pred=2:"));
	}

	@Test
	public void testCustomTokenFactoryAndUnbufferedConstantMemoryStreaming() throws Exception {
		String grammar =
			"grammar StreamItems;\n" +
			"stream : item+ EOF ;\n" +
			"item   : 'item' ID '=' INT ';' ;\n" +
			"ID     : [a-zA-Z]+ ;\n" +
			"INT    : [0-9]+ ;\n" +
			"WS     : [ \\t\\r\\n]+ -> skip ;\n";

		String driver =
			"import org.antlr.v4.runtime.CharStream;\n" +
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.CommonToken;\n" +
			"import org.antlr.v4.runtime.CommonTokenFactory;\n" +
			"import org.antlr.v4.runtime.CommonTokenStream;\n" +
			"import org.antlr.v4.runtime.TokenFactory;\n" +
			"import org.antlr.v4.runtime.TokenSource;\n" +
			"import org.antlr.v4.runtime.UnbufferedCharStream;\n" +
			"import org.antlr.v4.runtime.UnbufferedTokenStream;\n" +
			"import org.antlr.v4.runtime.misc.Tuple2;\n" +
			"import java.io.StringReader;\n" +
			"import java.util.ArrayList;\n" +
			"import java.util.List;\n" +
			"public class CustomRuntimeDriver {\n" +
			"    public static final class TaggedToken extends CommonToken {\n" +
			"        final String origin;\n" +
			"        TaggedToken(Tuple2<? extends TokenSource, CharStream> source, int type, int channel,\n" +
			"                    int start, int stop, String origin) {\n" +
			"            super(source, type, channel, start, stop);\n" +
			"            this.origin = origin;\n" +
			"        }\n" +
			"        TaggedToken(int type, String text, String origin) {\n" +
			"            super(type, text);\n" +
			"            this.origin = origin;\n" +
			"        }\n" +
			"    }\n" +
			"    public static final class TaggedTokenFactory implements TokenFactory {\n" +
			"        final String origin;\n" +
			"        TaggedTokenFactory(String origin) { this.origin = origin; }\n" +
			"        @Override\n" +
			"        public TaggedToken create(Tuple2<? extends TokenSource, CharStream> source, int type, String text,\n" +
			"                                  int channel, int start, int stop, int line, int charPositionInLine) {\n" +
			"            TaggedToken t = new TaggedToken(source, type, channel, start, stop, origin);\n" +
			"            t.setLine(line);\n" +
			"            t.setCharPositionInLine(charPositionInLine);\n" +
			"            if (text != null) { t.setText(text); }\n" +
			"            return t;\n" +
			"        }\n" +
			"        @Override\n" +
			"        public TaggedToken create(int type, String text) {\n" +
			"            return new TaggedToken(type, text, origin);\n" +
			"        }\n" +
			"    }\n" +
			"    public static String run(String input) {\n" +
			"        // 1) Custom TokenFactory installed on both lexer and parser\n" +
			"        TaggedTokenFactory factory = new TaggedTokenFactory(\"custom-src\");\n" +
			"        StreamItemsLexer lex1 = new StreamItemsLexer(CharStreams.fromString(input));\n" +
			"        lex1.setTokenFactory(factory);\n" +
			"        StreamItemsParser p1 = new StreamItemsParser(new CommonTokenStream(lex1));\n" +
			"        p1.setTokenFactory(factory);\n" +
			"        StreamItemsParser.StreamContext tree = p1.stream();\n" +
			"        if (p1.getNumberOfSyntaxErrors() != 0) {\n" +
			"            throw new AssertionError(\"Factory parse errors: \" + p1.getNumberOfSyntaxErrors());\n" +
			"        }\n" +
			"        List<String> tagged = new ArrayList<String>();\n" +
			"        for (StreamItemsParser.ItemContext item : tree.item()) {\n" +
			"            TaggedToken idTok = (TaggedToken) item.ID().getSymbol();\n" +
			"            TaggedToken valTok = (TaggedToken) item.INT().getSymbol();\n" +
			"            tagged.add(idTok.origin + \":\" + idTok.getText() + \"=\" + valTok.getText());\n" +
			"        }\n" +
			"        // 2) Constant-memory UnbufferedCharStream + UnbufferedTokenStream + buildParseTree=false\n" +
			"        UnbufferedCharStream unbufChars = new UnbufferedCharStream(new StringReader(input), 16);\n" +
			"        StreamItemsLexer lex2 = new StreamItemsLexer(unbufChars);\n" +
			"        lex2.setTokenFactory(new CommonTokenFactory(true));\n" +
			"        UnbufferedTokenStream unbufTokens = new UnbufferedTokenStream(lex2, 8);\n" +
			"        StreamItemsParser p2 = new StreamItemsParser(unbufTokens);\n" +
			"        p2.setBuildParseTree(false);\n" +
			"        final List<String> streamed = new ArrayList<String>();\n" +
			"        p2.addParseListener(new StreamItemsBaseListener() {\n" +
			"            @Override public void exitItem(StreamItemsParser.ItemContext ctx) {\n" +
			"                streamed.add(ctx.ID().getText() + \"=\" + ctx.INT().getText() + \"@\" + ctx.getStart().getLine());\n" +
			"            }\n" +
			"        });\n" +
			"        StreamItemsParser.StreamContext root2 = p2.stream();\n" +
			"        if (p2.getNumberOfSyntaxErrors() != 0) {\n" +
			"            throw new AssertionError(\"Unbuffered parse errors: \" + p2.getNumberOfSyntaxErrors());\n" +
			"        }\n" +
			"        if (!root2.item().isEmpty()) {\n" +
			"            throw new AssertionError(\"Expected zero retained item subtrees when buildParseTree=false\");\n" +
			"        }\n" +
			"        return tagged + \"|\" + streamed;\n" +
			"    }\n" +
			"}\n";

		File workDir = new File(tmpdir, "custom_runtime");
		writeUtf8(workDir, "StreamItems.g4", grammar);
		writeUtf8(workDir, "CustomRuntimeDriver.java", driver);
		runTool(workDir, "StreamItems.g4");
		compileAllStrict(workDir, CLASSPATH);

		String input = "item alpha = 1;\nitem beta = 22;\nitem gamma = 333;\n";
		assertEquals(
			"[custom-src:alpha=1, custom-src:beta=22, custom-src:gamma=333]|[alpha=1@1, beta=22@2, gamma=333@3]",
			runDriver(workDir, "CustomRuntimeDriver", input)
		);
	}
}
