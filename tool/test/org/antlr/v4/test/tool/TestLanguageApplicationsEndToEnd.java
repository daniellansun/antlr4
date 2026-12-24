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
 * Clean-room end-to-end integration tests exercising complete ANTLR 4 language
 * applications: labeled Visitor evaluation (monolithic and {@code -split-parser}
 * parity), tabular CSV and JSON-to-XML Listener pipelines backed by
 * {@link org.antlr.v4.runtime.tree.ParseTreeProperty}, case-insensitive graph
 * DSL parsing, two-pass lexical scope / call-graph validation, and
 * {@link org.antlr.v4.runtime.TokenStreamRewriter} source transformations over
 * hidden-channel comments.
 */
public class TestLanguageApplicationsEndToEnd extends BaseTest {

	@Test
	public void testLabeledCalculatorVisitorAndSplitParserParity() throws Exception {
		String grammar =
			"grammar MiniCalc;\n" +
			"script : stmt+ EOF ;\n" +
			"stmt   : ID '=' expr NL          # Assign\n" +
			"       | expr NL                 # Print\n" +
			"       | NL                      # Blank\n" +
			"       ;\n" +
			"expr   : '-' expr                # Neg\n" +
			"       | <assoc=right> expr '^' expr # Pow\n" +
			"       | expr op=('*'|'/') expr  # MulDiv\n" +
			"       | expr op=('+'|'-') expr  # AddSub\n" +
			"       | INT                     # Num\n" +
			"       | ID                      # Var\n" +
			"       | '(' expr ')'            # Parens\n" +
			"       ;\n" +
			"ID     : [a-zA-Z_][a-zA-Z0-9_]* ;\n" +
			"INT    : [0-9]+ ;\n" +
			"NL     : '\\r'? '\\n' ;\n" +
			"WS     : [ \\t]+ -> skip ;\n";

		String driverTemplate =
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.CommonTokenStream;\n" +
			"import java.util.HashMap;\n" +
			"import java.util.Map;\n" +
			"public class MiniCalcDriver {\n" +
			"    private static final class Evaluator extends MiniCalcBaseVisitor<Integer> {\n" +
			"        final Map<String, Integer> env = new HashMap<String, Integer>();\n" +
			"        final StringBuilder out = new StringBuilder();\n" +
			"        @Override public Integer visitAssign(CTX_HOLDER.AssignContext ctx) {\n" +
			"            int v = visit(ctx.expr());\n" +
			"            env.put(ctx.ID().getText(), v);\n" +
			"            return v;\n" +
			"        }\n" +
			"        @Override public Integer visitPrint(CTX_HOLDER.PrintContext ctx) {\n" +
			"            int v = visit(ctx.expr());\n" +
			"            out.append(v).append('\\n');\n" +
			"            return v;\n" +
			"        }\n" +
			"        @Override public Integer visitBlank(CTX_HOLDER.BlankContext ctx) {\n" +
			"            return 0;\n" +
			"        }\n" +
			"        @Override public Integer visitNeg(CTX_HOLDER.NegContext ctx) {\n" +
			"            return -visit(ctx.expr());\n" +
			"        }\n" +
			"        @Override public Integer visitPow(CTX_HOLDER.PowContext ctx) {\n" +
			"            int base = visit(ctx.expr(0));\n" +
			"            int exp = visit(ctx.expr(1));\n" +
			"            int acc = 1;\n" +
			"            for (int i = 0; i < exp; i++) { acc *= base; }\n" +
			"            return acc;\n" +
			"        }\n" +
			"        @Override public Integer visitMulDiv(CTX_HOLDER.MulDivContext ctx) {\n" +
			"            int l = visit(ctx.expr(0));\n" +
			"            int r = visit(ctx.expr(1));\n" +
			"            return \"*\".equals(ctx.op.getText()) ? l * r : l / r;\n" +
			"        }\n" +
			"        @Override public Integer visitAddSub(CTX_HOLDER.AddSubContext ctx) {\n" +
			"            int l = visit(ctx.expr(0));\n" +
			"            int r = visit(ctx.expr(1));\n" +
			"            return \"+\".equals(ctx.op.getText()) ? l + r : l - r;\n" +
			"        }\n" +
			"        @Override public Integer visitNum(CTX_HOLDER.NumContext ctx) {\n" +
			"            return Integer.parseInt(ctx.INT().getText());\n" +
			"        }\n" +
			"        @Override public Integer visitVar(CTX_HOLDER.VarContext ctx) {\n" +
			"            Integer v = env.get(ctx.ID().getText());\n" +
			"            return v != null ? v : 0;\n" +
			"        }\n" +
			"        @Override public Integer visitParens(CTX_HOLDER.ParensContext ctx) {\n" +
			"            return visit(ctx.expr());\n" +
			"        }\n" +
			"    }\n" +
			"    public static String run(String input) {\n" +
			"        MiniCalcLexer lexer = new MiniCalcLexer(CharStreams.fromString(input));\n" +
			"        CommonTokenStream tokens = new CommonTokenStream(lexer);\n" +
			"        MiniCalcParser parser = new MiniCalcParser(tokens);\n" +
			"        CTX_HOLDER.ScriptContext tree = parser.script();\n" +
			"        if (parser.getNumberOfSyntaxErrors() != 0) {\n" +
			"            throw new AssertionError(\"Syntax errors: \" + parser.getNumberOfSyntaxErrors());\n" +
			"        }\n" +
			"        Evaluator eval = new Evaluator();\n" +
			"        eval.visit(tree);\n" +
			"        return eval.out.toString();\n" +
			"    }\n" +
			"}\n";

		String input =
			"a = 2 ^ 3 ^ 2\n" +
			"\n" +
			"b = -a + (10 - 3) * 4\n" +
			"a\n" +
			"b\n" +
			"b / 2\n" +
			"missing + 7\n";
		String expected = "512\n-484\n-242\n7\n";

		File monoDir = new File(tmpdir, "calc_mono");
		writeUtf8(monoDir, "MiniCalc.g4", grammar);
		writeUtf8(monoDir, "MiniCalcDriver.java", driverTemplate.replace("CTX_HOLDER", "MiniCalcParser"));
		runTool(monoDir, "-visitor", "-no-listener", "MiniCalc.g4");
		compileAllStrict(monoDir, CLASSPATH);
		String monoResult = runDriver(monoDir, "MiniCalcDriver", input);
		assertEquals(expected, monoResult);

		File splitDir = new File(tmpdir, "calc_split");
		writeUtf8(splitDir, "MiniCalc.g4", grammar);
		writeUtf8(splitDir, "MiniCalcDriver.java", driverTemplate.replace("CTX_HOLDER", "MiniCalcParserContexts"));
		runTool(splitDir, "-split-parser", "-visitor", "-no-listener", "MiniCalc.g4");
		compileAllStrict(splitDir, CLASSPATH);
		String splitResult = runDriver(splitDir, "MiniCalcDriver", input);
		assertEquals(expected, splitResult);
	}

