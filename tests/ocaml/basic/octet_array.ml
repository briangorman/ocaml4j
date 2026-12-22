type status = Pending | Active | Complete
let set a i x = a.(i) <- x
let get a i = a.(i)
let () =
  let states = Array.make 16 Pending in
  states.(0) <- Complete;
  set states 1 Active;
  let copy : status array = Marshal.from_string (Marshal.to_string states []) 0 in
  copy.(0) <- Active;
  assert (get states 0 = Complete && copy.(1) = Active && states.(1) = Active);
  let chars = Array.make 8 '\255' in
  Array.fill chars 2 3 '\128';
  chars.(0) <- '\000';
  Array.blit chars 0 chars 1 5;
  let joined = Array.append (Array.sub chars 0 4) (Array.copy chars) in
  Array.iter (fun x -> Printf.printf "%d " (Char.code x)) joined;
  Printf.printf "%d\n" (Char.code chars.(7));
  let ints = Array.make 16 0 in
  ints.(0) <- max_int;
  ints.(1) <- min_int;
  assert (get ints 0 = max_int && ints.(1) = min_int)
