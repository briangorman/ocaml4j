(* Base and Stdio: Jane Street's standard library replacement, with its ppx derivers *)
open! Base
open Stdio

type shape = Circle of float | Rect of { w : float; h : float } [@@deriving sexp, compare, equal, hash]
type point = { x : int; y : int } [@@deriving sexp, compare, hash]

let area = function Circle r -> Float.pi *. r *. r | Rect { w; h } -> w *. h

let () =
  let shapes = [ Circle 1.5; Rect { w = 2.; h = 3. }; Circle 0.5; Rect { w = 1.; h = 1. } ] in
  List.iter shapes ~f:(fun s -> printf "%s area=%.3f\n" (Sexp.to_string (sexp_of_shape s)) (area s));
  let sorted = List.sort shapes ~compare:compare_shape in
  printf "sorted: %s\n" (Sexp.to_string_hum (List.sexp_of_t sexp_of_shape sorted));
  printf "equal: %b %b\n" (equal_shape (Circle 1.) (Circle 1.)) (equal_shape (Circle 1.) (Circle 2.));
  printf "of_sexp: %s\n" (Sexp.to_string (sexp_of_shape (shape_of_sexp (Parsexp.Single.parse_string_exn "(Rect (w 4) (h 5))"))));
  (* Map, Set, Hashtbl with first-class comparators *)
  let m = Map.of_alist_exn (module String) [ "one", 1; "two", 2; "three", 3 ] in
  let m = Map.update m "two" ~f:(function Some v -> v * 10 | None -> 0) in
  printf "map: %s\n" (Sexp.to_string (Map.sexp_of_m__t (module String) Int.sexp_of_t m));
  let s = Set.of_list (module Int) [ 5; 3; 9; 3; 1 ] in
  printf "set: %s max=%d\n" (String.concat ~sep:"," (List.map (Set.to_list s) ~f:Int.to_string))
    (Option.value_exn (Set.max_elt s));
  let h = Hashtbl.create (module String) in
  List.iter (String.split "the quick brown fox jumps over the lazy dog the end" ~on:' ') ~f:(fun w ->
    Hashtbl.update h w ~f:(function None -> 1 | Some n -> n + 1));
  printf "counts: %s\n"
    (List.sort (Hashtbl.to_alist h) ~compare:[%compare: string * int]
     |> List.map ~f:(fun (w, n) -> w ^ "=" ^ Int.to_string n) |> String.concat ~sep:" ");
  let ph = Hashtbl.create (module struct type t = point [@@deriving sexp_of, compare, hash] end) in
  Hashtbl.set ph ~key:{ x = 1; y = 2 } ~data:"a";
  printf "point table: %s\n" (Option.value (Hashtbl.find ph { x = 1; y = 2 }) ~default:"-");
  printf "hash stable: %b\n" (hash_point { x = 3; y = 4 } = hash_point { x = 3; y = 4 });
  (* Sequence, Result, Or_error, Int63, String functions *)
  let primes = Sequence.unfold ~init:2 ~f:(fun n -> Some (n, n + 1))
               |> Sequence.filter ~f:(fun n -> List.for_all (List.range 2 n) ~f:(fun d -> n % d <> 0))
               |> Fn.flip Sequence.take 10 |> Sequence.to_list in
  printf "primes: %s\n" (Sexp.to_string ([%sexp_of: int list] primes));
  let parse s = Or_error.try_with (fun () -> Int.of_string s) in
  List.iter [ "42"; "x1" ] ~f:(fun s ->
    match parse s with Ok n -> printf "parsed %d\n" n | Error e -> printf "error %s\n" (Error.to_string_hum e));
  printf "int63: %s\n" (Int63.to_string (Int63.( * ) (Int63.of_int 1_000_000_007) (Int63.of_int 1_000_000_007)));
  printf "strings: %s %s %b\n" (String.uppercase "base") (String.strip "  pad  ") (String.is_prefix "prefix" ~prefix:"pre");
  printf "float: %s %s\n" (Float.to_string_hum ~decimals:3 Float.pi) (Float.to_string (Float.round_down 2.7));
  let r = List.fold_result [ 1; 2; 3 ] ~init:0 ~f:(fun acc x -> if x > 2 then Error x else Ok (acc + x)) in
  printf "fold_result: %s\n" (match r with Ok n -> "ok " ^ Int.to_string n | Error x -> "stopped at " ^ Int.to_string x);
  (* exceptions with sexps *)
  (try Error.raise (Error.create_s [%message "custom failure" ~n:(5 : int) ~s:"five"])
   with e -> printf "exn: %s\n" (Sexp.to_string (Exn.sexp_of_t e)));
  Out_channel.flush stdout
