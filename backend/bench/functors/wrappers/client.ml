module Score = struct let rank i = 5 - i end
module A = Ranked.Make (Score)
module B = Ranked.Make (Score)
module C = Ranked.Make [@inlined never] (Score)

let () =
  let x = A.choose [4; 2; 3] in
  let y = C.choose [7; -2] in
  let caught =
    try ignore (A.choose [1; 1]); false
    with B.Tie -> false | A.Tie -> true
  in
  Printf.printf "%d %d %d %d %d %b\n" x y !A.calls !B.calls !C.calls caught
