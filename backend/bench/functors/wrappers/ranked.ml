module type Score = sig val rank : int -> int end

module Base (S : Score) = struct
  let calls = ref 0
  exception Tie
  let rec best_score best = function
    | [] -> best
    | x :: xs ->
        incr calls;
        let score = S.rank x in
        if score = best then raise Tie;
        best_score (max score best) xs
  let choose xs = best_score min_int xs
end

module Middle (S : Score) = struct include Base (S) end
module Make (S : Score) = struct include Middle (S) end
