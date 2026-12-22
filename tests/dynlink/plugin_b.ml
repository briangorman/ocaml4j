let () =
  Registry.register "fib" Plugin_b_util.fib;
  Registry.register "fail" (fun x -> raise (Registry.Plugin_error (string_of_int x)));
  print_endline "plugin_b initialised (from a .cma)"
