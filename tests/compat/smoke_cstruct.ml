let () =
  let c = Cstruct.create 16 in
  Cstruct.BE.set_uint32 c 0 0xdeadbeefl;
  Cstruct.LE.set_uint16 c 4 513;
  Cstruct.blit_from_string "hello" 0 c 8 5;
  Printf.printf "%lx %d %s\n" (Cstruct.BE.get_uint32 c 0) (Cstruct.LE.get_uint16 c 4) (Cstruct.to_string ~off:8 ~len:5 c);
  let d = Cstruct.of_string "hello" in
  Printf.printf "%b %d\n" (Cstruct.equal (Cstruct.sub c 8 5) d) (Cstruct.compare d (Cstruct.of_string "help"));
  Cstruct.hexdump (Cstruct.sub c 0 8)
