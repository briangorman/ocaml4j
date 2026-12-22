(* The UI smoke test: the real JavaFX scene graph on JavaFX's headless platform (no display). *)
let () = exit (if Calc_ui.Smoke.run () then 0 else 1)
