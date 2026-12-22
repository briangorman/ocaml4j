# JavaFX scientific calculator in OCaml

A desktop calculator. OCaml does the expression parsing, the evaluation and the calculator
state, builds the JavaFX scene graph and handles every event. JavaFX (OpenJFX 26 from Maven
Central) draws the window. There is no Java source in the project.

![The calculator](docs/screenshot.png)

```sh
ocamlj run                         # opens the window (needs a display)
ocamlj test                        # engine unit tests + UI smoke test (headless, no display needed)
ocamlj run --smoke [shot.png]      # the UI smoke test, optionally saving a screenshot
ocamlj uberjar                     # target/javafx-calculator-0.1.0-standalone.jar
java -jar target/javafx-calculator-0.1.0-standalone.jar [--smoke]
```

## What it does

- Operators `+ - * / ^ %` (`%` is the remainder), `!` (factorial), parentheses, unary minus,
  and implicit multiplication: `2pi`, `3(4+5)`, `(1+2)(3+4)`, `2sin(30)`.
- Functions `sin cos tan asin acos atan sqrt ln log exp abs fact`/`factorial`. A function takes
  a parenthesized argument (`sin(30)^2` is `(sin 30)^2`), or an operand that binds like unary
  minus (`sin 30`, `√2`).
- Constants `pi` (`π`) and `e`, and `ans` for the last result. The keypad symbols `× ÷ − π √`
  can also be typed.
- DEG/RAD mode (DEG at start). In degrees, `sin 30`, `cos 90` and `tan 45` are exact, and
  `tan 90` is an error.
- Memory: M+ and M− evaluate the expression and add or subtract the result. MR inserts the
  stored value with full precision, and MC clears it.
- History: newest first, 100 entries. Click an entry to edit its expression again.
- Errors:
  - Syntax errors give a position: `Syntax error at position 4: expression is incomplete`,
    `unmatched ')'`, `missing ')' for the '(' at position 3`, `unknown name 'x'`, and so on.
  - Math errors include `division by zero`, `square root of a negative number`,
    `asin(2) is undefined`, `factorial needs a whole number` and `the result is too large`.
  - The expression stays in the display so that you can fix it.
- Display: 12 significant digits hide binary rounding (`0.1+0.2` shows `0.3`). Integers up to
  10^15 are written out in full. Other values use scientific notation (`1.5e20`, `2e-9`),
  which the parser also reads.
- Keyboard: digits, operators and letters type into the display. Enter or `=` evaluates,
  Backspace deletes, and Escape clears.

Operator precedence, loosest first: `+ -`, then `* / %` and implicit multiplication, then
unary minus, then `^` (right associative), then `!`. So `-2^2 = -4`, `2^3^2 = 512` and
`2^-1 = 0.5`. A scientific-notation number takes precedence over `e`: `2e-1` is 0.2, but `2e`
is 2·e.

## Layout

| Path | |
|---|---|
| `lib/calc/` | The engine, in pure OCaml with no Java: `Lexer`, `Parser` (Pratt), `Eval`, `Numfmt` (display formatting) and `Session` (keypad state machine: input, ans, memory, history, mode). |
| `lib/ui/fx.ml` | Starts JavaFX and runs code on the JavaFX application thread. |
| `lib/ui/ui.ml` | The scene graph, CSS and event handlers, using typed method calls such as `button#!setOnAction` with OCaml callbacks. |
| `lib/ui/smoke.ml` | A scripted session against the real window: button presses, key events, history clicks and screenshots. |
| `test/test_calc.ml` | 215 checks of the engine and the keypad logic. They also pass on `ocamlrun`. |
| `test/test_ui.ml` | Runs the smoke script on JavaFX's headless platform. |

## How JavaFX is started from OCaml

The usual entry point, `Application.launch(MyApp.class)`, creates the `Application` subclass by
reflection, so the subclass would have to be a Java class. This project calls
`Platform.startup(Runnable)` instead (JavaFX 9 and later). It starts the toolkit without an
`Application`, and the OCaml code creates the `Stage` itself. No Java shim is needed:

```ocaml
let open Calc_ui in
Fx.startup ();  (* waits for the toolkit *)
let closed : Java.Util.Concurrent.CountDownLatch.t = Fx.latch () in
Fx.run_later (fun () ->
  let stage = [%jvm Javafx.Stage.Stage.create ()] in
  ignore (Ui.create stage);
  stage#!setOnHidden (Javafx.Event.EventHandler.of_fun (fun _ -> closed#!countDown ()));
  stage#!show ());
closed#!await ();  (* the main thread waits for the window to close *)
Fx.exit ()
```

Threads work as follows:

- Event handlers are OCaml closures. They run on the JavaFX application thread, which calls
  into OCaml like any other Java thread. The runtime takes the OCaml master lock for the
  callback.
- The main OCaml thread waits in a Java call (`CountDownLatch.await`), which releases the lock.
- All UI state is touched only on the FX thread. Code on other threads, such as the smoke test,
  goes through `Fx.run_and_wait`, which wraps `Platform.runLater` and a latch.

Uberjars: the jar's main class is ocaml4j's launcher (`org.ocaml4j.launcher.JarMain`), not
an `Application` subclass. That avoids the JDK launcher's "JavaFX runtime components are
missing" check for `Application` main classes when JavaFX is on the class path, which is the
usual reason JavaFX uberjars need a separate main class. JavaFX logs "Unsupported JavaFX
configuration: classes were loaded from 'unnamed module'" when it is on the class path rather
than the module path. The configuration works, and `Fx.startup` silences that logger.

## OpenJFX from Maven

`ocamlj.toml` lists only `org.openjfx:javafx-controls`. The OpenJFX POMs choose the platform
jars (`javafx-graphics:jar:linux`, and so on) with profiles that are activated by the OS, and
the tool's Maven Resolver applies those profiles. The lockfile therefore pins the Linux x86_64
jars. On another OS, run `ocamlj deps --update`. An explicit classifier can also be given in the key,
e.g. `"org.openjfx:javafx-graphics:jar:linux-aarch64" = "26.0.2"`. The POM still adds the jars
for the build machine.

JavaFX 26 is used because it adds a built-in headless glass platform
(`-Dglass.platform=Headless`, used with `-Dprism.order=sw`). The UI tests need no X server,
Xvfb or Monocle. `Fx.use_headless_platform` sets these properties before `Platform.startup`.
JavaFX 26 needs JDK 24 or later.

The uberjar bundles JavaFX's native libraries (glass, prism, fonts), which JavaFX extracts to
`~/.openjfx/cache`. The system libraries they link against must be installed. Pango and
FreeType are needed even for the headless test. On the clean `eclipse-temurin:25-jre` image:

```sh
podman run --rm -v $PWD/target:/app:ro,Z docker.io/library/eclipse-temurin:25-jre bash -c \
  'apt-get update -qq && apt-get install -y -qq --no-install-recommends libpangoft2-1.0-0 >/dev/null &&
   java -jar /app/javafx-calculator-0.1.0-standalone.jar --smoke'
```

The window itself also needs GTK 3 (`libgtk-3-0`). To try the real window toolkit without a
screen, run `xvfb-run -a ocamlj run --smoke --display`. It runs the same script under GTK.

Licenses: OpenJFX is GPLv2 with the Classpath Exception. `ocamlj uberjar` lists it under
"Review before distributing" in `target/licenses.txt`.
