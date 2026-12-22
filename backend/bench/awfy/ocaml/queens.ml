(* Port of Are We Fast Yet's Queens (benchmarks/Java/src/Queens.java; based on the SOM class
   library, MIT License, see ../LICENSE). *)

type t = {
  mutable free_maxs : bool array;
  mutable free_rows : bool array;
  mutable free_mins : bool array;
  mutable queen_rows : int array;
}

let get_row_column q r c = q.free_rows.(r) && q.free_maxs.(c + r) && q.free_mins.(c - r + 7)

let set_row_column q r c v =
  q.free_rows.(r) <- v;
  q.free_maxs.(c + r) <- v;
  q.free_mins.(c - r + 7) <- v

let rec place_queen q c =
  let rec try_row r =
    if r >= 8 then false
    else if get_row_column q r c then begin
      q.queen_rows.(r) <- c;
      set_row_column q r c false;
      if c = 7 || place_queen q (c + 1) then true
      else begin
        set_row_column q r c true;
        try_row (r + 1)
      end
    end
    else try_row (r + 1)
  in
  try_row 0

let queens q =
  q.free_rows <- Array.make 8 true;
  q.free_maxs <- Array.make 16 true;
  q.free_mins <- Array.make 16 true;
  q.queen_rows <- Array.make 8 (-1);
  place_queen q 0

let make () =
  let q = { free_maxs = [||]; free_rows = [||]; free_mins = [||]; queen_rows = [||] } in
  let benchmark () =
    let result = ref true in
    for _ = 0 to 9 do
      result := !result && queens q
    done;
    !result
  in
  Benchmark.make ~benchmark ~verify_result:(fun result -> result)
