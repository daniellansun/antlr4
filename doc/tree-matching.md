# Parse Tree Matching and XPath

While [listeners and visitors](listeners.md) operate node by node, **parse-tree patterns** and **XPath** let you query concrete syntax subtrees directly—for example, locating every initialized local variable declaration nested inside a method body (`int <Identifier> = <expression>;`) without writing boilerplate traversal code.

Because ANTLR 4 builds concrete parse trees rather than stripped ASTs, patterns use the exact concrete syntax of your grammar.

---

## Parse Tree Patterns

A parse-tree pattern combines concrete grammar syntax with `<tag>` placeholders referencing token or rule names:

```text
<ID> = <expr>;
```

Compile a pattern against the rule it conforms to using `parser.compileParseTreePattern(pattern, ruleIndex)`, then test any subtree `t`:

```java
ParseTree t = ...; // assume t is a statement
ParseTreePattern p = parser.compileParseTreePattern("<ID> = <expr>;", MyParser.RULE_statement);
ParseTreeMatch m = p.match(t);
if (m.succeeded()) {
    ParseTree idNode = m.get("ID");
    String idText = idNode.getText();
}
```

Patterns can also match literal expressions:

```java
ParseTree t = ...; // assume t is an expression
ParseTreePattern p = parser.compileParseTreePattern("<ID> + 0", MyParser.RULE_expr);
ParseTreeMatch m = p.match(t);
```

To customize the tag delimiters (for example, when `<` and `>` appear frequently in the target language), instantiate `ParseTreePatternMatcher` with a dedicated `Lexer` instance and your `parser`, then call `setDelimiters`:

```java
ParseTreePatternMatcher matcher = new ParseTreePatternMatcher(new MyLexer(null), parser);
matcher.setDelimiters("<<", ">>", "$"); // '$' escapes literal delimiters
ParseTreePattern p = matcher.compile("<<ID>> = <<expr>> $<< 1;", MyParser.RULE_statement);
```

> **Important caveats for `ParseTreePatternMatcher`:**
> * **Do not share a live parser's lexer before parsing completes:** `parser.compileParseTreePattern(pattern, ruleIndex)` borrows `parser.getInputStream().getTokenSource()` and calls `lexer.setInputStream(...)` while tokenizing the pattern. Always compile patterns *after* parsing finishes (or after `tokens.fill()`), or pass a dedicated `new MyLexer(null)` via `parser.compileParseTreePattern(pattern, ruleIndex, new MyLexer(null))` / `new ParseTreePatternMatcher(new MyLexer(null), parser)`.
> * **Generated parsers only:** `ParseTreePatternMatcher.compile` requires `parser.getSerializedATN()`, which `ParserInterpreter` does not provide (`UnsupportedOperationException`). Use `XPath` when querying trees built by `ParserInterpreter`.

### Pattern Labels

`ParseTreeMatch` records the subtrees matched against every tag so you can extract them via `get(label)` or `getAll(label)`:

* **`get(String label)`** returns a `ParseTree` node (or `null` if unmatched). If multiple tags match the same `label`, `get(label)` returns the **last** matching node in the list (`parseTrees.get(parseTrees.size() - 1)`).
* **`getAll(String label)`** returns `List<ParseTree>` containing every node matched for `label`.

You can also assign custom labels (`<label:ruleOrToken>`). If `foo` is the name of a rule or token, `getAll("foo")` includes matches from `<foo:anyRuleOrToken>`, `<anyLabel:foo>`, and `<foo>`.

### Building Partial Parse Trees

Call `ParseTreePattern.getPatternTree()` to inspect or reuse the compiled parse tree for a partial input fragment.

See [`TestParseTreeMatcher.java`](../tool/test/org/antlr/v4/test/tool/TestParseTreeMatcher.java).

---

## Using XPath to Select Parse Tree Nodes

`XPath.findAll(tree, xpath, parser)` selects subtrees matching a path expression (note: whitespace is not permitted inside XPath strings, and root-level `'literal'` or `!X` requires a leading `/` or `//`).

| Syntax | Description |
| --- | --- |
| `nodename` | Matches rule or token nodes named `nodename`. |
| `'literal'` | Matches terminal nodes whose literal token is registered in the parser's vocabulary (e.g., `'return'`, `';'`). |
| `*` | Wildcard matching any node (rule or token). |
| `/` | Child axis / root anchor (`/X` and `X` both match at the root of `tree`). |
| `//` | Descendant-or-self axis matching any node anywhere below (e.g., `//ID`). |
| `!` | Same-kind child negation after `/`: `/!TOKEN` or `/!'lit'` matches any **other token (`TerminalNode`) child**; `/!rule` matches any **other rule (`ParserRuleContext`) child**; `/!*` and `//!*` match nothing. *(Note: `//!TOKEN` and `//!rule` do **not** invert—`XPathTokenAnywhereElement` and `XPathRuleAnywhereElement` ignore `!`.)* |

Examples:

```text
/prog/func                -> all func children of root prog
/prog/*                   -> all direct children of root prog
/*/func                   -> all func children of any root node
//ID                      -> all ID token nodes anywhere in tree
//expr/primary/ID         -> all ID children of primary under any expr
//body//ID                -> all ID descendants under any body
//'return'                -> all 'return' literal nodes in tree
//stat/';'                -> all ';' literal children of any stat
//expr/primary/!ID        -> any token child other than ID under primary under any expr
//expr/!primary           -> any rule child other than primary under any expr
/!*                       -> empty set (matches nothing at root)
//!*                      -> empty set (matches nothing anywhere)
```

Iterate over matches with `XPath.findAll`:

```java
List<String> nodes = new ArrayList<String>();
for (ParseTree t : XPath.findAll(tree, xpath, parser)) {
    if (t instanceof RuleContext) {
        RuleContext r = (RuleContext) t;
        nodes.add(parser.getRuleNames()[r.getRuleIndex()]);
    }
    else {
        TerminalNode token = (TerminalNode) t;
        nodes.add(token.getText());
    }
}
```

---

## Combining XPath and Parse Tree Patterns

Use `ParseTreePattern.findAll(tree, xpath)` to locate candidate roots with XPath and filter them with a concrete syntax pattern in one call:

```java
// Assuming JavaLexer / JavaParser:
ParserRuleContext tree = parser.compilationUnit();
String xpath = "//blockStatement/*";
String treePattern = "int <Identifier> = <expression>;";
ParseTreePattern p = parser.compileParseTreePattern(
    treePattern,
    JavaParser.RULE_localVariableDeclarationStatement);
List<ParseTreeMatch> matches = p.findAll(tree, xpath);
System.out.println(matches);
```

> **Fork note:** Both `ParseTreePatternMatcher` and `XPath` operate transparently over this fork's `SmallChildList` child storage (which unified `4.13.2.23`'s `LazyTerminalChildList` into in-place lazy `TerminalNodeImpl` materialization in `4.13.2.24`), and `XPath.split` uses zero-copy `CharStreams.fromString(...)`. On `4.13.2.25-SNAPSHOT`, grammars opting into `-flat-cst` or `-green-cst` can traverse CSTs directly via zero-allocation `FlatCstCursor` or `RedCursor` (or materialize standard `ParserRuleContext` trees from `FlatCst` via `FlatCst.materializeParseTree()` when interoperating with `XPath` or `ParseTreePatternMatcher`).

See [`TestXPath.java`](../tool/test/org/antlr/v4/test/tool/TestXPath.java).
