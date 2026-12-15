# Parse Trees

## How do I get the input text for a parse-tree subtree?

`ParseTree.getText()` concatenates the text of all on-channel leaf nodes (omitting skipped or hidden-channel whitespace and comments):

```java
String compact = mySubTree.getText();
```

To recover the original text including hidden-channel whitespace and comments, call `TokenStream.getText(RuleContext)`:

```java
String fullText = mytokens.getText(mySubTree);
```

> **Caveat:** `mytokens.getText(mySubTree)` includes whitespace and comments only when the lexer preserves them via `-> channel(HIDDEN)` **and** `CommonTokenStream.setDiscardOffChannelTokens(true)` is **not** enabled. If your lexer uses `-> skip` or discards off-channel tokens, slice the underlying `CharStream` directly using `mySubTree.getStart().getStartIndex()` and `mySubTree.getStop().getStopIndex()` (in this fork, `CodePointCharStream.getText(int start, int stop)` avoids allocating an `Interval`).

---

<a id="what-if-i-need-asts-not-parse-trees-for-a-compiler-for-example"></a>

## What if I need ASTs instead of parse trees?

Build your compiler's AST or [LLVM-style SSA IR](https://llvm.org/docs/LangRef.html) by walking the ANTLR parse tree with a [listener or visitor](../listeners.md). Alternatively, disable parse-tree construction (`parser.setBuildParseTree(false)`) and build structures from embedded actions. Note that calling `parser.setTrimParseTree(true)` internally registers `TrimToSizeListener.INSTANCE` via `addParseListener(...)`, which makes `_parseListeners != null` and therefore disables `LazyTerminalChildList` (causing eager `TerminalNodeImpl` creation on every token); enable it only when long-term tree retention outweighs eager terminal allocation.

### Low-Overhead Parse Trees in This Fork

This optimized fork substantially reduces parse-tree memory footprint without changing the standard `ParserRuleContext` API:

* **24-byte `SmallChildList` & 32-byte `LazyTerminalChildList`:** `ParserRuleContext.children` stores 1–2 children inline with zero backing array (vs. 56 B minimum for `ArrayList`: a 24 B `ArrayList` instance plus a 32 B `Object[4]` for `CHILDREN_INITIAL_CAPACITY = 4`) and stores matched terminal leaves as raw `Token` references, lazily materializing `TerminalNodeImpl` wrappers only upon first access (preserving `List<ParseTree>` semantics, object identity, and `getParent()`).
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
