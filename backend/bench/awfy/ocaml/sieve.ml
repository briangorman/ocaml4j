(* Port of Are We Fast Yet's Sieve (benchmarks/Java/src/Sieve.java; based on the SOM class
   library, MIT License, see ../LICENSE). *)

let sieve flags size =
  let prime_count = ref 0 in
  for i = 2 to size do
    if flags.(i - 1) then begin
      incr prime_count;
      let k = ref (i + i) in
      while !k <= size do
        flags.(!k - 1) <- false;
        k := !k + i
      done
    end
  done;
  !prime_count

let benchmark () = sieve (Array.make 5000 true) 5000
let make () = Benchmark.make ~benchmark ~verify_result:(fun result -> result = 669)
