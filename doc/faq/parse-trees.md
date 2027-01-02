# Parse Trees

## How do I get the input text for a parse-tree subtree?

`ParseTree.getText()` concatenates the text of all on-channel leaf nodes (omitting skipped or hidden-channel whitespace and comments):

```java
String compact = mySubTree.getText();
```

To recover the original text including hidden-channel whitespace and comments, call `TokenStream.getText(RuleContext)` (where `ctx` is a `ParserRuleContext` / `RuleContext`):

```java
String fullText = mytokens.getText(ctx);
```

> **Caveat:** `mytokens.getText(ctx)` includes whitespace and comments only when the lexer preserves them via `-> channel(HIDDEN)` **and** `CommonTokenStream.setDiscardOffChannelTokens(true)` is **not** enabled. If your lexer uses `-> skip` or discards off-channel tokens, slice the underlying `CharStream` directly from `ParserRuleContext`'s `start`/`stop` tokens—guarding against empty or error-recovered rules where `start`/`stop` may be `null` or `stopIndex < startIndex` (in this fork, `CodePointCharStream.getText(int start, int stop)` avoids allocating an `Interval`):
>
> ```java
> Token start = ctx.getStart();
> Token stop = ctx.getStop();
> String exactText = "";
> if (start != null && stop != null) {
>     int a = start.getStartIndex();
>     int b = stop.getStopIndex();
>     if (a >= 0 && b >= a) {
>         CharStream input = start.getInputStream();
>         if (input instanceof CodePointCharStream) {
>             exactText = ((CodePointCharStream) input).getText(a, b);
>         }
>         else if (input != null) {
>             exactText = input.getText(Interval.of(a, b));
>         }
>     }
> }
> ```

---

<a id="what-if-i-need-asts-not-parse-trees-for-a-compiler-for-example"></a>

## What if I need ASTs instead of parse trees?

Build your compiler's AST or [LLVM-style SSA IR](https://llvm.org/docs/LangRef.html) by walking the ANTLR parse tree with a [listener or visitor](../listeners.md)—or on `4.13.2.25-SNAPSHOT`, opt directly into declarative typed AST projection (**`-gen-ast` / `-ast-spec`**) to generate immutable `<Grammar>Ast` classes and iterative stack-safe `<Grammar>AstProjector` converters automatically. Alternatively, disable parse-tree construction (`parser.setBuildParseTree(false)`) and build structures from embedded actions. Note that calling `parser.setTrimParseTree(true)` internally registers `TrimToSizeListener.INSTANCE` via `addParseListener(...)`, which makes `_parseListeners != null` and therefore disables lazy raw-token terminal storage on `SmallChildList` (causing eager `TerminalNodeImpl` creation on every token); enable it only when long-term tree retention outweighs eager terminal allocation.

### Low-Overhead Parse Trees, Lossless CSTs & Typed ASTs in This Fork

This optimized fork substantially reduces parse-tree memory footprint without changing the standard `ParserRuleContext` API, and adds three opt-in tree architectures on `4.13.2.25-SNAPSHOT`:

