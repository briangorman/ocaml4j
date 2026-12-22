class counter init = object
  val mutable n = init
  method incr = n <- n + 1; n
  method get = n
end
let () =
  let c = new counter 10 in
  ignore (c#incr); ignore (c#incr);
  Printf.printf "%d\n" c#get;
  let o = object method greet name = "hi " ^ name end in
  print_endline (o#greet "bob")
