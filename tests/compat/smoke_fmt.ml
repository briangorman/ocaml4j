let () =
  Fmt.pr "%a@." Fmt.(list ~sep:comma int) [1; 2; 3];
  Fmt.pr "@[<v 2>box:@,%a@]@." Fmt.(pair ~sep:(any " -> ") string float) ("pi", 3.14159);
  Fmt.pr "%a@." Fmt.(option ~none:(any "none") string) None