	@Test
	public void testTabularCsvLoaderListener() throws Exception {
		String grammar =
			"grammar TabularData;\n" +
			"sheet  : header row* EOF ;\n" +
			"header : row ;\n" +
			"row    : cell (',' cell)* '\\r'? '\\n' ;\n" +
			"cell   : BARE   # BareCell\n" +
			"       | QUOTED # QuotedCell\n" +
			"       |        # EmptyCell\n" +
			"       ;\n" +
			"BARE   : ~[,\\r\\n\"]+ ;\n" +
			"QUOTED : '\"' ('\"\"' | ~'\"')* '\"' ;\n";

		String driver =
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.CommonTokenStream;\n" +
			"import org.antlr.v4.runtime.tree.ParseTreeWalker;\n" +
			"import java.util.ArrayList;\n" +
			"import java.util.LinkedHashMap;\n" +
			"import java.util.List;\n" +
			"import java.util.Map;\n" +
			"public class CsvLoaderDriver {\n" +
			"    private static final class Loader extends TabularDataBaseListener {\n" +
			"        final List<Map<String, String>> records = new ArrayList<Map<String, String>>();\n" +
			"        List<String> headers;\n" +
			"        List<String> currentRow;\n" +
			"        @Override public void enterRow(TabularDataParser.RowContext ctx) {\n" +
			"            currentRow = new ArrayList<String>();\n" +
			"        }\n" +
			"        @Override public void exitBareCell(TabularDataParser.BareCellContext ctx) {\n" +
			"            currentRow.add(ctx.BARE().getText());\n" +
			"        }\n" +
			"        @Override public void exitQuotedCell(TabularDataParser.QuotedCellContext ctx) {\n" +
			"            String raw = ctx.QUOTED().getText();\n" +
			"            String inner = raw.substring(1, raw.length() - 1).replace(\"\\\"\\\"\", \"\\\"\");\n" +
			"            currentRow.add(inner);\n" +
			"        }\n" +
			"        @Override public void exitEmptyCell(TabularDataParser.EmptyCellContext ctx) {\n" +
			"            currentRow.add(\"\");\n" +
			"        }\n" +
			"        @Override public void exitHeader(TabularDataParser.HeaderContext ctx) {\n" +
			"            headers = new ArrayList<String>(currentRow);\n" +
			"        }\n" +
			"        @Override public void exitRow(TabularDataParser.RowContext ctx) {\n" +
			"            if (ctx.getParent() instanceof TabularDataParser.HeaderContext) {\n" +
			"                return;\n" +
			"            }\n" +
			"            Map<String, String> map = new LinkedHashMap<String, String>();\n" +
			"            for (int i = 0; i < headers.size() && i < currentRow.size(); i++) {\n" +
			"                map.put(headers.get(i), currentRow.get(i));\n" +
			"            }\n" +
			"            records.add(map);\n" +
			"        }\n" +
			"    }\n" +
			"    public static String run(String input) {\n" +
			"        TabularDataLexer lexer = new TabularDataLexer(CharStreams.fromString(input));\n" +
			"        CommonTokenStream tokens = new CommonTokenStream(lexer);\n" +
			"        TabularDataParser parser = new TabularDataParser(tokens);\n" +
			"        TabularDataParser.SheetContext tree = parser.sheet();\n" +
			"        if (parser.getNumberOfSyntaxErrors() != 0) {\n" +
			"            throw new AssertionError(\"Syntax errors: \" + parser.getNumberOfSyntaxErrors());\n" +
			"        }\n" +
			"        Loader loader = new Loader();\n" +
			"        ParseTreeWalker.DEFAULT.walk(loader, tree);\n" +
			"        return loader.records.toString();\n" +
			"    }\n" +
			"}\n";

		File workDir = new File(tmpdir, "csv_loader");
		writeUtf8(workDir, "TabularData.g4", grammar);
		writeUtf8(workDir, "CsvLoaderDriver.java", driver);
		runTool(workDir, "TabularData.g4");
		compileAllStrict(workDir, CLASSPATH);

		String csv =
			"Item,Note,Qty\r\n" +
			"Bolt,\"Grade \"\"A\"\", zinc\",12\r\n" +
			",\"Line1\nLine2\",\n" +
			"Nut,plain,0\n";
		String actual = runDriver(workDir, "CsvLoaderDriver", csv);
		assertEquals(
			"[{Item=Bolt, Note=Grade \"A\", zinc, Qty=12}, " +
			"{Item=, Note=Line1\nLine2, Qty=}, " +
			"{Item=Nut, Note=plain, Qty=0}]",
			actual
		);
	}

