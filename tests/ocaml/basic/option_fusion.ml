let calls = ref 0
let take a =
  if Array.length a = 0 then None
  else (incr calls; Some a.(0))

let consume a =
  match take a with None -> 0 | Some x -> x + x

let keep a =
  match take a with None -> None | Some _ as result -> result

let nested a =
  match take a with None -> 1 | Some None -> 2 | Some (Some x) -> x

let () =
  assert (consume [||] = 0);
  assert (consume [|21|] = 42);
  assert (keep [|42|] = Some 42);
  assert (nested [||] = 1);
  assert (nested [|None|] = 2);
  assert (nested [|Some 7|] = 7);
  assert (!calls = 4);
  print_endline "option ok"
