(* Port of Are We Fast Yet's Mandelbrot (benchmarks/Java/src/Mandelbrot.java; Copyright (C)
   2004-2013 Brent Fulgham, revised BSD license, see ../LICENSE). *)

let verify_result result inner_iterations =
  match inner_iterations with
  | 1 -> result = 128
  | 30 -> result = 13243
  | 50 -> result = 37233
  | 80 -> result = 84972
  | 130 -> result = 232154
  | 220 -> result = 639352
  | 370 -> result = 1785368
  | 500 -> result = 3233055
  | 600 -> result = 4605659
  | 750 -> result = 7201862
  | 1000 -> result = 12761391
  | 1700 -> result = 36933170
  | 2800 -> result = 99817673
  | _ ->
      Printf.printf "No verification result for %d found\nResult is: %d\n" inner_iterations result;
      false

let mandelbrot size =
  let sum = ref 0 and byte_acc = ref 0 and bit_num = ref 0 in
  let fsize = float_of_int size in
  for y = 0 to size - 1 do
    let ci = (2.0 *. float_of_int y /. fsize) -. 1.0 in
    for x = 0 to size - 1 do
      let zrzr = ref 0.0 and zi = ref 0.0 and zizi = ref 0.0 in
      let cr = (2.0 *. float_of_int x /. fsize) -. 1.5 in
      let z = ref 0 and not_done = ref true and escape = ref 0 in
      while !not_done && !z < 50 do
        let zr = !zrzr -. !zizi +. cr in
        zi := (2.0 *. zr *. !zi) +. ci;
        zrzr := zr *. zr;
        zizi := !zi *. !zi;
        if !zrzr +. !zizi > 4.0 then begin
          not_done := false;
          escape := 1
        end;
        incr z
      done;
      byte_acc := (!byte_acc lsl 1) + !escape;
      incr bit_num;
      if !bit_num = 8 then begin
        sum := !sum + !byte_acc;
        byte_acc := 0;
        bit_num := 0
      end
      else if x = size - 1 then begin
        byte_acc := !byte_acc lsl (8 - !bit_num);
        sum := !sum + !byte_acc;
        byte_acc := 0;
        bit_num := 0
      end
    done
  done;
  !sum

let make () =
  { Benchmark.inner_benchmark_loop = (fun inner_iterations -> verify_result (mandelbrot inner_iterations) inner_iterations) }
