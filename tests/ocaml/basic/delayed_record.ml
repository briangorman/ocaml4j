type buffer = { mutable data : int array; mutable used : int }
let saved = ref None
let[@inline never] push b n =
  (match !saved with None -> saved := Some b | Some old -> assert (old == b));
  b.data <- Array.append b.data [| n |];
  b.used <- b.used + 1;
  if n = 3 then raise Exit

let exercise count =
  saved := None;
  let b = { data = [||]; used = 0 } in
  let i = ref 0 in
  while !i < count do
    assert (b.used = !i);
    incr i;
    (try push b !i with Exit -> assert (b.used = 3))
  done;
  assert (b.used = count);
  assert (Array.length b.data = count);
  assert (Option.is_none !saved = (count = 0))

let () = exercise 0; exercise 1; exercise 5; print_endline "ok"
