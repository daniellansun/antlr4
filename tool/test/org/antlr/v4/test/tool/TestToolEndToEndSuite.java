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
 * Consolidated clean-room end-to-end integration test suite covering full
 * ANTLR 4 language applications (Visitor + {@code -split-parser} parity, CSV,
 * JSON-to-XML, case-insensitive graph DSL, multi-pass scope validator,
 * {@link org.antlr.v4.runtime.TokenStreamRewriter}), embedded actions, semantic
 * predicates, multi-mode island grammars, custom channels, INDENT/DEDENT queues,
 * composite imports, error recovery, two-stage SLL-&gt;LL, diagnostics, custom
 * {@link org.antlr.v4.runtime.TokenFactory}, and unbuffered streaming.
 */
public class TestToolEndToEndSuite extends BaseTest {

	private File buildCase(String subDir, String[][] files, String[][] toolRuns) throws Exception {
		File dir = new File(tmpdir, subDir);
		for (String[] f : files) writeUtf8(dir, f[0], f[1]);
		for (String[] args : toolRuns) runTool(dir, args);
		compileAllStrict(dir, CLASSPATH);
		return dir;
	}

	@Test
	public void testLanguageApplicationsVisitorListenersScopeAndRewriter() throws Exception {
		// 1. Labeled calculator Visitor (monolithic + -split-parser parity)
		String calcG =
			"grammar MiniCalc;\nscript : stmt+ EOF ;\n" +
			"stmt : ID '=' expr NL # Assign | expr NL # Print | NL # Blank ;\n" +
			"expr : '-' expr # Neg | <assoc=right> expr '^' expr # Pow | expr op=('*'|'/') expr # MulDiv\n" +
			"     | expr op=('+'|'-') expr # AddSub | INT # Num | ID # Var | '(' expr ')' # Parens ;\n" +
			"ID : [a-zA-Z_][a-zA-Z0-9_]* ; INT : [0-9]+ ; NL : '\\r'? '\\n' ; WS : [ \\t]+ -> skip ;\n";
		String calcDrv =
			"import org.antlr.v4.runtime.*; import java.util.*;\n" +
			"public class MiniCalcDriver {\n" +
			"  static final class Eval extends MiniCalcBaseVisitor<Integer> {\n" +
			"    final Map<String,Integer> env = new HashMap<String,Integer>(); final StringBuilder out = new StringBuilder();\n" +
			"    @Override public Integer visitAssign(CH.AssignContext c){ int v=visit(c.expr()); env.put(c.ID().getText(),v); return v; }\n" +
			"    @Override public Integer visitPrint(CH.PrintContext c){ int v=visit(c.expr()); out.append(v).append('\\n'); return v; }\n" +
			"    @Override public Integer visitBlank(CH.BlankContext c){ return 0; }\n" +
			"    @Override public Integer visitNeg(CH.NegContext c){ return -visit(c.expr()); }\n" +
			"    @Override public Integer visitPow(CH.PowContext c){ int b=visit(c.expr(0)),e=visit(c.expr(1)),a=1; for(int i=0;i<e;i++)a*=b; return a; }\n" +
			"    @Override public Integer visitMulDiv(CH.MulDivContext c){ int l=visit(c.expr(0)),r=visit(c.expr(1)); return \"*\".equals(c.op.getText())?l*r:l/r; }\n" +
			"    @Override public Integer visitAddSub(CH.AddSubContext c){ int l=visit(c.expr(0)),r=visit(c.expr(1)); return \"+\".equals(c.op.getText())?l+r:l-r; }\n" +
			"    @Override public Integer visitNum(CH.NumContext c){ return Integer.parseInt(c.INT().getText()); }\n" +
			"    @Override public Integer visitVar(CH.VarContext c){ Integer v=env.get(c.ID().getText()); return v!=null?v:0; }\n" +
			"    @Override public Integer visitParens(CH.ParensContext c){ return visit(c.expr()); }\n" +
			"  }\n" +
			"  public static String run(String in){\n" +
			"    MiniCalcParser p = new MiniCalcParser(new CommonTokenStream(new MiniCalcLexer(CharStreams.fromString(in))));\n" +
			"    CH.ScriptContext t = p.script(); if(p.getNumberOfSyntaxErrors()!=0) throw new AssertionError();\n" +
			"    Eval e = new Eval(); e.visit(t); return e.out.toString();\n" +
			"  }\n}\n";
		String calcIn = "a = 2 ^ 3 ^ 2\n\nb = -a + (10 - 3) * 4\na\nb\nb / 2\nmissing + 7\n";
		File mono = buildCase("calc_mono", new String[][] { { "MiniCalc.g4", calcG }, { "MiniCalcDriver.java", calcDrv.replace("CH", "MiniCalcParser") } },
			new String[][] { { "-visitor", "-no-listener", "MiniCalc.g4" } });
		assertEquals("512\n-484\n-242\n7\n", runDriver(mono, "MiniCalcDriver", calcIn));
		File split = buildCase("calc_split", new String[][] { { "MiniCalc.g4", calcG }, { "MiniCalcDriver.java", calcDrv.replace("CH", "MiniCalcParserContexts") } },
			new String[][] { { "-split-parser", "-visitor", "-no-listener", "MiniCalc.g4" } });
		assertEquals("512\n-484\n-242\n7\n", runDriver(split, "MiniCalcDriver", calcIn));

		// 2. Tabular CSV Listener
		String csvG = "grammar TabularData; sheet : header row* EOF ; header : row ; row : cell (',' cell)* '\\r'? '\\n' ;\n" +
			"cell : BARE # BareCell | QUOTED # QuotedCell | # EmptyCell ; BARE : ~[,\\r\\n\"]+ ; QUOTED : '\"' ('\"\"' | ~'\"')* '\"' ;\n";
		String csvDrv = "import org.antlr.v4.runtime.*; import org.antlr.v4.runtime.tree.*; import java.util.*;\n" +
			"public class CsvDriver {\n" +
			"  static final class L extends TabularDataBaseListener {\n" +
			"    final List<Map<String,String>> recs = new ArrayList<Map<String,String>>(); List<String> hdrs, row;\n" +
			"    @Override public void enterRow(TabularDataParser.RowContext c){ row = new ArrayList<String>(); }\n" +
			"    @Override public void exitBareCell(TabularDataParser.BareCellContext c){ row.add(c.BARE().getText()); }\n" +
			"    @Override public void exitQuotedCell(TabularDataParser.QuotedCellContext c){ String s=c.QUOTED().getText(); " +
				"row.add(s.substring(1,s.length()-1).replace(\"\\\"\\\"\",\"\\\"\")); }\n" +
			"    @Override public void exitEmptyCell(TabularDataParser.EmptyCellContext c){ row.add(\"\"); }\n" +
			"    @Override public void exitHeader(TabularDataParser.HeaderContext c){ hdrs = new ArrayList<String>(row); }\n" +
			"    @Override public void exitRow(TabularDataParser.RowContext c){ if(c.getParent() instanceof TabularDataParser.HeaderContext) " +
				"return; Map<String,String> m=new LinkedHashMap<String,String>(); for(int i=0;i<hdrs.size()&&i<row.size();i++) " +
				"m.put(hdrs.get(i),row.get(i)); recs.add(m); }\n" +
			"  }\n" +
			"  public static String run(String in){ TabularDataParser p=new TabularDataParser(new CommonTokenStream(new " +
				"TabularDataLexer(CharStreams.fromString(in)))); TabularDataParser.SheetContext t=p.sheet(); " +
				"if(p.getNumberOfSyntaxErrors()!=0) throw new AssertionError(); L l=new L(); ParseTreeWalker.DEFAULT.walk(l,t); return " +
				"l.recs.toString(); }\n}\n";
		File csvDir = buildCase("csv", new String[][] { { "TabularData.g4", csvG }, { "CsvDriver.java", csvDrv } }, new String[][] { { "TabularData.g4" } });
		assertEquals("[{Item=Bolt, Note=Grade \"A\", zinc, Qty=12}, {Item=, Note=Line1\nLine2, Qty=}, {Item=Nut, Note=plain, Qty=0}]",
			runDriver(csvDir, "CsvDriver", "Item,Note,Qty\r\nBolt,\"Grade \"\"A\"\", zinc\",12\r\n,\"Line1\nLine2\",\nNut,plain,0\n"));

		// 3. JSON-to-XML with ParseTreeProperty
		String jsonG = "grammar DocNode; doc : value EOF ; obj : '{' pair (',' pair)* '}' # NonEmptyObj | '{' '}' # EmptyObj ; pair : STR ':' value ;\n" +
			"arr : '[' value (',' value)* ']' # NonEmptyArr | '[' ']' # EmptyArr ;\n" +
			"value : STR # StrVal | NUM # NumVal | obj # ObjVal | arr # ArrVal | 'true' # LitVal | 'false' # LitVal | 'null' # LitVal ;\n" +
			"STR : '\"' (ESC | ~[\"\\\\])* '\"' ; fragment ESC : '\\\\' ([\"\\\\/bfnrt] | 'u' HEX HEX HEX HEX) ; fragment HEX : [0-9a-fA-F] ;\n" +
			"NUM : '-'? INT ('.' [0-9]+)? ([eE] [+-]? [0-9]+)? ; fragment INT : '0' | [1-9][0-9]* ; WS : [ \\t\\r\\n]+ -> skip ;\n";
		String jsonDrv = "import org.antlr.v4.runtime.*; import org.antlr.v4.runtime.tree.*;\n" +
			"public class JsonXmlDriver {\n" +
			"  static final class E extends DocNodeBaseListener {\n" +
			"    final ParseTreeProperty<String> x = new ParseTreeProperty<String>();\n" +
			"    static String u(String s){ return s.substring(1,s.length()-1); }\n" +
			"    @Override public void exitStrVal(DocNodeParser.StrValContext c){ x.put(c,u(c.STR().getText())); }\n" +
			"    @Override public void exitNumVal(DocNodeParser.NumValContext c){ x.put(c,c.NUM().getText()); }\n" +
			"    @Override public void exitLitVal(DocNodeParser.LitValContext c){ x.put(c,c.getText()); }\n" +
			"    @Override public void exitObjVal(DocNodeParser.ObjValContext c){ x.put(c,x.get(c.obj())); }\n" +
			"    @Override public void exitArrVal(DocNodeParser.ArrValContext c){ x.put(c,x.get(c.arr())); }\n" +
			"    @Override public void exitPair(DocNodeParser.PairContext c){ String k=u(c.STR().getText()); x.put(c," +
				"\"<\"+k+\">\"+x.get(c.value())+\"</\"+k+\">\"); }\n" +
			"    @Override public void exitNonEmptyObj(DocNodeParser.NonEmptyObjContext c){ StringBuilder b=new StringBuilder(); " +
				"for(DocNodeParser.PairContext p:c.pair()) b.append(x.get(p)); x.put(c,b.toString()); }\n" +
			"    @Override public void exitEmptyObj(DocNodeParser.EmptyObjContext c){ x.put(c,\"\"); }\n" +
			"    @Override public void exitNonEmptyArr(DocNodeParser.NonEmptyArrContext c){ StringBuilder b=new StringBuilder(); " +
				"for(DocNodeParser.ValueContext v:c.value()) b.append(\"<item>\").append(x.get(v)).append(\"</item>\"); x.put(c,b.toString()); " +
				"}\n" +
			"    @Override public void exitEmptyArr(DocNodeParser.EmptyArrContext c){ x.put(c,\"\"); }\n" +
			"    @Override public void exitDoc(DocNodeParser.DocContext c){ x.put(c,\"<root>\"+x.get(c.value())+\"</root>\"); }\n" +
			"  }\n" +
			"  public static String run(String in){ DocNodeParser p=new DocNodeParser(new CommonTokenStream(new " +
				"DocNodeLexer(CharStreams.fromString(in)))); ParseTree t=p.doc(); if(p.getNumberOfSyntaxErrors()!=0) throw new " +
				"AssertionError(); E e=new E(); ParseTreeWalker.DEFAULT.walk(e,t); String r=e.x.removeFrom(t); if(e.x.get(t)!=null) throw new " +
				"AssertionError(); return r; }\n}\n";
		File jsonDir = buildCase("json", new String[][] { { "DocNode.g4", jsonG }, { "JsonXmlDriver.java", jsonDrv } }, new String[][] { { "DocNode.g4" } });
		assertEquals("<root><service>parser</service><ratio>0.05</ratio><delta>-1.5e2</delta><flags><item>true</item><item>false</item><item>nu" +
			"ll</item></flags><meta></meta><empty></empty></root>",
			runDriver(jsonDir, "JsonXmlDriver", "{\"service\":\"parser\",\"ratio\":0.05,\"delta\":-1.5e2,\"flags\":[true,false,null],\"meta\":{},\"empty\":[]}"));

		// 4. Case-insensitive graph DSL + Two-pass scope validator + TokenStreamRewriter
		String graphG = "grammar EdgeGraph; options { caseInsensitive = true; } graph : STRICT? (GRAPH | DIGRAPH) ID '{' stmtList '}' EOF ; " +
			"stmtList : (stmt ';'?)* ;\n" +
			"stmt : edgeStmt | nodeStmt | subgraph ; edgeStmt : ID ('->' ID)+ attrList? ; nodeStmt : ID attrList? ; subgraph : SUBGRAPH ID? '{' stmtList '}' ;\n" +
			"attrList : '[' pair (',' pair)* ']' ; pair : ID '=' (ID | NUM) ; STRICT : 'strict' ; DIGRAPH : 'digraph' ; GRAPH : 'graph' ; " +
				"SUBGRAPH : 'subgraph' ; ID : [a-z_][a-z0-9_]* ; NUM : [0-9]+ ; WS : [ \\t\\r\\n]+ -> skip ;\n";
		String graphDrv = "import org.antlr.v4.runtime.*; import org.antlr.v4.runtime.tree.*; import java.util.*;\n" +
			"public class EdgeGraphDriver { public static String run(String in){ EdgeGraphParser p=new EdgeGraphParser(new " +
				"CommonTokenStream(new EdgeGraphLexer(CharStreams.fromString(in)))); EdgeGraphParser.GraphContext t=p.graph(); " +
				"if(p.getNumberOfSyntaxErrors()!=0) throw new AssertionError(); final List<String> e=new ArrayList<String>(); " +
				"ParseTreeWalker.DEFAULT.walk(new EdgeGraphBaseListener(){ @Override public void enterEdgeStmt(EdgeGraphParser.EdgeStmtContext " +
				"c){ for(int i=0;i+1<c.ID().size();i++) e.add(c.ID(i).getText()+\"->\"+c.ID(i+1).getText()); } },t); return e.toString(); } }\n";
		File graphDir = buildCase("graph", new String[][] { { "EdgeGraph.g4", graphG }, { "EdgeGraphDriver.java", graphDrv } },
			new String[][] { { "EdgeGraph.g4" } });
		assertEquals("[entry->parse, parse->emit, emit->done]",
			runDriver(graphDir, "EdgeGraphDriver", "StRiCt DiGrApH pipeline { entry -> parse -> emit [weight=3]; SuBgRaPh tail { emit -> done; } }"));

		String langG = "grammar TypedLang; unit : (varDecl | funcDecl)+ EOF ; varDecl : type ID ('=' expr)? ';' ; funcDecl : type ID '(' paramList? ')' block ;\n" +
			"paramList : param (',' param)* ; param : type ID ; block : '{' stat* '}' ; stat : block | varDecl | 'return' expr? ';' | ID '=' expr ';' | expr ';' ;\n" +
			"expr : ID '(' argList? ')' # CallExpr | expr '[' expr ']' # IndexExpr | expr ('*'|'/') expr # MulExpr | expr ('+'|'-') expr # " +
				"AddExpr | ID # VarRef | INT # IntLit | '(' expr ')' # GroupExpr ;\n" +
			"argList : expr (',' expr)* ; type : 'int' | 'void' ; ID : [a-zA-Z_][a-zA-Z0-9_]* ; INT : [0-9]+ ; WS : [ \\t\\r\\n]+ -> skip ;\n";
		String langDrv = "import org.antlr.v4.runtime.*; import org.antlr.v4.runtime.tree.*; import java.util.*;\n" +
			"public class ScopeDriver {\n" +
			"  enum K { V, F } static final class Sym { final String n; final K k; Sym(String n,K k){this.n=n;this.k=k;} }\n" +
			"  static final class Sc { final Sc e; final Map<String,Sym> m=new LinkedHashMap<String,Sym>(); Sc(Sc e){this.e=e;} void def(Sym " +
				"s){m.put(s.n,s);} Sym res(String n){ Sym s=m.get(n); return s!=null?s:(e!=null?e.res(n):null); } }\n" +
			"  static final class Def extends TypedLangBaseListener {\n" +
			"    final ParseTreeProperty<Sc> sc=new ParseTreeProperty<Sc>(); final Map<String,Set<String>> cg=new LinkedHashMap<String," +
				"Set<String>>(); Sc cur; String fn;\n" +
			"    @Override public void enterUnit(TypedLangParser.UnitContext c){ cur=new Sc(null); sc.put(c,cur); }\n" +
			"    @Override public void enterFuncDecl(TypedLangParser.FuncDeclContext c){ String n=c.ID().getText(); cur.def(new Sym(n,K.F)); " +
				"fn=n; cg.put(n,new LinkedHashSet<String>()); cur=new Sc(cur); sc.put(c,cur); }\n" +
			"    @Override public void exitFuncDecl(TypedLangParser.FuncDeclContext c){ cur=cur.e; fn=null; }\n" +
			"    @Override public void enterBlock(TypedLangParser.BlockContext c){ cur=new Sc(cur); sc.put(c,cur); }\n" +
			"    @Override public void exitBlock(TypedLangParser.BlockContext c){ cur=cur.e; }\n" +
			"    @Override public void exitParam(TypedLangParser.ParamContext c){ cur.def(new Sym(c.ID().getText(),K.V)); }\n" +
			"    @Override public void exitVarDecl(TypedLangParser.VarDeclContext c){ cur.def(new Sym(c.ID().getText(),K.V)); }\n" +
			"    @Override public void exitCallExpr(TypedLangParser.CallExprContext c){ if(fn!=null) cg.get(fn).add(c.ID().getText()); }\n" +
			"  }\n" +
			"  static final class Chk extends TypedLangBaseListener {\n" +
			"    final ParseTreeProperty<Sc> sc; final List<String> d=new ArrayList<String>(); Sc cur; Chk(ParseTreeProperty<Sc> s){sc=s;}\n" +
			"    @Override public void enterUnit(TypedLangParser.UnitContext c){ cur=sc.get(c); }\n" +
			"    @Override public void enterFuncDecl(TypedLangParser.FuncDeclContext c){ cur=sc.get(c); }\n" +
			"    @Override public void exitFuncDecl(TypedLangParser.FuncDeclContext c){ cur=cur.e; }\n" +
			"    @Override public void enterBlock(TypedLangParser.BlockContext c){ cur=sc.get(c); }\n" +
			"    @Override public void exitBlock(TypedLangParser.BlockContext c){ cur=cur.e; }\n" +
			"    @Override public void exitVarRef(TypedLangParser.VarRefContext c){ String n=c.ID().getText(); Sym s=cur.res(n); if(s==null) " +
				"d.add(\"undef-var:\"+n); else if(s.k==K.F) d.add(\"func-as-var:\"+n); }\n" +
			"    @Override public void exitCallExpr(TypedLangParser.CallExprContext c){ String n=c.ID().getText(); Sym s=cur.res(n); " +
				"if(s==null) d.add(\"undef-fn:\"+n); else if(s.k==K.V) d.add(\"var-as-fn:\"+n); }\n" +
			"  }\n" +
			"  public static String run(String in){ TypedLangParser p=new TypedLangParser(new CommonTokenStream(new " +
				"TypedLangLexer(CharStreams.fromString(in)))); TypedLangParser.UnitContext t=p.unit(); if(p.getNumberOfSyntaxErrors()!=0) " +
				"throw new AssertionError(); Def df=new Def(); ParseTreeWalker.DEFAULT.walk(df,t); Chk ch=new Chk(df.sc); " +
				"ParseTreeWalker.DEFAULT.walk(ch,t); return \"calls=\"+df.cg+\"|diags=\"+ch.d; }\n}\n";
		File langDir = buildCase("scope", new String[][] { { "TypedLang.g4", langG }, { "ScopeDriver.java", langDrv } }, new String[][] { { "TypedLang.g4" } });
		assertEquals("calls={helper=[], main=[helper, local, missingFn]}|diags=[undef-var:ghost, var-as-fn:local, undef-fn:missingFn, func-as-var:helper]",
			runDriver(langDir, "ScopeDriver",
				"int seed = 1;\nint helper(int v) { return v + seed; }\nvoid main() { int local = helper(seed); { int inner = local + ghost; } " +
					"local(1); missingFn(); local = helper + 2; }\n"));

		String rwG = "grammar ClassDecl; file : classDef EOF ; classDef : 'class' ID '{' member* '}' ; member : fieldDecl | methodDecl ;\n" +
			"fieldDecl : mod? type ID ';' ; methodDecl : mod? type ID '(' paramList? ')' block ; paramList : param (',' param)* ; param : type ID ;\n" +
			"block : '{' (~'}')* '}' ; mod : 'public' | 'private' ; type : 'void' | 'int' | 'String' ; ID : [a-zA-Z_][a-zA-Z0-9_]* ; EQ : '=' ;\n" +
			"LINE_CMT : '//' ~[\\r\\n]* -> channel(HIDDEN) ; WS : [ \\t\\r\\n]+ -> channel(HIDDEN) ;\n";
		String rwDrv = "import org.antlr.v4.runtime.*; import org.antlr.v4.runtime.tree.*; import java.util.*;\n" +
			"public class RewriteDriver { public static String run(String in){\n" +
			"  final CommonTokenStream ts=new CommonTokenStream(new ClassDeclLexer(CharStreams.fromString(in))); final ClassDeclParser p=new ClassDeclParser(ts);\n" +
			"  ClassDeclParser.FileContext t=p.file(); if(p.getNumberOfSyntaxErrors()!=0) throw new AssertionError();\n" +
			"  final StringBuilder iface=new StringBuilder(); final TokenStreamRewriter rw=new TokenStreamRewriter(ts);\n" +
			"  ParseTreeWalker.DEFAULT.walk(new ClassDeclBaseListener(){\n" +
			"    @Override public void enterClassDef(ClassDeclParser.ClassDefContext c){ iface.append(\"interface " +
				"I\").append(c.ID().getText()).append(\" {\"); Token lb=c.getChild(2).getPayload() instanceof " +
				"Token?(Token)c.getChild(2).getPayload():c.getStart(); rw.insertAfter(lb,\"\\n    public static final long serialVersionUID = " +
				"1L;\"); }\n" +
			"    @Override public void exitClassDef(ClassDeclParser.ClassDefContext c){ iface.append(\" }\"); }\n" +
			"    @Override public void enterMethodDecl(ClassDeclParser.MethodDeclContext c){ if(c.mod()!=null&&\"public\".equals(c.mod().getTex" +
				"t())) iface.append(\" \").append(c.type().getText()).append(\" \").append(c.ID().getText()).append(\"(\").append(c.paramList()" +
				"!=null?ts.getText(c.paramList()):\"\").append(\");\"); }\n" +
			"    @Override public void exitFieldDecl(ClassDeclParser.FieldDeclContext c){ List<Token> " +
				"r=ts.getHiddenTokensToRight(c.getStop().getTokenIndex(),Token.HIDDEN_CHANNEL); if(r!=null) for(Token h:r) " +
				"if(h.getType()==ClassDeclLexer.LINE_CMT){ rw.insertBefore(c.getStart(),h.getText()+\"\\n    \"); rw.delete(h); break; } }\n" +
			"  },t); return iface+\"\\n---\\n\"+rw.getText();\n} }\n";
		File rwDir = buildCase("rw", new String[][] { { "ClassDecl.g4", rwG }, { "RewriteDriver.java", rwDrv } }, new String[][] { { "ClassDecl.g4" } });
		assertEquals("interface IWidget { void reset(int n); }\n---\nclass Widget {\n    public static final long serialVersionUID = 1L;\n    " +
			"// active items\n    int count; \n    public void reset(int n) { count = n; }\n    private String secret() { return ok; }\n}\n",
			runDriver(rwDir, "RewriteDriver",
				"class Widget {\n    int count; // active items\n    public void reset(int n) { count = n; }\n    private String secret() { return ok; }\n}\n"));
	}

