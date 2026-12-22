(* ocamlj run                              opens the calculator window
   ocamlj run --smoke [--display] [FILE.png] runs the scripted UI check on JavaFX's headless
                                           platform (no display needed), or with --display on
                                           the real window system (GTK); optionally saves a
                                           screenshot of the window *)
module Stage = Javafx.Stage.Stage
module Latch = Java.Util.Concurrent.CountDownLatch

let () =
  match Array.to_list Sys.argv with
  | _ :: "--smoke" :: rest ->
    let headless = not (List.mem "--display" rest) in
    let shot = List.find_opt (fun a -> a <> "--display") rest in
    exit (if Calc_ui.Smoke.run ~headless ?screenshot:shot () then 0 else 1)
  | _ ->
    Calc_ui.Fx.startup ();
    let closed : Latch.t = Calc_ui.Fx.latch () in
    Calc_ui.Fx.run_later (fun () ->
      let stage = [%jvm Stage.create ()] in
      ignore (Calc_ui.Ui.create stage);
      stage#!setOnHidden
        (Javafx.Event.EventHandler.of_fun (fun _ -> closed#!countDown ()));
      stage#!show ());
    (* the main thread waits (without holding OCaml's lock) until the window is closed *)
    closed#!await ();
    Calc_ui.Fx.exit ()
