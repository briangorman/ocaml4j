let () =
  Printf.printf "%d %i %5d %-5d| %05d %+d %x %X %o %#x\n" 42 (-7) 3 4 42 5 255 255 8 255;
  Printf.printf "%s %S %c %C %b\n" "str" "quo\"te" 'z' '\n' true;
  Printf.printf "%f %.2f %e %.3e %g %g %g\n" 3.14159 2.5 12345.678 0.00012 0.0001 1e20 100.0;
  Printf.printf "%F %h %.0f %10.3f|\n" 1.0 12.0 2.5 3.14159;
  print_endline (string_of_float 0.1);
  print_endline (string_of_float 1e100);
  print_endline (string_of_float (1.0 /. 3.0));
  print_endline (string_of_float 100.);
  print_endline (string_of_float (-0.));
  print_endline (string_of_float nan);
  print_endline (string_of_float infinity);
  print_endline (Printf.sprintf "%d%%" 50);
  print_endline (string_of_int max_int ^ " " ^ string_of_int min_int);
  Printf.printf "%Ld %ld %nd %Lx\n" 123456789012345L 1234l 99n (-1L);
  Printf.printf "%x\n" (-1);
  let b = Buffer.create 16 in
  Buffer.add_string b "abc";
  Buffer.add_char b '-';
  Printf.bprintf b "%d" 99;
  print_endline (Buffer.contents b);
  Format.printf "@[<v 2>format:@,%d@,%s@]@." 1 "two";
  print_endline (Printf.sprintf "%*d|%-*d|" 5 1 4 2)
