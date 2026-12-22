(* alcotest: test suites, testables and failure reports. Its output is captured and the
   run-specific parts (timings, run id) are normalised. *)
let buf = Buffer.create 4096
let () =
  Format.pp_set_formatter_output_functions Format.std_formatter (Buffer.add_substring buf) ignore

type point = { x : int; y : int }
let point = Alcotest.testable (fun ppf p -> Format.fprintf ppf "{x=%d; y=%d}" p.x p.y) ( = )

let suite =
  [ ( "basics",
      [ Alcotest.test_case "ints" `Quick (fun () -> Alcotest.(check int) "sum" 4 (2 + 2));
        Alcotest.test_case "lists" `Quick (fun () ->
            Alcotest.(check (list string)) "rev" [ "c"; "b"; "a" ] (List.rev [ "a"; "b"; "c" ]));
        Alcotest.test_case "options" `Quick (fun () ->
            Alcotest.(check (option (float 1e-9))) "sqrt" (Some 3.) (Some (sqrt 9.))) ] );
    ( "custom",
      [ Alcotest.test_case "point" `Quick (fun () ->
            Alcotest.check point "same point" { x = 1; y = 2 } { x = 1; y = 2 });
        Alcotest.test_case "raises" `Quick (fun () ->
            Alcotest.check_raises "div" Division_by_zero (fun () -> ignore (1 / 0)));
        Alcotest.test_case "fails" `Quick (fun () ->
            Alcotest.check point "different" { x = 1; y = 2 } { x = 3; y = 4 }) ] ) ]

let () =
  let dir = Filename.concat (Filename.get_temp_dir_name ()) (Printf.sprintf "ocamlj-alcotest-%d" (Unix.getpid ())) in
  Unix.mkdir dir 0o755;
  (try Alcotest.run ~and_exit:false ~argv:[| "smoke"; "--color=never"; "-o"; dir |] "smoke" suite
   with Alcotest.Test_error -> Buffer.add_string buf "Test_error raised\n");
  Format.pp_print_flush Format.std_formatter ();
  let s = Buffer.contents buf in
  let s = Str.global_replace (Str.regexp "[0-9]+\\.[0-9]+s") "T" s in
  let s = Str.global_replace (Str.regexp_string dir) "DIR" s in
  let s = Str.global_replace (Str.regexp "ID `[A-Z0-9]+'") "ID `X'" s in
  (* alcotest 1.10+ writes each run's logs under DIR/run/NAME/DATE-TIME-ID *)
  let s = Str.global_replace (Str.regexp "/[0-9]+-[0-9]+-[A-Z0-9]+\\([/']\\)") "/RUN\\1" s in
  print_string s
