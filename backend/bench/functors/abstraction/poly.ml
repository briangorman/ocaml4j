(* Polymorphic folds, compiled as their own unit. *)
let fold_array f acc a =
  let r = ref acc in
  for i = 0 to Array.length a - 1 do r := f !r a.(i) done;
  !r

let rec fold_list f acc = function [] -> acc | x :: l -> fold_list f (f acc x) l
