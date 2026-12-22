let exercise start =
  let n = ref start in
  let advance () = incr n; !n in
  assert (advance () = min_int);
  n := 1000;
  let raw = Obj.repr n in
  assert (Obj.tag raw = 0 && Obj.size raw = 1);
  let copy : int ref = Obj.obj (Obj.dup raw) in
  assert (copy = n && copy != n && Hashtbl.hash copy = Hashtbl.hash n);
  let advance_copy : unit -> int =
    Marshal.from_bytes (Marshal.to_bytes advance [ Marshal.Closures ]) 0
  in
  assert (advance_copy () = 1001 && !n = 1000);
  Obj.set_field raw 0 (Obj.repr "widened");
  assert ((Obj.obj (Obj.field raw 0) : string) = "widened");
  n := 2000;
  assert (advance () = 2001 && !copy = 1000)

let () = exercise max_int
