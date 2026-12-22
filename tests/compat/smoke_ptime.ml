let () =
  match Ptime.of_date_time ((2026, 12, 1), ((10, 30, 0), 0)) with
  | Some t -> print_endline (Ptime.to_rfc3339 t); Printf.printf "%.0f\n" (Ptime.to_float_s t)
  | None -> print_endline "invalid"