	@Test
	public void testActionsPredicatesModesChannelsIndentAndCompositeImport() throws Exception {
		// 1. RowFilter (ctor arg, locals, buildParseTree=false), FramedSeq (rule param + sempred), InlineCalc (returns)
		File rowDir = buildCase("row_filter", new String[][] {
			{ "RowFilter.g4",
				"grammar RowFilter; @parser::members { private int col; public final java.util.List<String> picked = new " +
					"java.util.ArrayList<String>(); public RowFilterParser(TokenStream i, int c){ this(i); this.col=c; } } table : row+ EOF ; " +
					"row locals [int c = 0] : ( CELL { $c++; if ($c == col) picked.add($CELL.text); } )+ '\\r'? '\\n' ; TAB : '\\t' -> skip ; " +
					"CELL : ~[\\t\\r\\n]+ ;" },
			{ "RowFilterDriver.java",
				"import org.antlr.v4.runtime.*; public class RowFilterDriver { public static String run(String in){ RowFilterParser p=new " +
					"RowFilterParser(new CommonTokenStream(new RowFilterLexer(CharStreams.fromString(in))),2); p.setBuildParseTree(false); " +
					"p.table(); if(p.getNumberOfSyntaxErrors()!=0) throw new AssertionError(); return p.picked.toString(); } }" }
		}, new String[][] { { "-no-listener", "RowFilter.g4" } });
		assertEquals("[Tokyo, Zurich, Ottawa]", runDriver(rowDir, "RowFilterDriver", "JP\tTokyo\t100\nCH\tZurich\t200\nCA\tOttawa\t300\n"));

		File frDir = buildCase("framed", new String[][] {
			{ "FramedSeq.g4",
				"grammar FramedSeq; frames : group+ EOF ; group : INT seq[$INT.int] ; seq[int n] locals [int i = 1] : ( {$i <= $n}? INT { $i++;" +
					" } )* ; INT : [0-9]+ ; WS : [ \\t\\r\\n]+ -> skip ;" },
			{ "FramedDriver.java",
				"import org.antlr.v4.runtime.*; public class FramedDriver { public static String run(String in){ FramedSeqParser p=new " +
					"FramedSeqParser(new CommonTokenStream(new FramedSeqLexer(CharStreams.fromString(in)))); FramedSeqParser.FramesContext " +
					"t=p.frames(); if(p.getNumberOfSyntaxErrors()!=0) throw new AssertionError(); return t.toStringTree(p); } }" }
		}, new String[][] { { "FramedSeq.g4" } });
		assertEquals("(frames (group 2 (seq 10 20)) (group 0 seq) (group 3 (seq 30 40 50)) <EOF>)", runDriver(frDir, "FramedDriver", "2 10 20 0 3 30 40 50"));

		File icDir = buildCase("inline_calc", new String[][] {
			{ "InlineCalc.g4",
				"grammar InlineCalc; eval returns [int v] : expr EOF { $v = $expr.v; } ; expr returns [int v] : a=expr '*' b=expr { $v = $a.v " +
					"* $b.v; } | a=expr '+' b=expr { $v = $a.v + $b.v; } | INT { $v = $INT.int; } | '(' inner=expr ')' { $v = $inner.v; } ; " +
					"INT : [0-9]+ ; WS : [ \\t\\r\\n]+ -> skip ;" },
			{ "InlineDriver.java",
				"import org.antlr.v4.runtime.*; public class InlineDriver { public static String run(String in){ InlineCalcParser p=new " +
					"InlineCalcParser(new CommonTokenStream(new InlineCalcLexer(CharStreams.fromString(in)))); int v=p.eval().v; " +
					"if(p.getNumberOfSyntaxErrors()!=0) throw new AssertionError(); return String.valueOf(v); } }" }
		}, new String[][] { { "-no-listener", "InlineCalc.g4" } });
		assertEquals("41", runDriver(icDir, "InlineDriver", "5 + (4 + 2) * 6"));

		// 2. Dialect switch + contextual keywords + lexer sempred
		File diaDir = buildCase("dialect", new String[][] {
			{ "DialectLang.g4",
				"grammar DialectLang; @parser::members { public boolean strictYield = false; } prog : stmt+ EOF ; stmt : 'yield' ident ';' | " +
					"ident '=' INT ';' | 'from' ident 'select' ident ';' ; ident : ID | {!strictYield}? 'yield' | 'from' | 'select' ; ID : " +
					"[a-zA-Z_][a-zA-Z0-9_]* ; INT : [0-9]+ ; WS : [ \\t\\r\\n]+ -> skip ;" },
			{ "DialectDriver.java",
				"import org.antlr.v4.runtime.*; public class DialectDriver { public static String run(String s){ int i=s.indexOf('|'); " +
					"DialectLangParser p=new DialectLangParser(new CommonTokenStream(new DialectLangLexer(CharStreams.fromString(s.substring(i+" +
					"1))))); p.removeErrorListeners(); p.strictYield=Boolean.parseBoolean(s.substring(0,i)); DialectLangParser.ProgContext " +
					"t=p.prog(); return \"errors=\"+p.getNumberOfSyntaxErrors()+\"|\"+t.toStringTree(p); } }" }
		}, new String[][] { { "DialectLang.g4" } });
		assertEquals("errors=0|(prog (stmt (ident yield) = 5 ;) (stmt yield (ident yield) ;) (stmt from (ident select) select (ident from) ;) <EOF>)",
			runDriver(diaDir, "DialectDriver", "false|yield = 5; yield yield; from select select from;"));
		assertEquals("errors=0|(prog (stmt yield (ident from) ;) (stmt from (ident select) select (ident from) ;) <EOF>)",
			runDriver(diaDir, "DialectDriver", "true|yield from; from select select from;"));
		String rej = runDriver(diaDir, "DialectDriver", "true|yield = 5;");
		assertTrue(rej.startsWith("errors=1|") || rej.startsWith("errors=2|"));

		File lpDir = buildCase("lex_pred", new String[][] {
			{ "PredLex.g4",
				"lexer grammar PredLex; @members { public boolean allow = false; } AT_ID : {allow}? '@' [a-z]+ ; AT : '@' ; ID : [a-z]+ ; WS : " +
					"[ \\t\\r\\n]+ -> skip ;" },
			{ "LexPredDriver.java",
				"import org.antlr.v4.runtime.*; import java.util.*; public class LexPredDriver { public static String run(String s){ int " +
					"i=s.indexOf('|'); PredLex l=new PredLex(CharStreams.fromString(s.substring(i+1))); " +
					"l.allow=Boolean.parseBoolean(s.substring(0,i)); List<String> o=new ArrayList<String>(); for(Token t=l.nextToken();" +
					"t.getType()!=Token.EOF;t=l.nextToken()) o.add(l.getVocabulary().getSymbolicName(t.getType())+\":\"+t.getText()); return " +
					"o.toString(); } }" }
		}, new String[][] { { "PredLex.g4" } });
		assertEquals("[AT:@, ID:tag]", runDriver(lpDir, "LexPredDriver", "false|@tag"));
		assertEquals("[AT_ID:@tag]", runDriver(lpDir, "LexPredDriver", "true|@tag"));

		// 3. Multi-mode island markup + multi-channel routing
		File mkDir = buildCase("markup", new String[][] {
			{ "MarkupLexer.g4",
				"lexer grammar MarkupLexer; COMMENT : '<!--' .*? '-->' ; CDATA : '<![CDATA[' .*? ']]>' ; PI_OPEN : '<?' -> more, " +
					"pushMode(PI_M) ; OPEN : '<' -> pushMode(TAG) ; ENTITY_REF : '&' Name ';' ; CHAR_REF : '&#' [0-9]+ ';' | '&#x' " +
					"[0-9a-fA-F]+ ';' ; SEA_WS : [ \\t\\r\\n]+ ; TEXT : ~[<&]+ ; fragment Name : [a-zA-Z_][a-zA-Z0-9_:-]* ; mode TAG; CLOSE : " +
					"'>' -> popMode ; SLASH_CLOSE : '/>' -> popMode ; SLASH : '/' ; EQUALS : '=' ; ATTR_VAL : '\"' ~[<\"\\r\\n]* '\"' | '\\'' " +
					"~[<'\\r\\n]* '\\'' ; NAME : Name ; TAG_WS : [ \\t\\r\\n]+ -> skip ; mode PI_M; PI : '?>' -> popMode ; PI_CHAR : . -> more " +
					";" },
			{ "MarkupParser.g4",
				"parser grammar MarkupParser; options { tokenVocab = MarkupLexer; } document : misc* element misc* EOF ; element : OPEN NAME " +
					"attr* CLOSE content OPEN SLASH NAME CLOSE # PairedElem | OPEN NAME attr* SLASH_CLOSE # EmptyElem ; attr : NAME EQUALS " +
					"ATTR_VAL ; content : chardata? ((element | ref | CDATA | PI | COMMENT) chardata?)* ; ref : ENTITY_REF | CHAR_REF ; " +
					"chardata : TEXT | SEA_WS ; misc : COMMENT | PI | SEA_WS ;" },
			{ "MarkupDriver.java",
				"import org.antlr.v4.runtime.*; import org.antlr.v4.runtime.tree.*; import java.util.*; public class MarkupDriver { public " +
					"static String run(String in){ MarkupParser p=new MarkupParser(new CommonTokenStream(new " +
					"MarkupLexer(CharStreams.fromString(in)))); MarkupParser.DocumentContext t=p.document(); " +
					"if(p.getNumberOfSyntaxErrors()!=0) throw new AssertionError(); final List<String> s=new ArrayList<String>(); " +
					"ParseTreeWalker.DEFAULT.walk(new MarkupParserBaseListener(){ @Override public void " +
					"enterPairedElem(MarkupParser.PairedElemContext c){ if(!c.NAME(0).getText().equals(c.NAME(1).getText())) throw new " +
					"AssertionError(); s.add(\"open:\"+c.NAME(0).getText()+\"(attrs=\"+c.attr().size()+\")\"); } @Override public void " +
					"enterEmptyElem(MarkupParser.EmptyElemContext c){ s.add(\"empty:\"+c.NAME().getText()); } @Override public void " +
					"enterRef(MarkupParser.RefContext c){ s.add(\"ref:\"+c.getText()); } },t); return s.toString(); } }" }
		}, new String[][] { { "MarkupLexer.g4" }, { "MarkupParser.g4" } });
		assertEquals("[open:doc(attrs=2), open:p(attrs=0), ref:&amp;, ref:&#65;, empty:br]",
			runDriver(mkDir, "MarkupDriver",
				"<?xml version=\"1.0\"?>\n<!-- header -->\n<doc lang=\"en\" rev='2'><p>Hi &amp; &#65;<br/><![CDATA[a < b & c]]></p></doc>\n"));

		File chDir = buildCase("channels", new String[][] {
			{ "ChLexer.g4",
				"lexer grammar ChLexer; channels { DOC_CH, PRAGMA_CH } VAL : 'val' ; EQ : '=' ; SEMI : ';' ; ID : [a-zA-Z_][a-zA-Z0-9_]* ; INT " +
					": [0-9]+ ; DOC : '/**' .*? '*/' -> channel(DOC_CH) ; PRAGMA : '#' ~[\\r\\n]* -> channel(PRAGMA_CH) ; WS : [ \\t\\r\\n]+ " +
					"-> channel(HIDDEN) ;" },
			{ "ChParser.g4", "parser grammar ChParser; options { tokenVocab = ChLexer; } file : decl+ EOF ; decl : VAL ID EQ INT SEMI ;" },
			{ "ChDriver.java",
				"import org.antlr.v4.runtime.*; import java.util.*; public class ChDriver { public static String run(String in){ " +
					"CommonTokenStream ts=new CommonTokenStream(new ChLexer(CharStreams.fromString(in))); ChParser p=new ChParser(ts); " +
					"ChParser.FileContext f=p.file(); if(p.getNumberOfSyntaxErrors()!=0) throw new AssertionError(); List<String> d=new " +
					"ArrayList<String>(), pr=new ArrayList<String>(); for(ChParser.DeclContext dc:f.decl()){ List<Token> " +
					"l=ts.getHiddenTokensToLeft(dc.getStart().getTokenIndex(),ChLexer.DOC_CH); d.add(dc.ID().getText()+\"<-\"+(l!=null&&!l.isEm" +
					"pty()?l.get(l.size()-1).getText():\"none\")); } for(Token t:ts.getTokens()) if(t.getChannel()==ChLexer.PRAGMA_CH) " +
					"pr.add(t.getText()); return \"docs=\"+d+\"|pragmas=\"+pr; } }" }
		}, new String[][] { { "ChLexer.g4" }, { "ChParser.g4" } });
		assertEquals("docs=[alpha<-/** first value */, beta<-none]|pragmas=[#pragma strict, #pragma inline]",
			runDriver(chDir, "ChDriver", "#pragma strict\n/** first value */\nval alpha = 1;\n#pragma inline\nval beta = 2;\n"));

		// 4. Custom INDENT/DEDENT emit queue + composite import
		String indLex = "lexer grammar IndentLexer; tokens { INDENT, DEDENT } @members {\n" +
			"  final java.util.LinkedList<Token> q=new java.util.LinkedList<Token>(); final java.util.ArrayDeque<Integer> st=new " +
				"java.util.ArrayDeque<Integer>(); boolean init;\n" +
			"  void ei(){ if(!init){ st.push(0); init=true; } }\n" +
			"  @Override public void emit(Token t){ super.setToken(t); q.offer(t); }\n" +
			"  @Override public Token nextToken(){ ei(); if(_input.LA(1)==IntStream.EOF && st.size()>1){ while(st.size()>1){ st.pop(); " +
				"q.offer(new CommonToken(DEDENT,\"<DEDENT>\")); } q.offer(new CommonToken(Token.EOF,\"<EOF>\")); } Token " +
				"n=q.isEmpty()?super.nextToken():q.poll(); return (!q.isEmpty()&&n==getToken())?q.poll():n; }\n" +
			"  void nl(String tx){ ei(); int nc=_input.LA(1); if(nc=='\\r'||nc=='\\n'||nc==IntStream.EOF){ skip(); return; } int sp=0; for(int " +
				"i=tx.length()-1;i>=0&&tx.charAt(i)==' ';i--) sp++; emit(new CommonToken(NL,\"<NL>\")); if(sp>st.peek()){ st.push(sp); " +
				"emit(new CommonToken(INDENT,\"<INDENT>\")); } else { while(sp<st.peek()){ st.pop(); emit(new CommonToken(DEDENT," +
				"\"<DEDENT>\")); } } }\n" +
			"} IF : 'if' ; COLON : ':' ; ID : [a-z]+ ; NL : '\\r'? '\\n' ' '* { nl(getText()); } ; WS : [ \\t]+ -> skip ;\n";
		File indDir = buildCase("indent", new String[][] {
			{ "IndentLexer.g4", indLex },
			{ "IndentParser.g4",
				"parser grammar IndentParser; options { tokenVocab = IndentLexer; } file : stmt+ EOF ; stmt : IF ID COLON NL INDENT stmt+ " +
					"DEDENT # IfBlock | ID NL? # ActStmt ;" },
			{ "IndentDriver.java",
				"import org.antlr.v4.runtime.*; public class IndentDriver { public static String run(String in){ IndentParser p=new " +
					"IndentParser(new CommonTokenStream(new IndentLexer(CharStreams.fromString(in)))); IndentParser.FileContext t=p.file(); " +
					"if(p.getNumberOfSyntaxErrors()!=0) throw new AssertionError(); return t.toStringTree(p); } }" }
		}, new String[][] { { "IndentLexer.g4" }, { "IndentParser.g4" } });
		assertEquals("(file (stmt if a : <NL> <INDENT> (stmt stepone <NL>) (stmt if b : <NL> <INDENT> (stmt deep <NL>) (stmt deeper <NL>) " +
			"<DEDENT>) <DEDENT>) (stmt done) <EOF>)",
			runDriver(indDir, "IndentDriver", "if a:\n  stepone\n\n  if b:\n    deep\n    deeper\ndone\n"));

		File compDir = buildCase("comp_imp", new String[][] {
			{ "CommonTokens.g4",
				"lexer grammar CommonTokens; NUM : [0-9]+ ; HEX_NUM : '0x' [0-9a-fA-F]+ -> type(NUM) ; STR_PREF : 'r' -> more ; STR : '\"' " +
					"~'\"'* '\"' ; WS : [ \\t\\r\\n]+ -> skip ;" },
			{ "CompositeCalc.g4", "grammar CompositeCalc; import CommonTokens; list : item (',' item)* EOF ; item : NUM | STR ;" },
			{ "CompositeDriver.java",
				"import org.antlr.v4.runtime.*; public class CompositeDriver { public static String run(String in){ CompositeCalcParser p=new " +
					"CompositeCalcParser(new CommonTokenStream(new CompositeCalcLexer(CharStreams.fromString(in)))); " +
					"CompositeCalcParser.ListContext t=p.list(); if(p.getNumberOfSyntaxErrors()!=0) throw new AssertionError(); return " +
					"t.toStringTree(p); } }" }
		}, new String[][] { { "CompositeCalc.g4" } });
		assertEquals("(list (item 42) , (item 0xFF) , (item r\"hello\") <EOF>)", runDriver(compDir, "CompositeDriver", "42, 0xFF, r\"hello\""));
	}

