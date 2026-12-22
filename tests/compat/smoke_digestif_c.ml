let () =
  print_endline (Digestif.SHA256.to_hex (Digestif.SHA256.digest_string "abc"));
  print_endline (Digestif.BLAKE2B.to_hex (Digestif.BLAKE2B.digest_string "abc"));
  print_endline (Digestif.MD5.to_hex (Digestif.MD5.hmac_string ~key:"k" "message"))
