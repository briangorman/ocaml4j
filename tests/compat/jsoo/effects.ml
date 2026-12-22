type _ Effect.t += Ask : int Effect.t
let () =
  let h = Hashtbl.create 8 in
  List.iteri (fun i w -> Hashtbl.replace h w i) [ "alpha"; "beta"; "gamma" ];
  Printf.printf "hello from %s, %d words, beta=%d\n" "js_of_ocaml" (Hashtbl.length h) (Hashtbl.find h "beta");
  let b = Buffer.create 16 in
  for i = 1 to 5 do Buffer.add_string b (string_of_int (i * i)); Buffer.add_char b ' ' done;
  print_endline (Buffer.contents b);
  (try raise Not_found with Not_found -> print_endline "caught Not_found");
  let r = Effect.Deep.try_with (fun () -> Effect.perform Ask + 1) ()
      { effc = (fun (type a) (e : a Effect.t) -> match e with
            | Ask -> Some (fun (k : (a, _) Effect.Deep.continuation) -> Effect.Deep.continue k 41)
            | _ -> None) } in
  Printf.printf "effect result %d, float %.3f\n" r (sqrt 2.)
