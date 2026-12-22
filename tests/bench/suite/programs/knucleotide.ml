(* k-nucleotide-style (Computer Language Benchmarks Game): a DNA sequence from the fasta
   generator's LCG, then k-mer frequencies in Hashtbl with string keys. *)
let im = 139968 and ia = 3877 and ic = 29573
let gen n =
  let last = ref 42 in
  String.init n (fun _ ->
    last := (!last * ia + ic) mod im;
    let r = float !last /. float im in
    if r < 0.3 then 'a' else if r < 0.5 then 'c' else if r < 0.7 then 'g' else 't')
let frequencies seq k =
  let h = Hashtbl.create 4096 in
  for i = 0 to String.length seq - k do
    let s = String.sub seq i k in
    match Hashtbl.find_opt h s with Some r -> incr r | None -> Hashtbl.add h s (ref 1)
  done;
  h
let () =
  Bench.run (fun () ->
    let seq = gen 250_000 in
    let b = Buffer.create 1024 in
    List.iter (fun k ->
      let h = frequencies seq k in
      let l = Hashtbl.fold (fun s r acc -> (s, !r) :: acc) h [] in
      let l = List.sort (fun (s1, a) (s2, b) -> if a <> b then compare b a else compare s1 s2) l in
      List.iteri (fun i (s, n) -> if i < 3 then Printf.bprintf b "%s %d\n" s n) l)
      [1; 2; 3; 4; 6; 12; 18];
    Buffer.contents b)
