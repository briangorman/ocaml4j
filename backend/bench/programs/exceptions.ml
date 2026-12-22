(* Exceptions (M15): lookups that fail with Not_found through a few frames and are caught, as
   the compiler's environment lookups do. *)
let rec find k = function
  | [] -> raise Not_found
  | (k', v) :: rest -> if k = k' then v else find k rest

let lookup scopes k =
  let rec go = function
    | [] -> raise Not_found
    | s :: rest -> (try find k s with Not_found -> go rest)
  in
  go scopes

let () =
  Bench.run (fun () ->
    let scopes = List.init 4 (fun s -> List.init 8 (fun i -> (s * 100 + i, i))) in
    let hits = ref 0 and misses = ref 0 in
    for r = 1 to 200_000 do
      let k = (r * 37) mod 400 in
      match lookup scopes k with
      | v -> hits := !hits + v
      | exception Not_found -> incr misses
    done;
    Printf.sprintf "%d %d\n" !hits !misses)
