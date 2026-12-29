# Sonar rules no local build shows

> Part of the [land-spec skill](../SKILL.md). Sonar reports these on new code, which includes renamed lines and every
> file the pull request touches.

- `java:S5778`, a lambda of `assertThrows` with more than one call that can throw: build the arguments before
  the lambda, so that it holds the one call.
- `java:S3776`, cognitive complexity, and `java:S1141`, a `try` within a `try`: give the part a method of its
  own.
- `java:S107`, more than seven parameters: give those that belong together a record.
- `java:S1845`, two members whose names differ in case only, such as a constant `ID` beside a component `id`.
- `java:S2583`, of the type bug, a null check on a value whose type says it is never null: read a value that
  comes from outside the module through a function typed `@Nullable`.
- `java:S8491`, a Javadoc comment with no declaration below it, which a method or a constant inserted between a
  comment and its declaration leaves.
- `java:S1192`, a string literal repeated in one file: give it a constant.
- `java:S4144`, two methods with the same body, also two parameterized tests that differ in their values only:
  make them one test, or give each the shape its case needs.
- `java:S9068`, `@Singleton` on a bean or a producer: use `@ApplicationScoped`, or, where the type takes no
  client proxy (a record, a final class) or must exist at start, keep `@Singleton` and give the reason in a `//`
  comment on the line above the annotation.
- `java:S5738`, a use of an API that is deprecated for removal, as `io.quarkus.arc.DefaultBean` is: move to its
  replacement.
- `java:S5998`, of the type bug, a regular expression that repeats a group: check the form with a character class
  and plain string tests.
- `java:S6916`, an `if` inside a `case` of a `switch`: a guard (`case … when`), or the conditions without a
  `switch`.
- `java:S1130`, a `throws` clause for an exception the method cannot throw, as `throws Exception` on a test:
  remove it.
- `java:S2637`, of the type bug, a `@Nullable` value that reaches a non-null type, also through `Optional.map`
  over a nullable accessor or an accessor read twice: read it once into a local variable and branch on that.
- `java:S4449`, a value that can be null passed to a parameter that is not `@Nullable`: check the value before,
  or declare `@Nullable` where null is meant.
- `java:S6213`, a lambda parameter or local variable named `record` or another restricted identifier: rename it.
- `java:S1871`, two branches of an `if` or a `switch` with the same body: join their conditions.
- `java:S6126`, a concatenated string of several lines: write a text block.
- `java:S6885`, `Math.max` around `Math.min`: use `Math.clamp`. Its first parameter is a `long`, so an `int`
  subtraction passed there is `java:S2184`, of the type bug: cast one operand,
  `Math.clamp((long) a - b, low, high)`.
- `java:S135`, more than one `break` or `continue` in a loop: give the body a method of its own that answers
  whether to go on.
- `java:S3457`, a `\n` in a format string: where the text needs `\n` on every platform, join the lines
  (`String.join("\n", …)`) instead of formatting them.
- `java:S8786`, a regular expression that backtracks, such as `\s*(.*)`, where both parts match the same
  characters: drop the first and strip the group in code.
- `java:S1117`, a local variable with the name of a field: rename the variable.
- `java:S127`, a loop counter changed in the body of its `for`: use a `while` loop.
- `java:S1643`, a string put together with `+=` in a loop: use a `StringBuilder` or a joining collector.
- `java:S2677`, a `read` whose result is not used: use the result.
- `java:S2692`, `indexOf(…) > 0`, which leaves out a match at the start: compare with `>= 0` or `== -1`, or say
  with another method that the start is meant to be left out.
- `java:S6218`, of the type bug, a record with an array component: give it a list, or `equals`, `hashCode` and
  `toString` of its own.
- `java:S3077`, of the type bug, a `volatile` field of a type that is no primitive: keep the object in an
  `AtomicReference`, or do without the field.
