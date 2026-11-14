# 01. Tools and languages

This chapter covers what you need before reading any code: what runs the code (the JVM), the two
languages (Java for the engine, Kotlin for the app), the build tool (Gradle), and how the Forge
submodule and our overlay fit in. Chapter 02 then explains Forge itself.

You already program, so this is not a tutorial on programming. It is a map of the Java and
Kotlin features this code actually uses, with real examples from the repository. Features that
do not appear in the code are left out on purpose.

## 1. The JVM

Java and Kotlin source code is compiled into **bytecode**: instructions for an imaginary
computer, the **Java Virtual Machine (JVM)**. A real program, also called the JVM, interprets
that bytecode (and compiles the hot parts to machine code while running). Consequences:

- The same compiled code runs on Windows, Linux, macOS and inside Android Studio's tools. That
  is why `resolver-core` can be tested on Lorenzo's PC and also run on a phone.
- A **JDK** (Java Development Kit) is the compiler plus a JVM plus the standard library. When a
  command complains that `JAVA_HOME` is not set, it cannot find a JDK; `JAVA_HOME` is simply the
  folder of the JDK to use.
- Kotlin compiles to the same bytecode as Java. A Kotlin class can call a Java class and the
  other way round, with no conversion. The app (Kotlin) calls `Resolver.run` and `CardCatalog`
  (Java) directly, as if they were Kotlin.
- **Android does not run bytecode as is.** The build converts it to DEX files with a tool called
  D8, and the phone runs it on the Android Runtime (ART). Some newer Java library methods are not
  on old Android versions, so the app enables "core library desugaring" (a line in
  `android/app/build.gradle.kts`), which supplies replacements. Forge uses some of those methods.
- All modules here are compiled for **Java 17 bytecode** (`options.release.set(17)` in the root
  `build.gradle.kts`). That is what Forge targets and what Android's D8 accepts, so no newer
  Java language feature can be used.
