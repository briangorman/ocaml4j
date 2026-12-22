let () = print_endline (Digestif.SHA256.to_hex (Digestif.SHA256.digest_string "abc"))
