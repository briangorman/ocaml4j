open Tstubs
exception E of string
let () =
  print_endline (upper "hello, C API");
  (try fail "boom"; print_endline "no" with Failure m -> Printf.printf "Failure %s\n" m);
  (try ignore (raise_nf ()) with Not_found -> print_endline "Not_found");
  Printf.printf "apply_twice: %d\n" (apply_twice (fun x -> x * 3) 7);
  let (a, b) = pair "x" 42 in Printf.printf "pair: %d %s\n" a b;
  Printf.printf "int64: %Ld\n" (int64_add 4000000000L 5L);
  Printf.printf "float: %g\n" (float_mul 1.5 4.0);
  let c1 = counter 5 and c2 = counter 9 in
  Printf.printf "counters: %d %d compare=%d hash-equal=%b\n" (counter_get c1) (counter_get c2) (compare c1 c2)
    (Hashtbl.hash (counter 5) = Hashtbl.hash c1);
  Callback.register "t.callback" (fun x -> x + 1);
  Printf.printf "named: %d\n" (named ());
  Printf.printf "sum6: %d\n" (sum6 1 2 3 4 5 6);
  Printf.printf "exn in callback: %b\n" (exn_cb (fun () -> raise Exit));
  (try ignore (apply_twice (fun _ -> raise Exit) 1) with Exit -> print_endline "Exit through C");
  let by = Bytes.make 5 'a' in fill by (Char.code 'z'); Printf.printf "fill: %s\n" (Bytes.to_string by);
  let r = { a = "first"; b = "second" } in swap r; Printf.printf "swap: %s %s\n" r.a r.b;
  Printf.printf "fsum: %g\n" (fsum [| 0.5; 1.25; 2.0 |]);
  Printf.printf "int32: %ld nativeint: %nd\n" (int32_neg 123456l) (nativeint_twice 21n);
  Callback.register_exception "t.exn" (E "");
  (try raise_arg "payload" with E s -> Printf.printf "E %s\n" s);
  Printf.printf "lists: %d %s\n" (list_len [1; 2; 3; 4]) (String.concat "," (List.map string_of_int (make_list 5)));
  (* exceptions in a loop: the C stack must be restored every time *)
  let n = ref 0 in
  for i = 1 to 50_000 do
    (try fail "x" with Failure _ -> incr n);
    (try ignore (apply_twice (fun x -> if x > 5 then raise Exit else x + 10) i) with Exit -> incr n)
  done;
  Printf.printf "raised %d\n" !n;
  (* more of the public C API *)
  let (a, b, c, d, e, f, g, h, (i, j, k, l)) = alloc_many () in
  Printf.printf "alloc_9/alloc_4: %d\n" (a + b + c + d + e + f + g + h + i + j + k + l);
  print_endline (sprintf 42 "answer");
  Printf.printf "array_length: %d %d %d\n" (array_length [| 1; 2; 3 |]) (array_length [| 1.; 2. |]) (array_length [||]);
  List.iter (fun e -> print_endline (format_exn e))
    [ Not_found; Failure "boom"; Invalid_argument "arg"; E "custom";
      Match_failure ("f.ml", 1, 2); Assert_failure ("g.ml", 3, 4) ];
  let v = ([ 1; 2; 3 ], "marshalled", 2.5, Some (Int64.of_int 7)) in
  let v1, v2, same = marshal v in
  Printf.printf "marshal: %b %b same-length=%b\n" (v1 = v) (v2 = v) same;
  (try marshal_overflow (List.init 100 Fun.id) with Failure m -> print_endline m);
  let o = object (self) method x = 41 method y = self#x + 1 end in
  Printf.printf "methods: %d %d %d\n" (call_method o "x") (call_method o "y") (call_method o "missing");
  Printf.printf "set_oo_id: %b\n" (new_oo_id (object method z = 0 end));
  record_backtraces true;
  Printf.printf "backtraces: %b\n" (Printexc.backtrace_status ());
  record_backtraces false;
  Printf.printf "backtraces: %b\n" (Printexc.backtrace_status ());
  Callback.register "t.one" 1;
  Callback.register "t.two" 2;
  Printf.printf "named values t.*: %d\n" (named_count ());
  ignore (List.init 100 (fun _ -> alloc_final ()));
  print_endline (misc ());
  let ok, bad, e1, e2, e3, e4, check = results (fun () -> ()) (fun () -> raise Exit) in
  Printf.printf "results: %b %b %s %s %s %s %d\n" ok bad (Printexc.to_string e1) (Printexc.to_string e2)
    (Printexc.to_string e3) (Printexc.to_string e4) check;
  (try raise_res () with Failure m -> Printf.printf "raise_res: Failure %s\n" m);
  for _ = 1 to 1000 do ignore (counter 1) done;
  Gc.full_major ();
  print_endline "done"
