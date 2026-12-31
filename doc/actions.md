# Actions and Attributes

Embedded actions are target-language code blocks enclosed in `{ ... }` inside a grammar rule. ANTLR executes each action at the exact point where it appears in an alternative:

```antlr
decl : type ID ';' { System.out.println("found a decl"); } ;
type : 'int' | 'float' ;
```

Actions commonly read attributes from preceding tokens and rule references:

```antlr
decl : type ID ';'
       { System.out.println("var " + $ID.text + ":" + $type.text + ";"); }
     | t=ID id=ID ';'
       { System.out.println("var " + $id.text + ":" + $t.text + ";"); }
     ;
```

> **Tip:** To keep grammars target-independent and reusable, prefer [Parse Tree Listeners](listeners.md) or visitors over embedded actions. When using `ParserInterpreter` or `MSLLParserInterpreter`, see [`PureSemanticSpec<V>`](interpreters.md#post-parse-evaluation-with-puresemanticspecv) for pure post-parse bottom-up evaluation. Also note that placing an embedded action before a semantic predicate inside a multi-alternative parser decision prevents ALL(\*) prediction from consulting that predicate (flagged by fork **Warning `206`**; see [predicates.md](predicates.md#finding-visible-predicates-and-fork-warning-206)), and on `4.13.2.25-SNAPSHOT` opt-in `-perf-lint` adds `ActionPredicatePurityLint` (`PL108` for innermost non-LL(1) conflicting arms calling callee rules with post-token/post-action predicates; `PL109` for action-mutated semantic predicates and conservative `Parser.parseTwoStage()` / SLL DFA invariance hazards); while `-flat-cst` broadens support to context-free actions and hybrid islands (`FlatCstBroadEligibilityHelper`), opt-in incremental `-green-cst` requires action-free pure rules.

---

## Token Attributes

Every matched token exposes predefined, read-only attributes accessible via `$label.attr` (or `$TOKEN.attr` when `TOKEN` appears only once in the alternative):

```antlr
r : INT { int x = $INT.line; }
    ( ID { if ($INT.line == $ID.line) ...; } )?
    a=FLOAT b=FLOAT { if ($a.line == $b.line) ...; }
  ;
```

* Tokens in distinct alternatives do not conflict, so `$ID` may be used directly in each alternative.
* String literals require a label: `stat : r='return' expr ';' { System.out.println("line=" + $r.line); } ;`.
* Bare `$T` or `$L` evaluates to the `Token` object itself (useful for null checks on optional elements such as `if ($el != null)`), and `$ll` evaluates to `List<Token>` for list labels (`ll+=INT`).

| Attribute | Type | Description |
| --- | --- | --- |
| `text` | `String` | Matched token text (`getText()`). Example: `$ID.text`. |
| `type` | `int` | Token type integer (`getType()`; positive for normal tokens, `-1` for `Token.EOF`). Example: `$ID.type`. |
| `line` | `int` | 1-based line number (`getLine()`). Example: `$ID.line`. |
| `pos` | `int` | 0-based character offset within the line (`getCharPositionInLine()`). Example: `$ID.pos`. |
| `index` | `int` | 0-based index in the token stream (`getTokenIndex()`). Example: `$ID.index`. |
| `channel` | `int` | Token channel (`getChannel()`; `Token.DEFAULT_CHANNEL = 0`, `Token.HIDDEN_CHANNEL = 1`). *(Fork note: callers not inspecting hidden tokens can opt into `CommonTokenStream.setDiscardOffChannelTokens(true)`.)* |
| `int` | `int` | Integer parsed from token text (`Integer.valueOf(text)`). Example: `$INT.int`. |

---

## Parser Rule Attributes

Actions can inspect read-only attributes of any **preceding** rule reference using `$r.attr` or `$label.attr`:

```antlr
returnStat : 'return' expr   { System.out.println("matched " + $expr.text); } ;
returnStat : 'return' e=expr { System.out.println("matched " + $e.text); } ;
```

Use `$attr` without a rule prefix to access the **currently executing** rule's attribute:

```antlr
returnStat : 'return' expr { System.out.println("first token " + $start.getText()); } ;
```

> **Important:** Unlike tokens, bare `$r` or `$rl` **without** `.attr` is a compile-time error (`error(67): missing attribute access on rule reference '<rule>' in '<expr>'`). Always write `$r.ctx` or `$rl.ctx` to obtain the `RContext` (`ParserRuleContext`) object. List labels `$rll` (from `rll+=r`) evaluate directly to `List<RContext>`.

| Attribute | Type | Description |
| --- | --- | --- |
| `text` | `String` | Complete text matched by the rule (or from the start of the current rule up to this action), including hidden-channel tokens unless off-channel tokens were skipped or discarded. |
| `start` | `Token` | First on-channel token matched by the rule (or the lookahead token at rule entry if the rule matched empty). Available in any action within the rule. |
| `stop` | `Token` | Last on-channel token matched by the rule. For the current rule, populated immediately before `@after` (and therefore `null` inside `finally` if the rule has no `@after` or exited via an exception; `exitRule()` sets `stop` after `finally` runs). |
| `ctx` | `ParserRuleContext` | Rule context object for the invocation (e.g., `$ctx.start` is equivalent to `$start`). |
| `parser` | `Parser` | The enclosing parser instance (`this`). Example: `$parser` or `$r.parser`. |

For rule-level named actions (`@init`, `@after`, plus this fork's `@version{N}`, `@leftfactor{ruleName}`, and `@since 4.13.2.25` `@inline` on parameterized template rules), see [Parser Rules](parser-rules.md#rule-level-named-actions-and-fork-annotations). For grammar-level `@header` and `@members`, see [Grammar Structure](grammars.md#actions-at-the-grammar-level).

---

## Dynamically-Scoped Attributes

Unlike Java's lexical scoping, ANTLR actions can access attributes of an enclosing **invoking rule** on the current call stack via `$r::x`, where `r` is an invoking rule name and `x` is a parameter, return value, or local variable declared in `r`. It is your responsibility to ensure `r` is active on the call stack when `$r::x` is evaluated:

```antlr
grammar DynScope;

prog : block ;

block
locals [
    List<String> symbols = new ArrayList<String>()
]
    : '{' decl* stat+ '}'
      { System.out.println("symbols=" + $symbols); }
    ;

decl : 'int' ID { $block::symbols.add($ID.text); } ';' ;

stat : ID '=' INT ';'
       {
           if (!$block::symbols.contains($ID.text)) {
               System.err.println("undefined variable: " + $ID.text);
           }
       }
     | block
     ;

ID  : [a-z]+ ;
INT : [0-9]+ ;
WS  : [ \t\r\n]+ -> skip ;
```

```text
$ antlr4 DynScope.g4
$ javac DynScope*.java
$ grun DynScope prog
{
    int i;
    i = 0;
    j = 3;
}
^D
undefined variable: j
symbols=[i]
```

Because `symbols` is declared in `block`'s `locals [...]`, each nested `block` invocation receives its own copy—`$block::symbols` always resolves to the most recently invoked `block` context. To walk further up the invocation chain, start from `$ctx` and traverse `getParent()`.
