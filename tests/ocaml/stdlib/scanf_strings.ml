let report input =
  Scanf.bscanf input "%d/%s@; %B%n%l%N%!" (fun number word flag chars lines tokens ->
    Printf.printf "%d %S %b %d %d %d\n" number word flag chars lines tokens)

let () =
  let source = "123/abc;\ntrue" in
  report (Scanf.Scanning.from_string source);
  let i = ref 0 in
  let next () =
    if !i = String.length source then raise End_of_file;
    let c = source.[!i] in
    incr i;
    c
  in
  report (Scanf.Scanning.from_function next);
  let payload = String.make 2017 'x' in
  Scanf.sscanf payload "%s%!" (fun token -> assert (token = payload));
  Scanf.sscanf "\000" "%c%!" (fun c -> assert (c = '\000'));
  let bytes = Bytes.of_string "a1" in
  let input = Scanf.Scanning.from_string (Bytes.unsafe_to_string bytes) in
  Scanf.bscanf input "%0c%c" (fun a b -> assert (a = 'a' && b = 'a'));
  Bytes.set bytes 1 '9';
  Scanf.bscanf input "%d%!" (fun n -> assert (n = 9));
  assert (Scanf.sscanf_opt "" "%d" Fun.id = None);
  assert (Scanf.sscanf_opt "12!" "%d%!" Fun.id = None);
  print_endline "Scanf string inputs passed"