	@Test
	public void testJsonToXmlTranslationWithParseTreeProperty() throws Exception {
		String grammar =
			"grammar DocNode;\n" +
			"doc   : value EOF ;\n" +
			"obj   : '{' pair (',' pair)* '}' # NonEmptyObj\n" +
			"      | '{' '}'                  # EmptyObj\n" +
			"      ;\n" +
			"pair  : STR ':' value ;\n" +
			"arr   : '[' value (',' value)* ']' # NonEmptyArr\n" +
			"      | '[' ']'                    # EmptyArr\n" +
			"      ;\n" +
			"value : STR     # StrVal\n" +
			"      | NUM     # NumVal\n" +
			"      | obj     # ObjVal\n" +
			"      | arr     # ArrVal\n" +
			"      | 'true'  # LitVal\n" +
			"      | 'false' # LitVal\n" +
			"      | 'null'  # LitVal\n" +
			"      ;\n" +
			"STR   : '\"' (ESC | ~[\"\\\\])* '\"' ;\n" +
			"fragment ESC : '\\\\' ([\"\\\\/bfnrt] | 'u' HEX HEX HEX HEX) ;\n" +
			"fragment HEX : [0-9a-fA-F] ;\n" +
			"NUM   : '-'? INT ('.' [0-9]+)? ([eE] [+-]? [0-9]+)? ;\n" +
			"fragment INT : '0' | [1-9][0-9]* ;\n" +
			"WS    : [ \\t\\r\\n]+ -> skip ;\n";

		String driver =
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.CommonTokenStream;\n" +
			"import org.antlr.v4.runtime.tree.ParseTree;\n" +
			"import org.antlr.v4.runtime.tree.ParseTreeProperty;\n" +
			"import org.antlr.v4.runtime.tree.ParseTreeWalker;\n" +
			"public class JsonXmlDriver {\n" +
			"    private static final class Emitter extends DocNodeBaseListener {\n" +
			"        final ParseTreeProperty<String> xml = new ParseTreeProperty<String>();\n" +
			"        private static String unquote(String s) {\n" +
			"            return s.substring(1, s.length() - 1);\n" +
			"        }\n" +
			"        @Override public void exitStrVal(DocNodeParser.StrValContext ctx) {\n" +
			"            xml.put(ctx, unquote(ctx.STR().getText()));\n" +
			"        }\n" +
			"        @Override public void exitNumVal(DocNodeParser.NumValContext ctx) {\n" +
			"            xml.put(ctx, ctx.NUM().getText());\n" +
			"        }\n" +
			"        @Override public void exitLitVal(DocNodeParser.LitValContext ctx) {\n" +
			"            xml.put(ctx, ctx.getText());\n" +
			"        }\n" +
			"        @Override public void exitObjVal(DocNodeParser.ObjValContext ctx) {\n" +
			"            xml.put(ctx, xml.get(ctx.obj()));\n" +
			"        }\n" +
			"        @Override public void exitArrVal(DocNodeParser.ArrValContext ctx) {\n" +
			"            xml.put(ctx, xml.get(ctx.arr()));\n" +
			"        }\n" +
			"        @Override public void exitPair(DocNodeParser.PairContext ctx) {\n" +
			"            String tag = unquote(ctx.STR().getText());\n" +
			"            String body = xml.get(ctx.value());\n" +
			"            xml.put(ctx, \"<\" + tag + \">\" + body + \"</\" + tag + \">\");\n" +
			"        }\n" +
			"        @Override public void exitNonEmptyObj(DocNodeParser.NonEmptyObjContext ctx) {\n" +
			"            StringBuilder sb = new StringBuilder();\n" +
			"            for (DocNodeParser.PairContext p : ctx.pair()) {\n" +
			"                sb.append(xml.get(p));\n" +
			"            }\n" +
			"            xml.put(ctx, sb.toString());\n" +
			"        }\n" +
			"        @Override public void exitEmptyObj(DocNodeParser.EmptyObjContext ctx) {\n" +
			"            xml.put(ctx, \"\");\n" +
			"        }\n" +
			"        @Override public void exitNonEmptyArr(DocNodeParser.NonEmptyArrContext ctx) {\n" +
			"            StringBuilder sb = new StringBuilder();\n" +
			"            for (DocNodeParser.ValueContext v : ctx.value()) {\n" +
			"                sb.append(\"<item>\").append(xml.get(v)).append(\"</item>\");\n" +
			"            }\n" +
			"            xml.put(ctx, sb.toString());\n" +
			"        }\n" +
			"        @Override public void exitEmptyArr(DocNodeParser.EmptyArrContext ctx) {\n" +
			"            xml.put(ctx, \"\");\n" +
			"        }\n" +
			"        @Override public void exitDoc(DocNodeParser.DocContext ctx) {\n" +
			"            xml.put(ctx, \"<root>\" + xml.get(ctx.value()) + \"</root>\");\n" +
			"        }\n" +
			"    }\n" +
			"    public static String run(String input) {\n" +
			"        DocNodeLexer lexer = new DocNodeLexer(CharStreams.fromString(input));\n" +
			"        CommonTokenStream tokens = new CommonTokenStream(lexer);\n" +
			"        DocNodeParser parser = new DocNodeParser(tokens);\n" +
			"        ParseTree tree = parser.doc();\n" +
			"        if (parser.getNumberOfSyntaxErrors() != 0) {\n" +
			"            throw new AssertionError(\"Syntax errors: \" + parser.getNumberOfSyntaxErrors());\n" +
			"        }\n" +
			"        Emitter emitter = new Emitter();\n" +
			"        ParseTreeWalker.DEFAULT.walk(emitter, tree);\n" +
			"        String result = emitter.xml.removeFrom(tree);\n" +
			"        if (emitter.xml.get(tree) != null) {\n" +
			"            throw new AssertionError(\"Expected ParseTreeProperty.removeFrom to clear entry\");\n" +
			"        }\n" +
			"        return result;\n" +
			"    }\n" +
			"}\n";

		File workDir = new File(tmpdir, "json_xml");
		writeUtf8(workDir, "DocNode.g4", grammar);
		writeUtf8(workDir, "JsonXmlDriver.java", driver);
		runTool(workDir, "DocNode.g4");
		compileAllStrict(workDir, CLASSPATH);

		String json =
			"{\"service\":\"parser\",\"ratio\":0.05,\"delta\":-1.5e2," +
			"\"flags\":[true,false,null],\"meta\":{},\"empty\":[]}";
		String xml = runDriver(workDir, "JsonXmlDriver", json);
		assertEquals(
			"<root><service>parser</service><ratio>0.05</ratio><delta>-1.5e2</delta>" +
			"<flags><item>true</item><item>false</item><item>null</item></flags>" +
			"<meta></meta><empty></empty></root>",
			xml
		);
	}

