(* Objects and exceptions: virtual method calls through a class hierarchy, and an exception
   raised and caught in a loop. *)
class virtual shape = object
  method virtual area : float
  method virtual scale : float -> shape
end
class circle r = object
  inherit shape
  method area = 3.14159 *. r *. r
  method scale k = (new circle (r *. k) :> shape)
end
class rect w h = object
  inherit shape
  method area = w *. h
  method scale k = (new rect (w *. k) (h *. k) :> shape)
end
class square s = object
  inherit rect s s
  method! scale k = (new square (s *. k) :> shape)
end
exception Found of int
let find_first p a = try Array.iteri (fun i x -> if p x then raise (Found i)) a; -1 with Found i -> i
let () =
  Bench.run (fun () ->
    let shapes = Array.init 1000 (fun i ->
      match i mod 3 with 0 -> (new circle (float i) :> shape) | 1 -> (new rect 1. (float i) :> shape)
                        | _ -> (new square (float i) :> shape)) in
    let total = ref 0. in
    for _ = 1 to 300 do
      Array.iter (fun s -> total := !total +. (s#scale 0.5)#area) shapes
    done;
    let found = ref 0 in
    for i = 1 to 20_000 do found := !found + find_first (fun x -> x >= i mod 1000) (Array.init 50 (fun j -> j * 20)) done;
    Printf.sprintf "%.1f %d\n" !total !found)
