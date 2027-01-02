# Parse Tree Listeners

*Partially adapted from the publicly visible [excerpt from *The Definitive ANTLR 4 Reference*](https://media.pragprog.com/titles/tpantlr2/picture.pdf).*

By default, ANTLR-generated parsers build a **parse tree** (concrete syntax tree) recording how the parser grouped input tokens into grammar rules (you can disable automatic tree construction with `parser.setBuildParseTree(false)`):

<img src="images/process.png" alt="ANTLR parse tree pipeline">

Interior nodes correspond to parser rule invocations (`ParserRuleContext` subclasses) and leaves correspond to input tokens (`TerminalNode`). Parse trees decouple grammar syntax from application logic, keeping grammars clean and reusable.

---

## Generated Listener Interfaces and `ParseTreeWalker`

Unless `-no-listener` is passed to the ANTLR tool, ANTLR generates a listener interface and an empty base class (`<Grammar>BaseListener`) with `enter` and `exit` callbacks for each rule (or labeled alternative). You can also generate visitors with `-visitor`.

For a `Java.g4` grammar, this fork generates `@NotNull`-annotated listener methods:

```java
public interface JavaListener extends ParseTreeListener {
    void enterClassDeclaration(@NotNull JavaParser.ClassDeclarationContext ctx);
    void exitClassDeclaration(@NotNull JavaParser.ClassDeclarationContext ctx);
    void enterMethodDeclaration(@NotNull JavaParser.MethodDeclarationContext ctx);
    void exitMethodDeclaration(@NotNull JavaParser.MethodDeclarationContext ctx);
    ...
}
```

Subclass `JavaBaseListener` and override only the callbacks you need, then walk the parse tree with `ParseTreeWalker.DEFAULT`:

```java
CharStream input = CharStreams.fromFileName("Example.java");
JavaLexer lexer = new JavaLexer(input);
CommonTokenStream tokens = new CommonTokenStream(lexer);
JavaParser parser = new JavaParser(tokens);
JavaParser.CompilationUnitContext tree = parser.compilationUnit();

MyListener extractor = new MyListener(parser);
ParseTreeWalker.DEFAULT.walk(extractor, tree);
```

* **Listeners vs. visitors:** `ParseTreeWalker` drives listener callbacks automatically (you never forget to walk children). Visitors give you explicit control over traversal order and return values, but require calling `visit(...)` on child nodes explicitly.
* **Stack-safe walking:** `ParseTreeWalker.DEFAULT` in `me.sunlan:4.13.2.24` walks recursively up to depth 64 (`MAX_RECURSION_DEPTH`) for maximum HotSpot C2 throughput on normal ASTs and then spills seamlessly to iterative traversal (`RuleNode[]` and `int[]` stacks, dispatching `ParserRuleContext` roots through `ParserRuleContext._walkSubtree` → `SmallChildListWalker.walkIterative` on `4.13.2.25-SNAPSHOT` and falling back to `ParseTreeWalker.walkIterative` for subclasses or non-`ParserRuleContext` roots) for deep-tree stack safety; `IterativeParseTreeWalker` (`@since 4.13.2.24`) always walks iteratively (`1.18×–2.25×` faster vs. `4.13.2.24` on `4.13.2.25-SNAPSHOT`). `com.tunnelvisionlabs:4.9.0` walks entirely iteratively, whereas upstream `org.antlr:4.13.2` keeps a recursive `ParseTreeWalker.DEFAULT` (which throws `StackOverflowError` on deep trees) and a separate `IterativeParseTreeWalker`.

---

## Fork-Specific Features & Performance Notes

* **Lazy terminal materialization (`SmallChildList`):** In `me.sunlan:4.13.2.24`, `ParserRuleContext.children` uses a single monomorphic **32-byte `SmallChildList`** (vs. 80 B minimum for `new ArrayList<>()` in both `org.antlr:4.13.2` and `com.tunnelvisionlabs:4.9.0`), storing up to 3 children inline with zero backing array allocation (`INITIAL_TAIL_CAPACITY = 6` on `4.13.2.25-SNAPSHOT`) and outlining cold tail/insert growth to `SmallChildListOps`. When parsing without parse-time listeners (`_parseListeners == null`), with unoverridden `createTerminalNode`, with `!_errHandler.isReportMatchRequired()`, and outside error recovery, terminal leaves are stored in place as raw `Token` references—deferring `TerminalNodeImpl` wrapper creation until first observation (such as during `ParseTreeWalker.walk(...)`; call `ParserRuleContext.materializeAll()` `@since 4.13.2.24` before sharing a parse tree across concurrent read-only listener threads). Paired with depth-64 hybrid `ParseTreeWalker.DEFAULT`, even when walking 100% of parse-tree nodes on JDK 8's `java/` corpus (Scenario 6 in [antlr4-three-way-comparison.md](antlr4-three-way-comparison.md)), `me.sunlan:4.13.2.24` is **`1.68×` faster** than `org.antlr:4.13.2` and **`2.52×` faster** than `com.tunnelvisionlabs:4.9.0` (`3/3` · `3/3` round sweep) with **40.7%** (**65.7%**) lower heap allocation (freshly measured on `4.13.2.25-SNAPSHOT`: **`1.64×`** vs. `org.antlr:4.13.2` and **`2.84×`** vs. `tvl:4.9.0` with **41.0%** / **65.9%** lower heap allocation). Attaching any parse-time listener—including calling `parser.setTrimParseTree(true)` (which registers `TrimToSizeListener.INSTANCE`) or `parser.setTrace(true)` (which registers `TraceListener`) via `addParseListener(...)`—makes `_parseListeners != null` and switches terminal creation to eager `TerminalNodeImpl` allocation. Use `setTrimParseTree(true)` only when retaining large parse trees long-term in memory where trimming trailing array slack outweighs eager terminal allocation.
* **Opt-in CST & typed AST alternatives (`4.13.2.25-SNAPSHOT`, `@since 4.13.2.25`):** When parse-tree object allocation or listener/visitor glue dominates, this fork offers three opt-in alternatives alongside default `ParserRuleContext` trees: **`-flat-cst`** (4-column SoA `FlatCst` traversed via zero-allocation `FlatCstCursor`, with optional lossless `FlatCstTriviaIndex` at `+0 B` JOL on `FlatCst` and `8 B / syntax-token`), **`-green-cst`** (immutable lossless `GreenCst` traversed via `RedNode`/`RedCursor` with incremental edit reuse), and **`-gen-ast` / `-ast-spec`** (declarative immutable `<Grammar>Ast` classes + iterative stack-safe `<Grammar>AstProjector` projecting directly from either `ParserRuleContext` or `FlatCst`). See [tool-options.md](tool-options.md) and [optimized-fork.md](optimized-fork.md#parser-runtime-parse-trees-and-error-handling).
* **Shared rule contexts (`baseContext`):** Rules sharing an `options { baseContext=otherRule; }` clause produce a single shared `enter`/`exit` callback pair on the generated listener.
* **Rule versioning (`@version` / `@RuleDependency`):** Annotate grammar rules with `@version{N}` (emitting `@RuleVersion(N)`) and annotate listener/visitor methods with `@RuleDependency` / `@RuleDependencies` so `RuleDependencyProcessor` (at compile time) and `RuleDependencyChecker` (at runtime) catch grammar/listener version drift automatically. See [optimized-fork.md](optimized-fork.md#rule-versioning).
* **Interpreter post-parse evaluation (`PureSemanticSpec<V>`):** When running `ParserInterpreter` or `MSLLParserInterpreter`, you can perform pure bottom-up semantic evaluation and validation via `parseAndEvaluate(startRuleIndex, spec)` without generating a listener class. See [interpreters.md](interpreters.md#post-parse-evaluation-with-puresemanticspecv).
