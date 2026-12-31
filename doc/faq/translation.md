# Translation

## ASTs vs. parse trees

Specialized abstract syntax trees (ASTs) omit syntactic punctuation (representing `3 + 4` as `(+ 3 4)` rather than `(expr 3 + 4)`), which can be convenient when lowering directly to bytecode or machine code. Concrete parse trees, on the other hand, preserve the full source structure and token intervals automatically—ideal for source-to-source translation, linters, formatters, and IDEs—and make an easy, well-typed starting point for building a dedicated compiler AST or IR in a separate listener/visitor pass. See also [What if I need ASTs instead of parse trees?](parse-trees.md#what-if-i-need-asts-instead-of-parse-trees).

In this optimized fork:

* **`SmallChildList`** (monomorphic 32-byte inline + in-place lazy terminal storage introduced in `4.13.2.24`, unifying `4.13.2.23`'s `SmallChildList` and `LazyTerminalChildList`) drastically cuts the memory cost of building an intermediate parse tree before lowering to a domain AST or IR (see [optimized-fork.md](../optimized-fork.md#parser-runtime-parse-trees-and-error-handling)).
* **`-flat-cst` & `FlatCstTriviaIndex` (`@since 4.13.2.25`, `4.13.2.25-SNAPSHOT`)** provide an opt-in 4-column SoA flat-array CST for eligible grammars (broadened with hybrid island bridges via `FlatCstBroadEligibilityHelper`), cutting parse allocation by `74.6%`, shrinking retained CST heap by `57.1%`, accelerating cursor traversal `2.98×–4.44×` vs. default `ParserRuleContext` (`treeOn`), and attaching lossless trivia on demand at `8 B / syntax-token`.
* **`-green-cst` (`GreenCst` / `RedNode` / `RedCursor`, `@since 4.13.2.25`, `4.13.2.25-SNAPSHOT`)** provides opt-in lossless incremental parsing for IDE/LSP formatters and refactoring tools.
* **`-gen-ast` / `-ast-spec` (`@since 4.13.2.25`, `4.13.2.25-SNAPSHOT`)** generates immutable typed `<Grammar>Ast.java` hierarchies and iterative stack-safe `<Grammar>AstProjector.java` converters directly from either `ParserRuleContext` or `FlatCst` without hand-writing listener/visitor boilerplate.
* **`options { baseContext=otherRule; }`** lets syntactic rule variants share a single `ParserRuleContext` class so translator/lowering logic does not duplicate context types.
* **`parser.setBuildParseTree(false)`** remains available for streaming, action-driven translation where no tree is needed.

---

## Decoupling input walking from output generation

Rather than emitting target output directly from grammar actions, walk the parse tree with a [listener or visitor](../listeners.md) (optionally attaching node annotations with `ParseTreeProperty<V>`) to construct an intermediate output model, and then render that model with a template engine such as [StringTemplate](https://www.stringtemplate.org/).

Decoupling input traversal from output generation is especially valuable when the target format reorders information relative to the input (for example, emitting forward declarations before bodies).

* **Interpreter-based translation:** When using `ParserInterpreter` or `MSLLParserInterpreter`, [`PureSemanticSpec<V>`](../interpreters.md#post-parse-evaluation-with-puresemanticspecv) lets you reduce parse trees bottom-up into your internal model post-parse without generating listener classes.
* **Source-to-source rewriting (`TokenStreamRewriter`):** Keep whitespace and comments via `-> channel(HIDDEN)` and keep `CommonTokenStream.setDiscardOffChannelTokens(false)` (the default) so formatting tokens remain intact for rewriting.