	@Test
	public void testCaseInsensitiveGraphDslAndMultiPassSymbolValidator() throws Exception {
		// Part A: case-insensitive directed graph DSL
		String graphGrammar =
			"grammar EdgeGraph;\n" +
			"options { caseInsensitive = true; }\n" +
			"graph     : STRICT? (GRAPH | DIGRAPH) ID '{' stmtList '}' EOF ;\n" +
			"stmtList  : (stmt ';'?)* ;\n" +
			"stmt      : edgeStmt | nodeStmt | subgraph ;\n" +
			"edgeStmt  : ID ('->' ID)+ attrList? ;\n" +
			"nodeStmt  : ID attrList? ;\n" +
			"subgraph  : SUBGRAPH ID? '{' stmtList '}' ;\n" +
			"attrList  : '[' pair (',' pair)* ']' ;\n" +
			"pair      : ID '=' (ID | NUM) ;\n" +
			"STRICT    : 'strict' ;\n" +
			"DIGRAPH   : 'digraph' ;\n" +
			"GRAPH     : 'graph' ;\n" +
			"SUBGRAPH  : 'subgraph' ;\n" +
			"ID        : [a-z_][a-z0-9_]* ;\n" +
			"NUM       : [0-9]+ ;\n" +
			"WS        : [ \\t\\r\\n]+ -> skip ;\n";

		String graphDriver =
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.CommonTokenStream;\n" +
			"import org.antlr.v4.runtime.tree.ParseTreeWalker;\n" +
			"import java.util.ArrayList;\n" +
			"import java.util.List;\n" +
			"public class EdgeGraphDriver {\n" +
			"    public static String run(String input) {\n" +
			"        EdgeGraphLexer lexer = new EdgeGraphLexer(CharStreams.fromString(input));\n" +
			"        EdgeGraphParser parser = new EdgeGraphParser(new CommonTokenStream(lexer));\n" +
			"        EdgeGraphParser.GraphContext tree = parser.graph();\n" +
			"        if (parser.getNumberOfSyntaxErrors() != 0) {\n" +
			"            throw new AssertionError(\"Graph syntax errors: \" + parser.getNumberOfSyntaxErrors());\n" +
			"        }\n" +
			"        final List<String> edges = new ArrayList<String>();\n" +
			"        ParseTreeWalker.DEFAULT.walk(new EdgeGraphBaseListener() {\n" +
			"            @Override public void enterEdgeStmt(EdgeGraphParser.EdgeStmtContext ctx) {\n" +
			"                for (int i = 0; i + 1 < ctx.ID().size(); i++) {\n" +
			"                    edges.add(ctx.ID(i).getText() + \"->\" + ctx.ID(i + 1).getText());\n" +
			"                }\n" +
			"            }\n" +
			"        }, tree);\n" +
			"        return edges.toString();\n" +
			"    }\n" +
			"}\n";

		File graphDir = new File(tmpdir, "edge_graph");
		writeUtf8(graphDir, "EdgeGraph.g4", graphGrammar);
		writeUtf8(graphDir, "EdgeGraphDriver.java", graphDriver);
		runTool(graphDir, "EdgeGraph.g4");
		compileAllStrict(graphDir, CLASSPATH);
		assertEquals(
			"[entry->parse, parse->emit, emit->done]",
			runDriver(
				graphDir,
				"EdgeGraphDriver",
				"StRiCt DiGrApH pipeline { entry -> parse -> emit [weight=3]; SuBgRaPh tail { emit -> done; } }"
			)
		);

		// Part B: two-pass lexical scope validator & call-graph builder
		String langGrammar =
			"grammar TypedLang;\n" +
			"unit      : (varDecl | funcDecl)+ EOF ;\n" +
			"varDecl   : type ID ('=' expr)? ';' ;\n" +
			"funcDecl  : type ID '(' paramList? ')' block ;\n" +
			"paramList : param (',' param)* ;\n" +
			"param     : type ID ;\n" +
			"block     : '{' stat* '}' ;\n" +
			"stat      : block | varDecl | 'return' expr? ';' | ID '=' expr ';' | expr ';' ;\n" +
			"expr      : ID '(' argList? ')'       # CallExpr\n" +
			"          | expr '[' expr ']'         # IndexExpr\n" +
			"          | expr ('*'|'/') expr       # MulExpr\n" +
			"          | expr ('+'|'-') expr       # AddExpr\n" +
			"          | ID                        # VarRef\n" +
			"          | INT                       # IntLit\n" +
			"          | '(' expr ')'              # GroupExpr\n" +
			"          ;\n" +
			"argList   : expr (',' expr)* ;\n" +
			"type      : 'int' | 'void' ;\n" +
			"ID        : [a-zA-Z_][a-zA-Z0-9_]* ;\n" +
			"INT       : [0-9]+ ;\n" +
			"WS        : [ \\t\\r\\n]+ -> skip ;\n";

		String langDriver =
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.CommonTokenStream;\n" +
			"import org.antlr.v4.runtime.ParserRuleContext;\n" +
			"import org.antlr.v4.runtime.tree.ParseTreeProperty;\n" +
			"import org.antlr.v4.runtime.tree.ParseTreeWalker;\n" +
			"import java.util.ArrayList;\n" +
			"import java.util.LinkedHashMap;\n" +
			"import java.util.LinkedHashSet;\n" +
			"import java.util.List;\n" +
			"import java.util.Map;\n" +
			"import java.util.Set;\n" +
			"public class ScopeValidatorDriver {\n" +
			"    enum Kind { VAR, FUNC }\n" +
			"    static final class Sym {\n" +
			"        final String name;\n" +
			"        final Kind kind;\n" +
			"        Sym(String name, Kind kind) { this.name = name; this.kind = kind; }\n" +
			"    }\n" +
			"    static final class Scope {\n" +
			"        final Scope enclosing;\n" +
			"        final Map<String, Sym> members = new LinkedHashMap<String, Sym>();\n" +
			"        Scope(Scope enclosing) { this.enclosing = enclosing; }\n" +
			"        void define(Sym s) { members.put(s.name, s); }\n" +
			"        Sym resolve(String name) {\n" +
			"            Sym s = members.get(name);\n" +
			"            if (s != null) { return s; }\n" +
			"            return enclosing != null ? enclosing.resolve(name) : null;\n" +
			"        }\n" +
			"    }\n" +
			"    static final class DefPass extends TypedLangBaseListener {\n" +
			"        final ParseTreeProperty<Scope> scopes = new ParseTreeProperty<Scope>();\n" +
			"        final Map<String, Set<String>> callGraph = new LinkedHashMap<String, Set<String>>();\n" +
			"        Scope globals;\n" +
			"        Scope current;\n" +
			"        String activeFunc;\n" +
			"        @Override public void enterUnit(TypedLangParser.UnitContext ctx) {\n" +
			"            globals = new Scope(null);\n" +
			"            current = globals;\n" +
			"            scopes.put(ctx, globals);\n" +
			"        }\n" +
			"        @Override public void enterFuncDecl(TypedLangParser.FuncDeclContext ctx) {\n" +
			"            String name = ctx.ID().getText();\n" +
			"            current.define(new Sym(name, Kind.FUNC));\n" +
			"            activeFunc = name;\n" +
			"            callGraph.put(name, new LinkedHashSet<String>());\n" +
			"            current = new Scope(current);\n" +
			"            scopes.put(ctx, current);\n" +
			"        }\n" +
			"        @Override public void exitFuncDecl(TypedLangParser.FuncDeclContext ctx) {\n" +
			"            current = current.enclosing;\n" +
			"            activeFunc = null;\n" +
			"        }\n" +
			"        @Override public void enterBlock(TypedLangParser.BlockContext ctx) {\n" +
			"            current = new Scope(current);\n" +
			"            scopes.put(ctx, current);\n" +
			"        }\n" +
			"        @Override public void exitBlock(TypedLangParser.BlockContext ctx) {\n" +
			"            current = current.enclosing;\n" +
			"        }\n" +
			"        @Override public void exitParam(TypedLangParser.ParamContext ctx) {\n" +
			"            current.define(new Sym(ctx.ID().getText(), Kind.VAR));\n" +
			"        }\n" +
			"        @Override public void exitVarDecl(TypedLangParser.VarDeclContext ctx) {\n" +
			"            current.define(new Sym(ctx.ID().getText(), Kind.VAR));\n" +
			"        }\n" +
			"        @Override public void exitCallExpr(TypedLangParser.CallExprContext ctx) {\n" +
			"            if (activeFunc != null) {\n" +
			"                callGraph.get(activeFunc).add(ctx.ID().getText());\n" +
			"            }\n" +
			"        }\n" +
			"    }\n" +
			"    static final class CheckPass extends TypedLangBaseListener {\n" +
			"        final ParseTreeProperty<Scope> scopes;\n" +
			"        final List<String> diagnostics = new ArrayList<String>();\n" +
			"        Scope current;\n" +
			"        CheckPass(ParseTreeProperty<Scope> scopes) { this.scopes = scopes; }\n" +
			"        private void enterScoped(ParserRuleContext ctx) { current = scopes.get(ctx); }\n" +
			"        private void exitScoped() { current = current.enclosing; }\n" +
			"        @Override public void enterUnit(TypedLangParser.UnitContext ctx) { enterScoped(ctx); }\n" +
			"        @Override public void enterFuncDecl(TypedLangParser.FuncDeclContext ctx) { enterScoped(ctx); }\n" +
			"        @Override public void exitFuncDecl(TypedLangParser.FuncDeclContext ctx) { exitScoped(); }\n" +
			"        @Override public void enterBlock(TypedLangParser.BlockContext ctx) { enterScoped(ctx); }\n" +
			"        @Override public void exitBlock(TypedLangParser.BlockContext ctx) { exitScoped(); }\n" +
			"        @Override public void exitVarRef(TypedLangParser.VarRefContext ctx) {\n" +
			"            String name = ctx.ID().getText();\n" +
			"            Sym sym = current.resolve(name);\n" +
			"            if (sym == null) { diagnostics.add(\"undef-var:\" + name); }\n" +
			"            else if (sym.kind == Kind.FUNC) { diagnostics.add(\"func-as-var:\" + name); }\n" +
			"        }\n" +
			"        @Override public void exitCallExpr(TypedLangParser.CallExprContext ctx) {\n" +
			"            String name = ctx.ID().getText();\n" +
			"            Sym sym = current.resolve(name);\n" +
			"            if (sym == null) { diagnostics.add(\"undef-fn:\" + name); }\n" +
			"            else if (sym.kind == Kind.VAR) { diagnostics.add(\"var-as-fn:\" + name); }\n" +
			"        }\n" +
			"    }\n" +
			"    public static String run(String input) {\n" +
			"        TypedLangLexer lexer = new TypedLangLexer(CharStreams.fromString(input));\n" +
			"        TypedLangParser parser = new TypedLangParser(new CommonTokenStream(lexer));\n" +
			"        TypedLangParser.UnitContext tree = parser.unit();\n" +
			"        if (parser.getNumberOfSyntaxErrors() != 0) {\n" +
			"            throw new AssertionError(\"Syntax errors: \" + parser.getNumberOfSyntaxErrors());\n" +
			"        }\n" +
			"        DefPass def = new DefPass();\n" +
			"        ParseTreeWalker.DEFAULT.walk(def, tree);\n" +
			"        CheckPass check = new CheckPass(def.scopes);\n" +
			"        ParseTreeWalker.DEFAULT.walk(check, tree);\n" +
			"        return \"calls=\" + def.callGraph + \"|diags=\" + check.diagnostics;\n" +
			"    }\n" +
			"}\n";

		File langDir = new File(tmpdir, "scope_validator");
		writeUtf8(langDir, "TypedLang.g4", langGrammar);
		writeUtf8(langDir, "ScopeValidatorDriver.java", langDriver);
		runTool(langDir, "TypedLang.g4");
		compileAllStrict(langDir, CLASSPATH);

		String program =
			"int seed = 1;\n" +
			"int helper(int v) { return v + seed; }\n" +
			"void main() {\n" +
			"    int local = helper(seed);\n" +
			"    { int inner = local + ghost; }\n" +
			"    local(1);\n" +
			"    missingFn();\n" +
			"    local = helper + 2;\n" +
			"}\n";
		String actual = runDriver(langDir, "ScopeValidatorDriver", program);
		assertEquals(
			"calls={helper=[], main=[helper, local, missingFn]}|" +
			"diags=[undef-var:ghost, var-as-fn:local, undef-fn:missingFn, func-as-var:helper]",
			actual
		);
	}

