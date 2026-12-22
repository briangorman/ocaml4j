(* Lists of ints in a program's own recursive functions: a quicksort and a merge of
   sorted lists, whose cells are made and read as ints.
   The signature keeps the functions private, as an empty .mli (dune's default for executables)
   does: a list that an exported function returns has ordinary cells. *)
module _ : sig end = struct
  let rec upto i n = if i >= n then [] else (i * 7919 mod 10007) :: upto (i + 1) n

  let rec split p lo hi = function
    | [] -> (lo, hi)
    | (x : int) :: l -> if x < p then split p (x :: lo) hi l else split p lo (x :: hi) l

  let rec sort l acc =
    match l with
    | [] -> acc
    | p :: rest -> let lo, hi = split p [] [] rest in sort lo (p :: sort hi acc)

  let rec merge (a : int list) b =
    match a, b with
    | [], l | l, [] -> l
    | x :: a', y :: b' -> if x <= y then x :: merge a' b else y :: merge a b'

  let rec sum acc = function [] -> acc | x :: l -> sum (acc + x) l

  let () =
    Bench.run (fun () ->
      let total = ref 0 in
      for k = 1 to 60 do
        let a = sort (upto k 1000) [] and b = sort (upto (k * 2) 1000) [] in
        total := !total + sum 0 (merge a b)
      done;
      string_of_int !total ^ "\n")
end
