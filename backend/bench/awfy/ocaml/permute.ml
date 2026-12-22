(* Port of Are We Fast Yet's Permute (benchmarks/Java/src/Permute.java; based on the SOM class
   library, MIT License, see ../LICENSE). *)

type t = { mutable count : int; mutable v : int array }

let swap p i j =
  let tmp = p.v.(i) in
  p.v.(i) <- p.v.(j);
  p.v.(j) <- tmp

let rec permute p n =
  p.count <- p.count + 1;
  if n <> 0 then begin
    let n1 = n - 1 in
    permute p n1;
    for i = n1 downto 0 do
      swap p n1 i;
      permute p n1;
      swap p n1 i
    done
  end

let make () =
  let p = { count = 0; v = [||] } in
  let benchmark () =
    p.count <- 0;
    p.v <- Array.make 6 0;
    permute p 6;
    p.count
  in
  Benchmark.make ~benchmark ~verify_result:(fun result -> result = 8660)