* **Compact inline & lazy `SmallChildList`:** In `me.sunlan:4.13.2.24`, `ParserRuleContext.children` uses a single monomorphic **32-byte `SmallChildList`** (vs. **80 B** minimum for `new ArrayList<>()`—a 24 B `ArrayList` instance plus a 56 B default `Object[10]` backing array—in both `org.antlr:4.13.2` and `com.tunnelvisionlabs:4.9.0`). It stores up to 3 children inline with zero backing array allocation (`INITIAL_TAIL_CAPACITY = 6` on `4.13.2.25-SNAPSHOT`, holding up to 8 children in a 40-byte tail array), outlines cold tail/insert growth to `SmallChildListOps`, and stores matched terminal leaves in place as raw `Token` references—lazily materializing `TerminalNodeImpl` wrappers only upon first access (preserving `List<ParseTree>` semantics, object identity, and `getParent()`). Paired with depth-64 hybrid stack-safe `ParseTreeWalker.DEFAULT` (and `SmallChildListWalker` on `4.13.2.25-SNAPSHOT`), even when a workload immediately visits 100% of terminal nodes via `ParseTreeWalker.DEFAULT.walk(...)` (Scenario 6 in [antlr4-three-way-comparison.md](../antlr4-three-way-comparison.md)), `me.sunlan:4.13.2.24` is **`1.68×` faster** than `org.antlr:4.13.2` and **`2.52×` faster** than `com.tunnelvisionlabs:4.9.0` (`3/3` · `3/3` round sweep) while cutting heap allocation by **40.7%** / **65.7%** (freshly measured on `4.13.2.25-SNAPSHOT`: **`1.64×`** vs. `org.antlr:4.13.2` and **`2.84×`** vs. `tvl:4.9.0` with **41.0%** / **65.9%** lower heap allocation).
* **Iterative stack-safe `Trees` utilities (`4.13.2.25-SNAPSHOT`):** `Trees.toStringTree`, `getDescendants`, `findAllRuleNodes` / `findAllTokenNodes`, `findNodeSuchThat`, `getRootOfSubtreeEnclosingRegion`, and `evaluatePureTree` / `tryEvaluatePureTree` use explicit heap-allocated stacks instead of JVM call-stack recursion, avoiding `StackOverflowError` on deeply nested parse trees.
* **Opt-in flat-array SoA CST (`-flat-cst`) & lossless `FlatCstTriviaIndex` (`4.13.2.25-SNAPSHOT`, `@since 4.13.2.25`):** Passing `-flat-cst` to `org.antlr.v4.Tool` generates a parallel data-oriented 4-column flat-array CST (`FlatCst` / `FlatCstBuilder` / `FlatCstCursor` / `FlatNodeView`, broadened via `FlatCstBroadEligibilityHelper` + `FlatCstHybridSupport` to support non-escaping locals, args, context-free hooks, read-only token labels, `@leftfactor`, and hybrid island bridges, and further accelerated by packed `CommonTokenStream.nextOnChannelIndexAndType` / `nextOnChannelPackedIndexAndType`, single-bind `FlatCstPackedCursor`, and `FlatCstTriviaBridge.readTokenMeta4` [`1.17×` JDK 17 throughput and `−7.5%` heap allocation vs. prior `4.13.2.25-SNAPSHOT`, and `1.06×` 3-JDK geomean throughput with `−67.2%` total parse-tree heap vs. default `ParserRuleContext` on 400 JDK 8 Java files]) that cuts parse-time allocation by **`74.6%`** (`−74.6%`), shrinks retained CST heap by **`57.1%`** (`16.1 B/node`), and accelerates traversal **`2.98×–4.44×`** vs. default `ParserRuleContext` (`treeOn`) on the dedicated CST benchmark. Call `FlatCstTriviaIndex.build(cst, policy)` on demand (`+0 B` JOL on `FlatCst`, `8 B / syntax-token`) for lossless leading/trailing/tail trivia reconstruction (`1.41×–2.43×` faster with `0 B` visitor allocation vs. legacy hidden-channel scans).
* **Opt-in incremental lossless Red-Green CST (`-green-cst`, `4.13.2.25-SNAPSHOT`, `@since 4.13.2.25`):** Passing `-green-cst` generates parallel lossless `GreenCst` parse entries (`GreenSlab`, `RedNode`, `RedCursor`, `IncrementalLexerSession`, `IncrementalParseSession`, `GreenCstParserDriver`; also available without codegen via `IncrementalParserInterpreter`), achieving `47.80×–97.59×` single-edit speedup vs. fresh standard trees (`73.12×–155.49×` vs. fresh `GreenCst`) on a `10,400`-line structured benchmark with 100% SHA-256 bit-identical trees, while exact `GreenCstBuilder.leftRecCount` tracking cuts fresh `GreenCst` heap allocation by **`34.3%`** (`−34.3%`) vs. prior `4.13.2.25-SNAPSHOT`.
* **Opt-in declarative typed AST projection (`-gen-ast` / `-ast-spec`, `4.13.2.25-SNAPSHOT`, `@since 4.13.2.25`):** Generates immutable typed `<Grammar>Ast.java` node classes and iterative stack-safe `<Grammar>AstProjector.java` projectors over both `ParserRuleContext` and `FlatCst` (`1.29×–3.18×` faster projection from `FlatCst` vs. `ParserRuleContext` across JDK 8/17/25; see [tool-options.md](../tool-options.md#-gen-ast-and--ast-spec) and [optimized-fork.md](../optimized-fork.md#parser-runtime-parse-trees-and-error-handling)).
* **Shared contexts (`baseContext`):** Use `options { baseContext=otherRule; }` on syntactic rule variants so they emit a single `ParserRuleContext` class for cleaner AST lowering (see [optimized-fork.md](../optimized-fork.md#base-context)).
* **Interpreter bottom-up reduction (`PureSemanticSpec<V>`):** When using `ParserInterpreter` or `MSLLParserInterpreter`, `parseAndEvaluate(startRuleIndex, spec)` evaluates `onTerminal` / `validateAlt` / `reduceAlt` strictly post-parse bottom-up after tree materialization (see [interpreters.md](../interpreters.md#post-parse-evaluation-with-puresemanticspecv)).

---

## When should I use listeners/visitors vs. XPath vs. tree pattern matching?

### XPath

Use [XPath](../tree-matching.md#using-xpath-to-select-parse-tree-nodes) to select nodes matching a path from ancestor rule names (for example, `//ID` for all identifiers or `/classdef/vardecl` for variable declarations directly inside a class definition). You can union results from multiple `XPath.findAll(...)` calls (noting union order is not guaranteed to follow tree order).

### Tree Pattern Matching

Use [Parse Tree Patterns](../tree-matching.md#parse-tree-patterns) when matching concrete syntax substructures such as `x = 0;` or `x = <expr>;` without writing a dedicated listener class.

### Listeners and Visitors

Use [listeners and visitors](../listeners.md) for full-tree passes, stateful scope management, type checking, or AST construction. For example, pushing and popping symbol-table scopes in `enterBlock` / `exitBlock` lets inner rule handlers simply record declarations on the current scope:

```java
scopeStack.peek().define(new VariableSymbol("foo"));
```