	@Test
	public void testInterfaceExtractionAndCommentRewritingWithTokenStreamRewriter() throws Exception {
		String grammar =
			"grammar ClassDecl;\n" +
			"file       : classDef EOF ;\n" +
			"classDef   : 'class' ID '{' member* '}' ;\n" +
			"member     : fieldDecl | methodDecl ;\n" +
			"fieldDecl  : mod? type ID ';' ;\n" +
			"methodDecl : mod? type ID '(' paramList? ')' block ;\n" +
			"paramList  : param (',' param)* ;\n" +
			"param      : type ID ;\n" +
			"block      : '{' (~'}')* '}' ;\n" +
			"mod        : 'public' | 'private' ;\n" +
			"type       : 'void' | 'int' | 'String' ;\n" +
			"ID         : [a-zA-Z_][a-zA-Z0-9_]* ;\n" +
			"EQ         : '=' ;\n" +
			"LINE_CMT   : '//' ~[\\r\\n]* -> channel(HIDDEN) ;\n" +
			"WS         : [ \\t\\r\\n]+ -> channel(HIDDEN) ;\n";

		String driver =
			"import org.antlr.v4.runtime.CharStreams;\n" +
			"import org.antlr.v4.runtime.CommonTokenStream;\n" +
			"import org.antlr.v4.runtime.Token;\n" +
			"import org.antlr.v4.runtime.TokenStreamRewriter;\n" +
			"import org.antlr.v4.runtime.tree.ParseTreeWalker;\n" +
			"import java.util.List;\n" +
			"public class RewriteDriver {\n" +
			"    public static String run(String input) {\n" +
			"        ClassDeclLexer lexer = new ClassDeclLexer(CharStreams.fromString(input));\n" +
			"        final CommonTokenStream tokens = new CommonTokenStream(lexer);\n" +
			"        final ClassDeclParser parser = new ClassDeclParser(tokens);\n" +
			"        ClassDeclParser.FileContext tree = parser.file();\n" +
			"        if (parser.getNumberOfSyntaxErrors() != 0) {\n" +
			"            throw new AssertionError(\"Syntax errors: \" + parser.getNumberOfSyntaxErrors());\n" +
			"        }\n" +
			"        final StringBuilder iface = new StringBuilder();\n" +
			"        final TokenStreamRewriter rewriter = new TokenStreamRewriter(tokens);\n" +
			"        ParseTreeWalker.DEFAULT.walk(new ClassDeclBaseListener() {\n" +
			"            @Override public void enterClassDef(ClassDeclParser.ClassDefContext ctx) {\n" +
			"                iface.append(\"interface I\").append(ctx.ID().getText()).append(\" {\");\n" +
			"                Token lbrace = ctx.getChild(2).getPayload() instanceof Token\n" +
			"                    ? (Token) ctx.getChild(2).getPayload() : ctx.getStart();\n" +
			"                rewriter.insertAfter(lbrace, \"\\n    public static final long serialVersionUID = 1L;\");\n" +
			"            }\n" +
			"            @Override public void exitClassDef(ClassDeclParser.ClassDefContext ctx) {\n" +
			"                iface.append(\" }\");\n" +
			"            }\n" +
			"            @Override public void enterMethodDecl(ClassDeclParser.MethodDeclContext ctx) {\n" +
			"                if (ctx.mod() != null && \"public\".equals(ctx.mod().getText())) {\n" +
			"                    String params = ctx.paramList() != null ? tokens.getText(ctx.paramList()) : \"\";\n" +
			"                    iface.append(\" \").append(ctx.type().getText()).append(\" \")\n" +
			"                        .append(ctx.ID().getText()).append(\"(\").append(params).append(\");\");\n" +
			"                }\n" +
			"            }\n" +
			"            @Override public void exitFieldDecl(ClassDeclParser.FieldDeclContext ctx) {\n" +
			"                Token semi = ctx.getStop();\n" +
			"                List<Token> right = tokens.getHiddenTokensToRight(semi.getTokenIndex(), Token.HIDDEN_CHANNEL);\n" +
			"                if (right != null) {\n" +
			"                    for (Token hidden : right) {\n" +
			"                        if (hidden.getType() == ClassDeclLexer.LINE_CMT) {\n" +
			"                            rewriter.insertBefore(ctx.getStart(), hidden.getText() + \"\\n    \");\n" +
			"                            rewriter.delete(hidden);\n" +
			"                            break;\n" +
			"                        }\n" +
			"                    }\n" +
			"                }\n" +
			"            }\n" +
			"        }, tree);\n" +
			"        return iface.toString() + \"\\n---\\n\" + rewriter.getText();\n" +
			"    }\n" +
			"}\n";

		File workDir = new File(tmpdir, "rewriter");
		writeUtf8(workDir, "ClassDecl.g4", grammar);
		writeUtf8(workDir, "RewriteDriver.java", driver);
		runTool(workDir, "ClassDecl.g4");
		compileAllStrict(workDir, CLASSPATH);

		String src =
			"class Widget {\n" +
			"    int count; // active items\n" +
			"    public void reset(int n) { count = n; }\n" +
			"    private String secret() { return ok; }\n" +
			"}\n";
		String actual = runDriver(workDir, "RewriteDriver", src);
		String expected =
			"interface IWidget { void reset(int n); }\n" +
			"---\n" +
			"class Widget {\n" +
			"    public static final long serialVersionUID = 1L;\n" +
			"    // active items\n" +
			"    int count; \n" +
			"    public void reset(int n) { count = n; }\n" +
			"    private String secret() { return ok; }\n" +
			"}\n";
		assertEquals(expected, actual);
	}
}
