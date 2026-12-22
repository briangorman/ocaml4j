(* Starting JavaFX from OCaml, and running code on the JavaFX application thread.

   There is no javafx.application.Application subclass: Application.launch instantiates the
   class itself by reflection, while Platform.startup (JavaFX 9+) starts the toolkit and
   leaves the windows to us. The OCaml main thread then just waits; every UI handler runs
   on the JavaFX application thread, which ocaml4j lets call into OCaml like any other
   Java thread (it takes the domain's master lock for the callback). *)

module Platform = Javafx.Application.Platform
module System = Java.Lang.System
module Logger = Java.Util.Logging.Logger
module Latch = Java.Util.Concurrent.CountDownLatch
module Runnable = Java.Lang.Runnable

(* JavaFX on the class path (not the module path) logs "Unsupported JavaFX configuration";
   it works, so quieten JavaFX's logger. The logger is kept alive here, since
   java.util.logging holds loggers weakly. *)
let javafx_logger = ref None

let quiet_logging () =
  let l = [%jvm Logger.getLogger "javafx"] in
  l#!setLevel (Java.Util.Logging.Level.severe ());
  javafx_logger := Some l

(** Selects JavaFX 26's built-in headless platform with the software renderer: windows,
    layout, CSS and events all work, nothing is drawn on a screen. Call before [startup]. *)
let use_headless_platform () =
  ignore ([%jvm System.setProperty "glass.platform" "Headless"]);
  ignore ([%jvm System.setProperty "prism.order" "sw"])

let latch () = [%jvm Latch.create 1]

(** Starts the JavaFX toolkit and waits until it is running. *)
let startup () =
  quiet_logging ();
  let ready : Latch.t = latch () in
  [%jvm Platform.startup (Runnable.of_fun (fun () -> ready#!countDown ()))];
  ready#!await ()

(** Runs [f] later on the JavaFX application thread. Exceptions are printed, not lost. *)
let run_later f =
  [%jvm Platform.runLater (Runnable.of_fun (fun () ->
    try f () with e -> Printf.eprintf "error on the JavaFX thread: %s\n%!" (Printexc.to_string e)))]

(** Runs [f] on the JavaFX application thread and waits for its result (call it from
    another thread; on the JavaFX thread itself [f] simply runs). *)
let run_and_wait f =
  if [%jvm Platform.isFxApplicationThread ()] then f ()
  else begin
    let done_ : Latch.t = latch () in
    let result = ref (Error Not_found) in
    [%jvm Platform.runLater (Runnable.of_fun (fun () ->
      result := (try Ok (f ()) with e -> Error e);
      done_#!countDown ()))];
    done_#!await ();
    match !result with Ok v -> v | Error e -> raise e
  end

let exit () = [%jvm Platform.exit ()]
