# Wildcard Operator and Nongreedy Subrules

Standard EBNF subrules—`(...)?`, `(...)*`, and `(...)+`—are **greedy**: they consume as much input as possible. When a loop contains the wildcard `.` (such as `.*`), greedy matching can consume until the end of the input. Adding a trailing `?` makes any quantifier **nongreedy** (`??`, `*?`, `+?`), matching the shortest sequence that allows the enclosing rule to succeed. Nongreedy subrules are supported in both lexer and parser rules (most commonly in lexers).

---

## Nongreedy Lexer Subrules

A classic C-style block comment matches characters until the first `*/`:

```antlr
COMMENT : '/*' .*? '*/' -> skip ;
```

Matching double-quoted strings with `\"` escapes:

```antlr
grammar Nongreedy;
s      : STRING+ ;
STRING : '"' ( '\\"' | . )*? '"' ;
WS     : [ \r\t\n]+ -> skip ;
```

```text
$ antlr4 Nongreedy.g4
$ javac Nongreedy*.java
$ grun Nongreedy s -tokens
"quote:\""
^D
[@0,0:9='"quote:\""',<1>,1:0]
[@1,11:10='<EOF>',<-1>,2:0]
```

### Lexer Matching Rules with Nongreedy Subrules

Use nongreedy subrules sparingly because they change how the lexer resolves matches:

1. **Longest match first:** The lexer prefers the token rule matching the most input characters:
   ```antlr
   INT   : [0-9]+ ;
   DOT   : '.' ;
   FLOAT : [0-9]+ '.' ; // input '34.' matches FLOAT, not INT then DOT
   ```
2. **First rule wins on ties:** If multiple rules match the same length, the earlier rule in the grammar wins:
   ```antlr
   DOC : '/**' .*? '*/' ; // wins over CMT for '/** foo */'
   CMT : '/*' .*? '*/' ;
   ```
3. **Shortest match for nongreedy loops:** A nongreedy subrule matches the fewest characters that still allow the enclosing lexer rule to succeed:
   ```antlr
   STRING : '<<' ~'\n'*? '>>' ; // input '<<foo>>>>' matches STRING ('<<foo>>') then END ('>>')
   END    : '>>' ;
   ```
4. **First-match-wins after crossing a nongreedy loop:** Once a lexer rule passes through a nongreedy subrule, subsequent choices inside that rule use first-match-wins rather than longest-match. For example, in `.*? ('a' | 'ab')`, the `'ab'` alternative is unreachable dead code because `'a'` succeeds immediately on `'a'`.

