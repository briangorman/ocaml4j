(* Fannkuch-redux (Computer Language Benchmarks Game): small int arrays, permutations. *)
let fannkuch n =
  let perm = Array.make n 0 and perm1 = Array.init n (fun i -> i) and count = Array.make n 0 in
  let maxflips = ref 0 and checksum = ref 0 and permcount = ref 0 and r = ref n in
  let finished = ref false in
  while not !finished do
    while !r <> 1 do count.(!r - 1) <- !r; decr r done;
    Array.blit perm1 0 perm 0 n;
    let flips = ref 0 in
    let k = ref perm.(0) in
    while !k <> 0 do
      let i = ref 0 and j = ref !k in
      while !i < !j do
        let t = perm.(!i) in perm.(!i) <- perm.(!j); perm.(!j) <- t; incr i; decr j
      done;
      incr flips; k := perm.(0)
    done;
    if !flips > !maxflips then maxflips := !flips;
    checksum := !checksum + (if !permcount land 1 = 0 then !flips else - !flips);
    let rec next () =
      if !r = n then finished := true
      else begin
        let perm0 = perm1.(0) in
        for i = 0 to !r - 1 do perm1.(i) <- perm1.(i + 1) done;
        perm1.(!r) <- perm0;
        count.(!r) <- count.(!r) - 1;
        if count.(!r) > 0 then () else (incr r; next ())
      end in
    next ();
    incr permcount
  done;
  (!checksum, !maxflips)
let () =
  Bench.run (fun () ->
    let c, m = fannkuch 10 in
    Printf.sprintf "%d\nPfannkuchen(10) = %d\n" c m)
