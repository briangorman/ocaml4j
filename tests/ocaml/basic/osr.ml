(* Long single-call loops can enter OSR with live operands and exception handlers. *)
exception Stop of int

let result =
  let sum = ref max_int in
  try
    for i = 1 to 2_000_000 do
      let value = if i land 1 = 0 then `Int i else `Pair (i, -i) in
      sum := !sum + (match value with `Int n -> n | `Pair (n, m) -> n + m);
      if i = 1_999_999 then raise (Stop !sum)
    done;
    assert false
  with Stop n -> n

let () = Printf.printf "%d\n" result