- Gradle itself also needs a JDK to run. Gradle 8.14 (the wrapper's version) runs on Java 17
  up to 24 and cannot run on Java 25. If `./gradlew` fails on startup, point `JAVA_HOME` at a
  JDK 21.

## 2. Java, as used in `resolver-core`

The engine is plain Java 17 in `resolver-core/` and `resolver-cli/`. Features, in the order you
will meet them.

### Packages, imports, files

One public class per file, and the file name is the class name. The first line `package
stackresolver.core.engine;` must match the folder path. `import forge.game.Game;` makes the
short name `Game` available; the packages starting with `forge.` come from Forge, those starting
with `stackresolver.` are ours, `com.google.gson` is the JSON library.

### `final`, `static`, `private`

`final` on a variable means it is assigned once. This code puts `final` on nearly every local
variable and parameter, so a `final` there is not a hint that anything special is going on. A
`static` method belongs to the class, not to an object: `Resolver.run(json)`. Many classes here
are collections of static methods with a private constructor (`private Names() {}`), which
stops anyone from creating an object that has no state to hold.

### Records: plain data holders

```java
public record Options(boolean strict, boolean checkTiming, boolean askDecisions, boolean boards) {}
```

(`scenario/Scenario.java`.) A record declares its fields in the header, and Java generates the
constructor, one accessor per field (called `options.strict()`, with no `get`), `equals`,
`hashCode` and `toString`. Records are immutable: no field changes after construction. The whole
parsed scenario is a tree of records: `Scenario` contains `PlayerSpec`, `CardSpec`, `Play`, ....
Kotlin's `data class` (below) is the same idea.

### Enums

`Status` (`scenario/Status.java`) is an enum with a field: each constant (`NEEDS_INPUT`) carries
the text used in the JSON (`"needs_input"`). `Scenario.Verb` is a plain enum with three constants.

### Interfaces, sealed interfaces, pattern matching

```java
public sealed interface Action permits Play, Resolve { String path(); }
```

An interface says what methods an implementation has. **Sealed** means only the listed classes
(`Play` and `Resolve`) may implement it, so the compiler knows all the cases. The code then asks
"which one is it?" with a pattern:

```java
if (a instanceof Scenario.Play p) {        // Resolver.java, in run(Scenario)
    ActionPlayer.play(ctx, p, ...);
} else if (a instanceof Scenario.Resolve r) { ... }
```

`instanceof Scenario.Play p` tests the type and, if it matches, gives the object a new name `p`
of that type in one step.

### `switch` as an expression

```java
return switch (name.toLowerCase(Locale.ROOT)) {       // ScenarioLoader.zoneType
    case "battlefield" -> ZoneType.Battlefield;
    case "hand" -> ZoneType.Hand;
    default -> null;
};
```

The arrow form has no fall-through and produces a value.

### Generics, collections, streams

`List<String>`, `Map<String, Player>`: the angle brackets say what the collection holds. You
will see `List.of(...)` and `Map.of(...)` (immutable collections), `ArrayList`, `LinkedHashMap`
(a map that remembers insertion order, used when output order must be stable). **Streams** are
chains of operations on a collection:

```java
all.stream().filter(sa -> Names.normalize(text(sa)).contains(want)).toList()
```

### Lambdas and method references

`x -> x + 1` is a small anonymous function; `Names::normalize` is a reference to an existing
method. They are used to hand behaviour to another piece of code, for example in `RunContext`'s
constructor: `decisions.setDescriber(this::describe)` tells the `DecisionLog` which method to
call when it needs the name of a card, without `DecisionLog` knowing about `RunContext`.

### Exceptions

Java methods can fail by throwing an exception, which unwinds the call stack until some
`catch` handles it. `ScenarioException` extends `RuntimeException`, an "unchecked" exception:
methods need not declare it. It is how any class deep in the engine says "this scenario is
wrong" (or "this needs more input") and gets all the way back to the catch blocks in
`Resolver.run(Scenario)`, which turn it into a status. `DecisionLog.NeedsInput` is thrown to
stop the whole run at a question.

### Inheritance and `@Override`

`RecordingController extends PlayerControllerAi`: it is a Forge class with some methods replaced.
`@Override` marks a method that replaces one of the parent. Inside, `super.chooseNumber(...)`
calls the parent's version. This is how we reuse Forge's AI for everything we do not want to
decide ourselves (chapter 02, "Player controllers").

### Text blocks

Tests contain multi-line JSON between `"""`. Everything inside is the string, indentation
trimmed.

### Gson

Gson is Google's JSON library. A parsed JSON document is a tree of `JsonObject`, `JsonArray` and
`JsonPrimitive` (all `JsonElement`). `o.get("status").getAsString()` reads a field; `o.addProperty
("status", "resolved")` writes one. The result of `Resolver.run` is a `JsonObject`; the same
class is used on the Kotlin side.

## 3. Kotlin, as used in the app

The Android app (`android/app/`) is Kotlin. Kotlin is a more compact language on the same JVM.
Below are exactly the features the code uses, with examples from
`android/app/src/main/java/stackresolver/app/model/`, which is plain Kotlin with no Android
classes in it (so it is tested on the JVM, against the real engine).

### Variables and types: `val`, `var`

```kotlin
val PLAYERS = listOf("A", "B")                                   // Model.kt:8
```

`val` is assigned once (Java's `final`); `var` can be reassigned. The type comes after the name
(`life: Int`) and is usually inferred. There is no `;` at the end of a line and no `new`:
`Situation()` creates an object.

### Functions

```kotlin
fun other(player: String) = if (player == "A") "B" else "A"      // Model.kt:10
```

`fun name(parameters): ReturnType`. When the body is one expression, `=` replaces the braces and
the return type is inferred. `if` is an expression too, so it can be the value. Parameters can
have defaults and can be passed by name:

```kotlin
fun build(s: Situation, choices: List<JsonElement> = emptyList(), boards: Boolean = true)   // ScenarioJson.kt
ScenarioJson.build(situation, boards = false)
```

### Null safety

In Java any object reference can be `null` and the program crashes when you use one. In Kotlin
the type says whether `null` is allowed: `String` never is, `String?` may be.

```kotlin
val face: String? = null                                          // StackItem, Model.kt
internal fun JsonObject.str(key: String): String? = ...           // RunResult.kt:240
```

You cannot call a method on a `String?` without handling the null:

- `a?.b` ("safe call"): `null` if `a` is `null`, otherwise `a.b`.
- `a ?: b` ("elvis"): `a` if it is not `null`, otherwise `b`. Example in `RunResult.parse`:
  `status = o.str("status") ?: "engine_error"`.
- `a?.let { ... }`: run the block only if `a` is not `null`; inside, `it` is `a`. Example:
  `question = o.getAsJsonObject("question")?.let { Question.parse(it) }`.
- `x!!` means "I promise it is not null" and crashes if wrong. It is avoided in this code.

When Kotlin calls a Java method (Forge or `resolver-core`) the result may or may not be null and
Kotlin cannot tell, so it lets you treat it as either. Be careful there.

### Data classes and `copy`

```kotlin
data class StackItem(
    val uid: Long,
    val card: String,
    val kind: String,
    ...
    val targets: List<List<String>> = emptyList(),
    val cast: Boolean = false,
    val source: String? = null,
)                                                                   // Model.kt:27
```

A `data class` is Kotlin's record: construction, `equals`, `toString` and **`copy`** come for
free. The model is built on immutable values: instead of changing an object you make a modified
copy.

```kotlin
fun push(make: (uid: Long) -> StackItem): Situation {               // Model.kt:107
    val item = make(nextUid)
    return copy(stack = listOf(item) + stack, nextUid = nextUid + 1)
}
```

`copy(stack = ..., nextUid = ...)` returns a new `Situation` that is identical except for the
two named fields. `listOf(item) + stack` builds a new list (the item first, then the old ones);
nothing is modified in place. Why this matters for the app: Compose (chapter 04) notices that
the state changed because a new object appeared, not because a field was edited.

### Properties with a getter

```kotlin
val id: String get() = "s$uid"                                      // StackItem, Model.kt:46
val isSpell: Boolean get() = kind == "spell"
```

A property computed on each access. `"s$uid"` is a **string template**: `$uid` is replaced by
the value (`${expression}` for anything longer).

### Lambdas and the `it` shorthand

```kotlin
fun item(uid: Long): StackItem? = stack.firstOrNull { it.uid == uid }
```

`{ it.uid == uid }` is a lambda (a small function). When it has one parameter, that parameter is
called `it`. Functions that take a lambda as last argument let you write it after the
parentheses. The collection functions used throughout: `map`, `filter`, `firstOrNull` (the first
match or `null`), `any`, `all`, `none`, `flatMap`, `sortedBy`, `take`, `drop`, `associate`.
Lists and maps are immutable by default; `+` builds a new one (`life + (player to value)`).

`typealias Engine = (JsonObject) -> JsonObject` (`Resolution.kt:8`) names a function type: "a
function taking a scenario and returning a result". The model does not know how the engine runs
(on which thread); it receives the function.

### Extension functions

You can add a method to a class you do not own:

```kotlin
internal fun JsonObject.str(key: String): String? =
    get(key)?.takeIf { !it.isJsonNull }?.let { ... }                // RunResult.kt:240
```

After this, `o.str("status")` works on any Gson `JsonObject`, as if it were a method of that
class. Inside, `this` is the object (`get(key)` means `this.get(key)`). It is only a
convenience: the compiler turns it into a static helper.

### `when`

```kotlin
val stack: List<StackObject>
    get() = when {
        asking -> result.stackNow
        shown == 0 -> result.stackBefore
        else -> result.steps[shown - 1].stackAfter
    }                                                               // Resolution.kt:36
```

`when` replaces `switch` and `if/else if` chains and is an expression. With a subject
(`when (item.kind) { "spell" -> ... else -> ... }`, `Editing.kt:14`) it compares to each case.

### `object`, `companion object`

`object Editing { ... }` (`Editing.kt:11`) declares a class with exactly one instance, used as
a namespace for helper functions: `Editing.newItem(...)`. A `companion object` inside a class
holds what Java would make `static`: `RunResult.parse(...)`, `Resolution.start(...)`.

### Sealed interfaces

```kotlin
sealed interface SearchTarget {                                     // AppViewModel.kt:36
    data object Stack : SearchTarget
    data class Board(val player: String, val zone: String = "battlefield") : SearchTarget
}
```

Same idea as the Java sealed interface above: a closed set of cases. A `when (target)` over it
must handle each case, or the compiler complains, so adding a new case shows every place that
needs updating. `EngineHost.State` (`Loading`, `Ready`, `Failed`) is another one.

### Classes and constructors

```kotlin
data class Resolution(val situation: Situation, val choices: List<JsonElement>, ...)
class AppViewModel(app: Application) : AndroidViewModel(app) { ... }
```

The primary constructor is in the class header; `val`/`var` in it also declares the property.
`: Parent(args)` is `extends`/`implements`. Classes are closed (`final`) unless marked `open`.
`private set` on a `var` means "readable from outside, writable only inside".

### Other things you will see

- `by mutableStateOf(...)` and `remember { ... }`: Compose, explained in chapter 04.
- `suspend fun` and `withContext(...)`: coroutines, chapter 04.
- `x to y` makes a pair; `(key, value) ->` in a lambda takes a pair apart (destructuring).
- Trailing commas in argument lists are allowed and used.
- `internal` means visible within the module; `private` within the file or class.

### Java and Kotlin side by side

| Java (`resolver-core`) | Kotlin (`android/app`) |
|---|---|
| `final String s = "x";` | `val s = "x"` |
| `String s = null;` (anything may be null) | `val s: String? = null` (null only where declared) |
| `record P(int a, int b) {}` | `data class P(val a: Int, val b: Int)` |
| changing a record: write a new one by hand | `p.copy(a = 3)` |
| `x != null ? x : y` | `x ?: y` |
| `switch (k) { case "a" -> ...; default -> ... }` | `when (k) { "a" -> ...; else -> ... }` |
| `list.stream().filter(f).toList()` | `list.filter(f)` |
| `sealed interface I permits A, B` | `sealed interface I` with `A`, `B` declared inside or next to it |
| `static` methods in a class | top-level functions, `object`, or `companion object` |
| `a instanceof Foo f` | `a is Foo` (then `a` is already a `Foo`) |
| `System.out.println(x)` | `println(x)` |

## 4. Gradle

**Gradle** is the build tool: it knows what depends on what, compiles only what changed, runs the
tests and packages the app. You never run `javac` yourself; you run `./gradlew <task>`
(`gradlew.bat` on Windows outside Git Bash). The `gradlew` script is the **wrapper**: it
downloads the exact Gradle version named in `gradle/wrapper/gradle-wrapper.properties` (8.14.3)
the first time, so everybody builds with the same one.

### Modules (projects)

`settings.gradle.kts` lists the modules, each a folder with its own `build.gradle.kts`:

| Module | Folder | What it builds |
|---|---|---|
| `:forge-engine` | `forge-engine/` | Forge's `forge-core`, `forge-game`, `forge-ai`, compiled from the submodule plus the overlay |
| `:resolver-core` | `resolver-core/` | the engine wrapper (Java library) and its tests |
| `:resolver-cli` | `resolver-cli/` | the command line program |
| `:app` | `android/app/` | the Android app (`projectDir` is redirected in `settings.gradle.kts`) |

A task is addressed as `:module:task`: `:resolver-core:test` runs the tests of that module.

### `build.gradle.kts`

The files are Kotlin code (hence `.kts`) in a small configuration language. The parts you meet:

- `plugins { ... }`: what the module is. `java-library` (a Java library other modules can use),
  `application` (a Java program with a main class, in `resolver-cli`), the Android and Kotlin
  plugins (in the app). Plugins add tasks (`compileJava`, `test`, `installRelease`, ...).
- `dependencies { ... }`: what the module needs. `implementation(project(":resolver-core"))` means
  "this module uses that one". `api(...)` is the same but also exposes it to modules that use this
  one: `resolver-core` says `api(project(":forge-engine"))` and `api(gson)`, so the app can use
  Forge and Gson classes through `resolver-core` without listing them again. Libraries are written
  as `"group:name:version"` and downloaded from Maven Central or Google's repository.
- `tasks.test { ... }`: configures a task. `resolver-core`'s tests run with TestNG and receive two
  system properties, `forge.res` (Forge's resource folder, with the card scripts) and
  `stackresolver.scenarios` (our `scenarios/` folder). The tests read them with
  `System.getProperty`.
- The root `build.gradle.kts` sets Java 17 for every Java module (`subprojects { ... }`) and tells
  the IDE to ignore the parts of the Forge submodule we do not compile.

### What the three non-trivial builds do

- **`forge-engine`** has no source files of its own. Its source folders are
  `forge/forge-core/src/main/java`, `forge/forge-game/src/main/java`, `forge/forge-ai/src/main/java`
  and `forge-engine/overlay/java`. Files of the submodule with the same package path as an
  overlay file are excluded, so the overlay version replaces them (section 5). Its dependency list
  copies those of Forge's own Maven `pom.xml` files (Guava, Apache Commons, a few more).
- **`resolver-cli`** applies `application` with `stackresolver.cli.Main`. `./gradlew
  :resolver-cli:run --args="resolve scenarios/01-pyromancer-bolt-counterspell.json --text"` runs it
  from the repository root. Its run task ignores a non-zero exit code: "not resolved" is a
  normal outcome, not a build failure.
- **`:app`** compiles the Kotlin, and also builds an asset: a zip of the Forge resources (card
  scripts zipped, editions, AI profiles, lists) packed into the APK. The card scripts are
  34,000 text files, so the build also runs `CardNameIndexTool` (a class of `resolver-core`) to
  write a name index that the app reads at startup. Built-in examples are the golden scenarios
  copied into the assets.

### Useful commands

```
./gradlew :resolver-core:test               # the engine's tests, including all golden scenarios
./gradlew :app:testDebugUnitTest            # the app's model against the real engine
./gradlew :resolver-cli:compileJava         # compile only
./gradlew :app:installRelease               # build the release variant and install it on the connected device
./gradlew tasks                             # list the tasks
./gradlew :resolver-core:test --tests "stackresolver.core.GoldenScenariosTest"   # one test class
```

Gradle caches results (`org.gradle.caching=true` in `gradle.properties`) and runs modules in
parallel. The first build is slow (it downloads libraries and compiles Forge's engine); later ones are
incremental. The long-lived background
process that makes this fast is the **Gradle daemon**; if Gradle says it started a new daemon
because another one was busy or incompatible, that is only a one-off delay.

## 5. The Forge submodule and the overlay

`forge/` is a **git submodule**: a separate repository (`Card-Forge/forge`) checked out inside
ours at one fixed commit (`07d4f918`, recorded in our repository). Two consequences:

- **Never edit anything in `forge/`.** The next `git submodule update` would lose the edit, and
  our repository does not track it. If we need a different Forge behaviour, there are two options,
  in this order: express it from our own code (subclass, call differently), or patch through
  the overlay.
- `git status` is slow because git also inspects the submodule; `submodule.forge.ignore=all` is
  set locally to avoid that.

The **overlay** (`forge-engine/overlay/java/<package path>`) holds modified copies of single Forge
files. Today there is one: `forge/CardStorageReader.java`, patched so that the card database
starts from a prebuilt name index instead of parsing 34,000 card scripts (on the Android
emulator that parse took 239 seconds; reading the index takes a tenth of a second). The patch is
marked `[stack-resolver patch]` in the code.

Because an overlay file is a full copy, an upgrade of Forge could make it stale without anyone
noticing. So `forge-engine/overlay/upstream.sha256` records the SHA-256 of each original file at
the moment we copied it, and the Gradle task `checkOverlayUpstream` fails the build if the
original in the submodule has changed. Then you re-apply the patch to the new original and
update the hash. The procedure is in `forge-engine/OVERLAY.md`, and chapter 07 will turn it into a
recipe.

## 6. Building and testing

### The test frameworks

Tests use **TestNG**: a class with methods annotated `@Test`, a `@BeforeClass` method that runs
once before them, and `@DataProvider` to run one test method for several inputs. Assertions are
`assertEquals(actual, expected)` (note the order: actual first), `assertTrue`, and so on.
The Kotlin tests in `android/app/src/test` use the same framework.

### Tests that exist

- `resolver-core`: `ScenarioParserTest` (structure and messages; needs no Forge data),
  `CardCatalogTest` (card search and stack options on the real database),
  `PocScenariosTest` (the three Phase 1 scenarios, twenty runs each), and
  `GoldenScenariosTest`: one case per file in `scenarios/` (about 50 tests together).
- `android/app`: `EditingTest` and `ModelEngineTest`: the app's model against the real engine.

Run both test tasks before every commit (`CLAUDE.md`).

### Golden tests

A **golden scenario** is `scenarios/NN-name.json` together with `NN-name.result.json`, the
result the engine gave when a person last read and approved it. The test fails when:

1. the scenario's own `expect` block does not pass (these checks, such as "Bolt in A's
   graveyard", survive a Forge upgrade), or
2. the whole result differs from the approved file, or
3. two runs in a row do not give identical results.

After a deliberate change (a Forge upgrade, a new field in the result) you read the diff and
re-approve with `./gradlew :resolver-cli:run --args="golden --approve"`. Never approve to make a
red test green without understanding why it changed.

### Release builds on a device

The engine is about 15 times slower in a debug build than in a release one, so test on a release
build. `scripts/device.sh` wraps adb for this: `install` builds the release variant, installs and
starts it; `ui` lists what is on screen; `tap`, `shot` and `log` act and observe. It is described in
`CLAUDE.md`.

### Building without Gradle

`scripts/offline-build.sh` compiles and tests the JVM modules with plain `javac`, from the jars in
`libs-offline/`. It was made for sessions without network access and is not needed on the PC.

## 7. Things that commonly go wrong

| Symptom | Cause and fix |
|---|---|
| `JAVA_HOME is not set` | Set it to a JDK 17 to 24, e.g. a JDK 21: `export JAVA_HOME=...` in Git Bash. |
| Gradle fails at startup with an unsupported Java version message | The JDK is too new for Gradle 8.14 (Java 25). Use JDK 21. |
| `Forge's ... changed since the overlay was made` | The submodule was moved; follow `OVERLAY.md`. |
| Tests complain that `forge.res` is missing | Run the tests through Gradle (it sets the property), or pass `-Dforge.res=...` yourself. |
| `git status` takes a minute | Normal with the submodule; `submodule.forge.ignore=all` helps. |
| Windows line endings (CRLF) in files | The checkout uses them; tools that compare hashes ignore line endings, and so should you. |
