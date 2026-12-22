(* Mandelbrot (Computer Language Benchmarks Game): float loops, bit packing into Bytes. *)
let () =
  Bench.run (fun () ->
    let w = 600 and h = 600 and iter = 50 and limit = 4. in
    let row = Bytes.create ((w + 7) / 8) in
    let digest = ref (Digest.string "") in
    for y = 0 to h - 1 do
      let ci = 2. *. float y /. float h -. 1. in
      let byte = ref 0 and bit = ref 0 in
      for x = 0 to w - 1 do
        let cr = 2. *. float x /. float w -. 1.5 in
        let zr = ref 0. and zi = ref 0. and tr = ref 0. and ti = ref 0. and i = ref 0 in
        while !i < iter && !tr +. !ti <= limit do
          zi := 2. *. !zr *. !zi +. ci; zr := !tr -. !ti +. cr;
          tr := !zr *. !zr; ti := !zi *. !zi; incr i
        done;
        byte := (!byte lsl 1) lor (if !tr +. !ti <= limit then 1 else 0);
        incr bit;
        if !bit = 8 || x = w - 1 then begin
          Bytes.set row (x / 8) (Char.chr ((!byte lsl (8 - !bit)) land 0xff)); byte := 0; bit := 0
        end
      done;
      digest := Digest.string (Digest.to_hex !digest ^ Bytes.to_string row)
    done;
    Digest.to_hex !digest ^ "\n")
