(* A scripted session against the real JavaFX window, for tests and for checking a build on a
   machine without a display: starts JavaFX on its headless platform, opens the calculator,
   presses buttons (Button.fire), types keys (KeyEvent.KEY_TYPED sent to the scene) and checks
   what the display shows. Runs on the OCaml main thread; every step that touches the UI is
   sent to the JavaFX application thread with Fx.run_and_wait. *)

module Button = Javafx.Scene.Control.Button
module Scene = Javafx.Scene.Scene
module Label = Javafx.Scene.Control.Label
module ListView = Javafx.Scene.Control.ListView
module Event = Javafx.Event.Event
module JString = Java.Lang.String
module KeyEvent = Javafx.Scene.Input.KeyEvent
module Stage = Javafx.Stage.Stage

let failures = ref 0
let checks = ref 0

let check name cond =
  incr checks;
  if not cond then (incr failures; Printf.printf "FAILED: %s\n%!" name)

let expect name got want =
  incr checks;
  if got <> want then (incr failures; Printf.printf "FAILED: %s: got %S, expected %S\n%!" name got want)

let click ui captions =
  Fx.run_and_wait (fun () -> List.iter (fun c -> (Ui.button ui c)#!Button.fire ()) captions)

let type_keys ui text =
  Fx.run_and_wait (fun () ->
    String.iter (fun c ->
      let ev = [%jvm KeyEvent.create (KeyEvent.key_typed ()) (String.make 1 c) ""
          Javafx.Scene.Input.KeyCode.undefined false false false false] in
      [%jvm Event.fireEvent ui.Ui.scene ev]) text)

let display ui = Fx.run_and_wait (fun () -> Ui.display_text ui)
let status ui = Fx.run_and_wait (fun () -> Ui.status_text ui)

module BufferedImage = Java.Awt.Image.BufferedImage
module ImageIO = Javax.Imageio.ImageIO
module MouseEvent = Javafx.Scene.Input.MouseEvent

(* Renders the scene (software pipeline) and writes it as a PNG through java.awt/ImageIO. *)
let screenshot ui file =
  Fx.run_and_wait (fun () ->
    let img : Javafx.Scene.Image.WritableImage.t =
      ui.Ui.scene#!Scene.snapshot_WritableImage Jvm.null_typed in  (* null: a new image *)
    let w = int_of_float (img#!getWidth ())
    and h = int_of_float (img#!getHeight ()) in
    let reader : Javafx.Scene.Image.PixelReader.t = img#!getPixelReader () in
    let out = [%jvm BufferedImage.create w h BufferedImage.type_int_argb] in
    let pixels = Jvm.Array.ints (w * h) in
    for y = 0 to h - 1 do
      for x = 0 to w - 1 do
        Jvm.Array.set pixels (y * w + x) (reader#!getArgb x y)
      done
    done;
    out#!setRGB 0 0 w h pixels 0 w;
    ignore ([%jvm ImageIO.write out "png" [%jvm Java.Io.File.create (file : string)]]);
    (w, h))

let run ?(headless = true) ?screenshot:shot () =
  if headless then Fx.use_headless_platform ();
  Fx.startup ();
  let ui = Fx.run_and_wait (fun () ->
    let stage = [%jvm Stage.create ()] in
    let ui = Ui.create stage in
    stage#!show ();
    ui) in
  check "window is showing" (Fx.run_and_wait (fun () -> ui.Ui.stage#!Stage.isShowing ()));
  expect "initial display" (display ui) "0";
  click ui [ "1"; "2"; "+"; "3"; "=" ];
  expect "12+3=" (display ui) "15";
  click ui [ "\u{00D7}"; "2"; "=" ];
  expect "ans\u{00D7}2" (display ui) "30";
  click ui [ "C"; "sin"; "3"; "0"; ")"; "=" ];
  expect "sin(30) in DEG" (display ui) "0.5";
  click ui [ "DEG" ];
  expect "mode button" (Fx.run_and_wait (fun () -> ui.Ui.angle#!Button.getText ())) "RAD";
  click ui [ "cos"; "\u{03C0}"; ")"; "=" ];
  expect "cos(\u{03C0}) in RAD" (display ui) "-1";
  click ui [ "DEG" ];
  click ui [ "1"; "\u{00F7}"; "0"; "=" ];
  expect "1\u{00F7}0 keeps the expression" (display ui) "1\u{00F7}0";
  expect "division by zero" (status ui) "Math error: division by zero";
  click ui [ "\u{232B}"; "8"; "=" ];
  expect "fixed" (display ui) "0.125";
  expect "error cleared" (status ui) "";
  (* keyboard *)
  type_keys ui "2^10\r";
  expect "typed 2^10" (display ui) "1024";
  type_keys ui "sqrt(2*8)+5!=";
  expect "typed sqrt(2*8)+5!" (display ui) "124";
  type_keys ui "(1+\r";
  expect "typed syntax error" (status ui) "Syntax error at position 4: expression is incomplete";
  type_keys ui "\027";
  expect "Escape clears" (display ui) "0";
  click ui [ "4"; "1/x"; "=" ];
  expect "1/x" (display ui) "0.25";
  (* memory *)
  click ui [ "4"; "2"; "M+" ];
  expect "memory indicator" (Fx.run_and_wait (fun () -> ui.Ui.memory#!Label.getText ())) "M = 42";
  click ui [ "C"; "MR"; "\u{00F7}"; "2"; "=" ];
  expect "MR" (display ui) "21";
  (* history list *)
  let items = Fx.run_and_wait (fun () ->
    let items = ui.Ui.history#!ListView.getItems () in
    List.init (items#!size ()) (fun i -> (items#!get i)#!JString.toString ())) in
  check "history has every result" (List.length items = 10);
  expect "newest history entry" (match items with x :: _ -> x | [] -> "") "42\u{00F7}2  =  21";
  (* clicking a history entry puts its expression back for editing *)
  Fx.run_and_wait (fun () ->
    let selection = ui.Ui.history#!ListView.getSelectionModel () in
    selection#!select 2;
    let click =
      [%jvm MouseEvent.create
        (MouseEvent.mouse_clicked ()) 10. 10. 10. 10. Javafx.Scene.Input.MouseButton.primary 1
        false false false false true false false false false true Jvm.null_typed] in  (* no PickResult *)
    [%jvm Event.fireEvent ui.Ui.history click]);
  expect "history recall" (display ui) "4^-1";
  click ui [ "\u{00D7}"; "8"; "=" ];
  expect "edited recalled expression" (display ui) "2";
  (match shot with
   | Some file ->
     let w, h = screenshot ui file in
     Printf.printf "wrote %s (%dx%d)\n%!" file w h
   | None -> ());
  Fx.run_and_wait (fun () -> ui.Ui.stage#!Stage.close ());
  Fx.exit ();
  Printf.printf "UI smoke test: %d checks, %d failed\n%!" !checks !failures;
  !failures = 0
