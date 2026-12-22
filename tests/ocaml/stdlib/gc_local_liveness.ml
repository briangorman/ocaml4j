let collect () =
  Gc.full_major ();
  Gc.full_major ();
  Gc.full_major ()

let [@inline never] fail_after_collection () =
  collect ();
  raise Exit

let [@inline never] check n =
  let weak = Weak.create 2 and finished = ref false in
  let dead = Bytes.make n 'd' in
  Weak.set weak 0 (Some dead);
  Gc.finalise_last (fun () -> finished := true) dead;
  let live = Bytes.make n 'l' in
  Weak.set weak 1 (Some live);
  for _ = 1 to 2 do
    try fail_after_collection () with Exit ->
      assert (Weak.get weak 1 = Some live)
  done;
  assert (Weak.get weak 0 = None);
  assert !finished;
  let read = Sys.opaque_identity (fun () -> Bytes.get live 0) in
  collect ();
  assert (Weak.check weak 1);
  assert (read () = 'l');
  print_endline "local liveness ok"

let () = check (Sys.opaque_identity 17)