*(Fork note: remember that this fork's `LexerATNSimulator`, `CodePointLexerRunner`, `FlatLexerTable`, and [`4.13.2.25-SNAPSHOT`] `FlatLexerByteScanner`, `FlatLexerLineBreakWalker`, and lazy `LineIndex` treat standalone bare `\r` as a line break when `.` or negated sets span line endings; see [lexer-rules.md](lexer-rules.md#line-ending-handling-bare-r-support).)*

### Avoiding Accidental Matches Inside Wildcards

Compare three ways to match delimited blocks containing strings:

```antlr
lexer grammar Actions;

ACTION1 : '{' ( STRING | . )*? '}' ;      // allows unterminated strings like {"foo}
ACTION2 : '[' ( STRING | ~'"' )*? ']' ;   // rejects ["foo] using nongreedy *?
ACTION3 : '<' ( STRING | ~[">] )* '>' ;   // rejects <"foo> with an explicit greedy *
STRING  : '"' ( '\\"' | . )*? '"' ;
WS      : [ \r\t\n]+ -> skip ;
```

* `ACTION1` accepts `{"foo}` because `.` consumes the unmatched `"` instead of entering `STRING`.
* `ACTION2` excludes `"` with `~'"'`, relying on nongreedy `*?` to exit upon `']'`.
* `ACTION3` excludes both `"` and `>` explicitly (`~[">]`), allowing a fast greedy loop with no nongreedy decision at all.

```text
$ antlr4 Actions.g4
$ javac Actions*.java
$ grun Actions tokens -tokens
{"foo}
^D
[@0,0:5='{"foo}',<1>,1:0]
[@1,7:6='<EOF>',<-1>,2:0]

$ grun Actions tokens -tokens
["foo]
^D
line 1:0 token recognition error at: '["foo]\n'
[@0,7:6='<EOF>',<-1>,2:0]

$ grun Actions tokens -tokens
<"foo>
^D
line 1:0 token recognition error at: '<"foo>\n'
[@0,7:6='<EOF>',<-1>,2:0]
```

---

## Nongreedy Parser Subrules (Fuzzy Parsing)

In parser rules, nongreedy subrules and `.` enable **fuzzy parsing**—extracting specific constructs from a source file without specifying the entire language grammar. Unlike lexers, ANTLR parsers always make globally sound decisions: a nongreedy parser subrule consumes the shortest token sequence that still permits the remainder of the valid input to parse. *(Note: nongreedy parser decisions intentionally bypass static LL(1) lookahead in both tool-time `AnalysisPipeline` and runtime `StaticLL1Analyzer`, skipping `ATN.ll1Table` and `ATN.precedenceLL1` seeding.)*

Extracting `public static final int` declarations from a Java file:

```antlr
grammar FuzzyJava;

/** Match anything between constant declarations */
file : .*? (constant .*?)+ ;

/** Faster greedy alternative (emits warning(131): EXPECTED_NON_GREEDY_WILDCARD_BLOCK) */
altfile : (constant | .)* ;

constant
    : 'public' 'static' 'final' 'int' Identifier
      { System.out.println("constant: " + $Identifier.text); }
    ;

Identifier : [a-zA-Z_$] [a-zA-Z_$0-9]* ;
OTHER      : . -> skip ;
```

*(A production fuzzy grammar should also match string/char literals and comments in the lexer so keywords inside strings or comments are not mistaken for declarations.)*

Given `C.java`:

```java
import java.util.*;
public class C {
    public static final int A = 1;
    public static final int B = 1;
    public void foo() { }
    public static final int C = 1;
}
```

```text
$ antlr4 FuzzyJava.g4
$ javac FuzzyJava*.java
$ grun FuzzyJava file C.java
constant: A
constant: B
constant: C
```

### Island Grammars & Nested Constructs

Matching top-level class skeletons while skipping unrecognized class-body tokens:

```java
class A {
    String name = "parrt";
}

class B {
    int x;
    int getDubX() {
        return 2 * x;
    }
}
```

```antlr
grammar Island;
file   : clazz* ;
clazz  : 'class' ID '{' ignore '}' ;
ignore : (method | .)*? ;
method : type ID '()' block ;
type   : 'int' | 'void' ;
block  : '{' (block | .)*? '}' ;
ID     : [a-zA-Z] [a-zA-Z0-9]* ;
WS     : [ \r\t\n]+ -> skip ;
ANY    : . ;
```

<img src="images/nonnested-fuzzy.png" width="450" alt="Non-nested fuzzy parse tree">

Adding `clazz` to `ignore` handles nested classes automatically, even with arbitrary unrecognized tokens inside:

```java
class A {
    String name = "parrt";
    class Nested {
        any arbitrary text we want in here { }}}}}}
    }
}

class B {
    int x;
    int getDubX() {
        return 2 * x;
    }
}
```

```antlr
grammar Island;
file   : clazz* ;
clazz  : 'class' ID '{' ignore '}' ;
ignore : (method | clazz | .)*? ; // add clazz alternative for nested classes
method : type ID '()' block ;
type   : 'int' | 'void' ;
block  : '{' (block | .)*? '}' ;
ID     : [a-zA-Z] [a-zA-Z0-9]* ;
WS     : [ \r\t\n]+ -> skip ;
ANY    : . ;
```

<img src="images/nested-fuzzy.png" width="600" alt="Nested fuzzy parse tree">