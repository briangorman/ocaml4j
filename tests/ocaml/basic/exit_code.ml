let () = at_exit (fun () -> print_endline "at_exit ran"); print_string "bye"; exit 7