	@Test
	public void testErrorRecoveryTwoStageDiagnosticsAndCustomRuntime() throws Exception {
		// 1. Custom error listener with rule stack & caret underline
		File ulDir = buildCase("underline", new String[][] {
			{ "ScriptLang.g4",
				"grammar ScriptLang; prog : stmt+ EOF ; stmt : 'let' ID '=' INT ';' | 'call' ID '(' INT ')' ';' ; ID : [a-zA-Z_][a-zA-Z0-9_]* ;" +
					" INT : [0-9]+ ; WS : [ \\t\\r\\n]+ -> skip ;" },
			{ "UnderlineDriver.java", "import org.antlr.v4.runtime.*; import java.util.*; public class UnderlineDriver {\n" +
				"  public static String run(String in){ ScriptLangParser p=new ScriptLangParser(new CommonTokenStream(new " +
					"ScriptLangLexer(CharStreams.fromString(in)))); p.removeErrorListeners(); final List<String> es=new ArrayList<String>();\n" +
				"    p.addErrorListener(new BaseErrorListener(){ @Override public <T extends Token> void syntaxError(Recognizer<T,?> r,T sym," +
					"int line,int col,String msg,RecognitionException e){ List<String> st=((Parser)r).getRuleInvocationStack(); " +
					"Collections.reverse(st); String[] ls=((CommonTokenStream)r.getInputStream()).getTokenSource().getInputStream().toString()." +
					"split(\"\\r?\\n\"); String sl=line>=1&&line<=ls.length?ls[line-1]:\"\"; StringBuilder c=new StringBuilder(); for(int i=0;" +
					"i<col;i++)c.append(' '); int w=sym!=null&&sym.getStartIndex()>=0&&sym.getStopIndex()>=sym.getStartIndex()?sym.getStopIndex" +
					"()-sym.getStartIndex()+1:1; for(int i=0;i<w;i++)c.append('^'); es.add(st+\"@\"+line+\":\"+col+\"|\"+sl+\"|\"+c+\"|\"+msg);" +
					" } });\n" +
				"    ScriptLangParser.ProgContext t=p.prog(); StringBuilder b=new StringBuilder(\"stmts=\"+t.stmt().size()+\";" +
					"errors=\"+es.size()); for(String s:es) b.append('\\n').append(s); return b.toString();\n  } }" }
		}, new String[][] { { "ScriptLang.g4" } });
		String ulOut = runDriver(ulDir, "UnderlineDriver", "let a = 10\ncall ok(1);\nlet ; b = 20;\ncall run(99);\n");
		assertTrue(ulOut.startsWith("stmts=4;errors=2\n")
			&& ulOut.contains("[prog, stmt]@2:0|call ok(1);|^^^^|missing ';' at 'call'")
			&& ulOut.contains("[prog, stmt]@3:4|let ; b = 20;|    ^|extraneous input ';' expecting ID"));

		// 2. BailErrorStrategy two-stage SLL -> LL fallback
		File tsDir = buildCase("two_stage", new String[][] {
			{ "TwoStage.g4", "grammar TwoStage; prog : 'p' sub 'x' EOF | 'q' sub 'y' EOF ; sub : 'a' 'x' | 'a' ; WS : [ \\t\\r\\n]+ -> skip ;" },
			{ "TwoStageDriver.java",
				"import org.antlr.v4.runtime.*; import org.antlr.v4.runtime.atn.*; import org.antlr.v4.runtime.misc.*; public class " +
					"TwoStageDriver { public static String run(String in){ CommonTokenStream ts=new CommonTokenStream(new " +
					"TwoStageLexer(CharStreams.fromString(in))); TwoStageParser p=new TwoStageParser(ts); p.removeErrorListeners(); " +
					"p.setErrorHandler(new BailErrorStrategy()); p.getInterpreter().setPredictionMode(PredictionMode.SLL); try { return " +
					"\"SLL:\"+p.prog().toStringTree(p); } catch (ParseCancellationException ex){ ts.seek(0); p.reset(); p.setErrorHandler(new " +
					"DefaultErrorStrategy()); p.getInterpreter().setPredictionMode(PredictionMode.LL); TwoStageParser.ProgContext t=p.prog(); " +
					"if(p.getNumberOfSyntaxErrors()!=0) throw new AssertionError(); return \"LL:\"+t.toStringTree(p); } } }" }
		}, new String[][] { { "TwoStage.g4" } });
		assertEquals("SLL:(prog q (sub a x) y <EOF>)", runDriver(tsDir, "TwoStageDriver", "q a x y"));
		assertEquals("LL:(prog p (sub a) x <EOF>)", runDriver(tsDir, "TwoStageDriver", "p a x"));

		// 3. Custom ErrorStrategy + error alternative recovery
		File csDir = buildCase("custom_strat", new String[][] {
			{ "AssignSpec.g4",
				"grammar AssignSpec; file : assign+ EOF ; assign : ID '=' INT ';' | ID '=' ';' { notifyErrorListeners(\"missing right-hand " +
					"integer\"); } ; ID : [a-zA-Z]+ ; INT : [0-9]+ ; WS : [ \\t\\r\\n]+ -> skip ;" },
			{ "CustomStratDriver.java", "import org.antlr.v4.runtime.*; import java.util.*; public class CustomStratDriver {\n" +
				"  static final class Strict extends DefaultErrorStrategy { @Override public void recover(Parser r,RecognitionException e){ " +
					"throw new IllegalStateException(\"abort-recover:\"+e.getOffendingToken().getText(),e); } @Override public Token " +
					"recoverInline(Parser r){ throw new IllegalStateException(\"abort-inline:\"+r.getCurrentToken().getText(),new " +
					"org.antlr.v4.runtime.InputMismatchException(r)); } @Override public void sync(Parser r){} }\n" +
				"  public static String run(String s){ int i=s.indexOf('|'); String m=s.substring(0,i); AssignSpecParser p=new " +
					"AssignSpecParser(new CommonTokenStream(new AssignSpecLexer(CharStreams.fromString(s.substring(i+1))))); " +
					"p.removeErrorListeners(); final List<String> ms=new ArrayList<String>(); p.addErrorListener(new BaseErrorListener(){ " +
					"@Override public <T extends Token> void syntaxError(Recognizer<T,?> r,T sym,int l,int c,String msg,RecognitionException " +
					"e){ ms.add(l+\":\"+msg); } }); if(\"STRICT\".equals(m)){ p.setErrorHandler(new Strict()); try{ p.file(); return \"OK\"; } " +
					"catch(IllegalStateException ex){ return ex.getMessage(); } } return \"count=\"+p.file().assign().size()+\";msgs=\"+ms; }\n" +
					"}" }
		}, new String[][] { { "AssignSpec.g4" } });
		assertEquals("count=2;msgs=[1:missing right-hand integer]", runDriver(csDir, "CustomStratDriver", "ALT|x = ; y = 7;"));
		assertEquals("abort-recover:bad", runDriver(csDir, "CustomStratDriver", "STRICT|x = bad;"));
		assertEquals("abort-inline:bad", runDriver(csDir, "CustomStratDriver", "STRICT|x = 1 bad;"));

		// 4. Ambiguity & context-sensitivity DiagnosticErrorListener
		File dgDir = buildCase("diag", new String[][] {
			{ "AmbigAndCtx.g4",
				"grammar AmbigAndCtx; ambigRoot : (expr ';' | ID '(' ')' ';') EOF ; expr : ID '(' ')' | ID ; ctxRoot : ('p' sub 'x' | 'q' sub " +
					"'y') EOF ; sub : 'a' 'x' | 'a' ; ID : [a-z]+ ; WS : [ \\t\\r\\n]+ -> skip ;" },
			{ "DiagDriver.java",
				"import org.antlr.v4.runtime.*; import org.antlr.v4.runtime.atn.*; import org.antlr.v4.runtime.dfa.*; import java.util.*; " +
					"public class DiagDriver { public static String run(String s){ int i=s.indexOf('|'); String m=s.substring(0,i); " +
					"AmbigAndCtxParser p=new AmbigAndCtxParser(new CommonTokenStream(new AmbigAndCtxLexer(CharStreams.fromString(s.substring(i+" +
					"1))))); p.removeErrorListeners(); p.getInterpreter().reportAmbiguities=true; p.getInterpreter().setPredictionMode(Predicti" +
					"onMode.LL_EXACT_AMBIG_DETECTION); final List<String> ev=new ArrayList<String>(); p.addErrorListener(new " +
					"DiagnosticErrorListener(true){ @Override public <T extends Token> void syntaxError(Recognizer<T,?> r,T sym,int l,int c," +
					"String msg,RecognitionException e){ ev.add(\"diag:\"+msg); } }); p.addErrorListener(new BaseErrorListener(){ @Override " +
					"public void reportAmbiguity(Parser r,DFA d,int a,int b,boolean ex,BitSet alts,ATNConfigSet cs){ " +
					"ev.add(\"ambig:exact=\"+ex+\":alts=\"+alts+\":\"+a+\"..\"+b); } @Override public void reportAttemptingFullContext(Parser " +
					"r,DFA d,int a,int b,BitSet c,SimulatorState ss){ ev.add(\"fullctx:\"+a+\"..\"+b); } @Override public void " +
					"reportContextSensitivity(Parser r,DFA d,int a,int b,int pr,SimulatorState ss){ " +
					"ev.add(\"ctxsens:pred=\"+pr+\":\"+a+\"..\"+b); } }); if(\"AMBIG\".equals(m)) p.ambigRoot(); else p.ctxRoot(); return " +
					"ev.toString(); } }" }
		}, new String[][] { { "AmbigAndCtx.g4" } });
		String ambEv = runDriver(dgDir, "DiagDriver", "AMBIG|foo();");
		assertTrue(ambEv.contains("ambig:exact=true:alts={1, 2}:0..3") && ambEv.contains("diag:reportAmbiguity"));
		String ctxEv = runDriver(dgDir, "DiagDriver", "CTX|p a x");
		assertTrue(ctxEv.contains("fullctx:") && ctxEv.contains("ctxsens:pred=2:"));

		// 5. Custom TokenFactory + constant-memory UnbufferedCharStream / UnbufferedTokenStream + buildParseTree=false
		File rtDir = buildCase("custom_rt", new String[][] {
			{ "StreamItems.g4",
				"grammar StreamItems; stream : item+ EOF ; item : 'item' ID '=' INT ';' ; ID : [a-zA-Z]+ ; INT : [0-9]+ ; WS : [ \\t\\r\\n]+ -> skip ;" },
			{ "CustomRtDriver.java",
				"import org.antlr.v4.runtime.*; import org.antlr.v4.runtime.misc.*; import java.io.*; import java.util.*; public class CustomRtDriver {\n" +
				"  public static final class TTok extends CommonToken { final String org; TTok(Tuple2<? extends TokenSource,CharStream> s,int " +
					"t,int c,int a,int b,String o){super(s,t,c,a,b);org=o;} TTok(int t,String x,String o){super(t,x);org=o;} }\n" +
				"  public static final class TF implements TokenFactory { final String o; TF(String o){this.o=o;} @Override public TTok " +
					"create(Tuple2<? extends TokenSource,CharStream> s,int t,String tx,int c,int a,int b,int l,int cp){ TTok k=new TTok(s,t,c," +
					"a,b,o); k.setLine(l); k.setCharPositionInLine(cp); if(tx!=null)k.setText(tx); return k; } @Override public TTok " +
					"create(int t,String tx){ return new TTok(t,tx,o); } }\n" +
				"  public static String run(String in){ TF f=new TF(\"custom-src\"); StreamItemsLexer l1=new " +
					"StreamItemsLexer(CharStreams.fromString(in)); l1.setTokenFactory(f); StreamItemsParser p1=new StreamItemsParser(new " +
					"CommonTokenStream(l1)); p1.setTokenFactory(f); StreamItemsParser.StreamContext tr=p1.stream(); " +
					"if(p1.getNumberOfSyntaxErrors()!=0) throw new AssertionError(); List<String> tg=new ArrayList<String>(); " +
					"for(StreamItemsParser.ItemContext it:tr.item()){ TTok a=(TTok)it.ID().getSymbol(), b=(TTok)it.INT().getSymbol(); " +
					"tg.add(a.org+\":\"+a.getText()+\"=\"+b.getText()); }\n" +
				"    StreamItemsLexer l2=new StreamItemsLexer(new UnbufferedCharStream(new StringReader(in),16)); l2.setTokenFactory(new " +
					"CommonTokenFactory(true)); StreamItemsParser p2=new StreamItemsParser(new UnbufferedTokenStream(l2,8)); " +
					"p2.setBuildParseTree(false); final List<String> st=new ArrayList<String>(); p2.addParseListener(new " +
					"StreamItemsBaseListener(){ @Override public void exitItem(StreamItemsParser.ItemContext c){ " +
					"st.add(c.ID().getText()+\"=\"+c.INT().getText()+\"@\"+c.getStart().getLine()); } }); StreamItemsParser.StreamContext " +
					"r2=p2.stream(); if(p2.getNumberOfSyntaxErrors()!=0||!r2.item().isEmpty()) throw new AssertionError(); return tg+\"|\"+st; " +
					"}\n}" }
		}, new String[][] { { "StreamItems.g4" } });
		assertEquals("[custom-src:alpha=1, custom-src:beta=22, custom-src:gamma=333]|[alpha=1@1, beta=22@2, gamma=333@3]",
			runDriver(rtDir, "CustomRtDriver", "item alpha = 1;\nitem beta = 22;\nitem gamma = 333;\n"));
	}
}
