(* qcheck: generators, properties, shrinking, with a fixed seed. *)
open QCheck2

let report name print r =
  match QCheck2.TestResult.get_state r with
  | QCheck2.TestResult.Success -> Printf.printf "%s: ok (%d tests)\n" name (QCheck2.TestResult.get_count r)
  | Failed { instances } ->
      List.iter (fun (c : _ QCheck2.TestResult.counter_ex) ->
          Printf.printf "%s: failed, shrunk %d times to %s\n" name c.shrink_steps (print c.instance))
        instances
  | _ -> Printf.printf "%s: error\n" name

let check ?(count = 100) name print gen prop =
  let cell = Test.make_cell ~name ~count ~print gen prop in
  report name print (Test.check_cell ~rand:(Random.State.make [| 42 |]) cell)

let () =
  check ~count:500 "rev involutive" Print.(list int) Gen.(list small_int) (fun l -> List.rev (List.rev l) = l);
  check ~count:300 "sort idempotent" Print.(list int) Gen.(list int) (fun l ->
      let s = List.sort compare l in List.sort compare s = s);
  check ~count:200 "string concat length" Print.(pair string string) Gen.(pair string string) (fun (a, b) ->
      String.length (a ^ b) = String.length a + String.length b);
  check ~count:1000 "all lists are short (false)" Print.(list int) Gen.(list small_nat) (fun l -> List.length l < 5);
  check "sum below 100 (false)" Print.(pair int int) Gen.(pair (int_bound 1000) (int_bound 1000)) (fun (a, b) -> a + b < 100);
  let gen = Gen.(map2 (fun a b -> (a, b)) (int_range 1 6) (oneofl [ "a"; "b"; "c" ])) in
  let sample = Gen.generate ~rand:(Random.State.make [| 7 |]) ~n:5 gen in
  print_endline (String.concat " " (List.map (fun (a, b) -> string_of_int a ^ b) sample))
