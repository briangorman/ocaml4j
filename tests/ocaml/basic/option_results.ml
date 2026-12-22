(* Functions that return options to callers that only match them, and equality functions as
   arguments: the compiled backend has special versions of both. *)
let keep = Sys.opaque_identity

let rec find p = function [] -> None | x :: l -> if p x then Some x else find p l
let checked n = if n < 0 then invalid_arg "neg" else if n = 0 then None else Some (n * 2)
let via n = if n > 100 then checked (n - 100) else checked n
let caught f x = try Some (f x) with Not_found -> None | Failure m -> if m = "" then raise Exit else None
let nested n = if n = 0 then None else Some (checked n)
let const = function 0 -> Some 10 | 1 -> None | 2 -> Some 20 | _ -> None
let flt x = if x > 0. then Some (sqrt x) else None
let logged n = print_endline "called"; if n > 0 then Some n else None

type t = Nothing | One of string | Two of int * int
let variant n = if n = 0 then Nothing else One (string_of_int n)
let variant2 n = if n = 0 then Nothing else if n = 1 then Two (n, n) else One "o"

let rec even n = if n = 0 then Some "even" else odd (n - 1)
and odd n = if n = 0 then None else even (n - 1)

let show = function None -> "None" | Some n -> string_of_int n
let () =
  (match find (fun x -> x > 2) (keep [ 1; 2; 3; 4 ]) with Some x -> Printf.printf "%d\n" x | None -> print_endline "none");
  (match find (fun x -> x > 9) (keep [ 1 ]) with Some x -> Printf.printf "%d\n" x | None -> print_endline "none");
  (match find (fun _ -> true) (keep [ None ]) with Some None -> print_endline "some none" | _ -> print_endline "wrong");
  List.iter (fun n -> match via n with Some m -> Printf.printf "%d\n" m | None -> print_endline "zero") [ 0; 5; 100; 103 ];
  (try match checked (keep (-1)) with Some _ | None -> print_endline "wrong" with Invalid_argument m -> print_endline m);
  List.iter (fun n -> match nested n with None -> print_endline "n" | Some None -> print_endline "sn" | Some (Some k) -> Printf.printf "ss %d\n" k) [ 0; 1 ];
  List.iter (fun n -> match const n with None -> print_endline "n" | Some k -> Printf.printf "c %d\n" k) [ 0; 1; 2; 3 ];
  (match caught (Hashtbl.find (Hashtbl.create 1)) (keep 1) with None -> print_endline "nf" | Some () -> ());
  (try match caught failwith "" with None -> print_endline "wrong" | Some () -> () with Exit -> print_endline "exit");
  (match caught Fun.id (keep Not_found) with Some e -> print_endline (Printexc.to_string e) | None -> print_endline "wrong");
  (match flt (keep 4.) with Some f -> Printf.printf "%g\n" f | None -> ());
  if logged (keep 1) = None then print_endline "wrong";
  ignore (logged 0);
  (match logged (keep 2) with Some _ -> print_endline "two" | None -> ());
  (match variant (keep 3) with Nothing -> () | One s -> print_endline s | Two _ -> print_endline "wrong");
  (match variant2 (keep 1) with Nothing -> () | One s -> print_endline s | Two (a, b) -> Printf.printf "%d %d\n" a b);
  (* the result also escapes *)
  let r = checked (keep 4) in
  (match r with Some n -> Printf.printf "%d %s\n" n (show r) | None -> ());
  (match even (keep 1_000_000) with Some s -> print_endline s | None -> print_endline "odd");
  (* through a closure, and partially applied *)
  print_endline (String.concat " " (List.map show (List.map (keep via) [ 0; 1; 2 ])));
  (* an option made by the branches of a binding *)
  for i = 0 to 3 do
    let o = if i = 0 then None else if i = 1 then Some i else checked (i - 2) in
    match o with Some n -> Printf.printf "b %d\n" n | None -> print_endline "b"
  done

(* Hashtbl and the standard library's own options *)
let () =
  let h = Hashtbl.create 8 in
  for i = 0 to 9 do Hashtbl.replace h i (if i mod 2 = 0 then Some i else None) done;
  for i = 8 to 11 do
    match Hashtbl.find_opt h i with Some (Some n) -> Printf.printf "%d\n" n | Some None -> print_endline "sn" | None -> print_endline "n"
  done;
  (match List.find_opt (fun x -> x = keep nan) [ nan ] with Some _ -> print_endline "wrong" | None -> print_endline "nan");
  (match String.index_opt (keep "abc") 'c' with Some i -> Printf.printf "%d\n" i | None -> ());
  match int_of_string_opt (keep "zz") with Some _ -> print_endline "wrong" | None -> print_endline "bad"

let mem eq x l = List.exists (fun y -> eq x y) l
let count eq x a =
  let n = ref 0 in
  for i = 0 to Array.length a - 1 do if eq x a.(i) then incr n done;
  !n
let traced a b = print_endline "eq"; a = b
let () =
  let s = keep "a" and a = [| 1; 2; 1 |] in
  Printf.printf "%b %b %b\n" (mem ( == ) s [ "b"; s ]) (mem ( == ) s [ String.make 1 'a' ]) (mem ( = ) s [ String.make 1 'a' ]);
  Printf.printf "%b %b %b\n" (mem Int.equal 3 [ 1; 3 ]) (mem (fun (a : int) b -> a = b) 4 [ 1; 3 ]) (mem ( != ) s [ s ]);
  Printf.printf "%b %b\n" (mem (fun (a : int) b -> b = a) 1 [ 1 ]) (mem Float.equal nan [ nan ]);
  Printf.printf "%b %b\n" (mem (fun a b -> a == b) 1.5 [ 1.5 ]  || true) (mem Int64.equal 5L [ Int64.add 2L 3L ]);
  Printf.printf "%d %d %d\n" (count ( == ) 1 a) (count Int.equal 1 a) (count traced 2 a);
  Printf.printf "%b\n" (mem (fun a -> if a = 1 then ( = ) 1 else fun _ -> true) 1 [ 2 ]);
  (try ignore (mem (fun _ _ -> raise Exit) 1 [ 1 ]) with Exit -> print_endline "exit")

(* A buffer whose length is read again after a call or a store that may change it *)
type 'a buf = { mutable data : 'a array; mutable len : int }
let grow b x = if b.len = Array.length b.data then b.data <- Array.append b.data (Array.make (1 + Array.length b.data) x)
let push b x =
  if Array.length b.data = 0 then b.data <- Array.make 1 x
  else if b.len >= Array.length b.data && (grow b x; Array.length b.data > b.len) then print_string "g";
  if Array.length b.data > b.len then b.data.(b.len) <- x;
  b.len <- b.len + 1
let () =
  let b = { data = [||]; len = 0 } in
  for i = 1 to 20 do push b i done;
  Printf.printf "\n%d %d %d\n" b.len (Array.length b.data) (Array.fold_left ( + ) 0 (Array.sub b.data 0 b.len))

(* The payload's own call is not a tail call, even where the function returns the payload itself *)
let[@inline never] map f o = match o with None -> None | Some x -> Some (f x)
let[@inline never] either f g b x = if b then Some (f x && g x) else if x = 0 then None else Some (f x)
let[@inline never] run n =
  let sum = ref 0 and hits = ref 0 in
  for i = 1 to n do
    (match map (keep succ) (keep (Some i)) with Some n -> sum := !sum + n | None -> ());
    match either (keep (fun x -> x > 2)) (keep (fun x -> x land 1 = 0)) (i land 3 = 0) (i land 7) with
    | Some true -> incr hits | Some false -> decr hits | None -> sum := !sum + 1
  done;
  Printf.printf "%d %d\n" !sum !hits
let () = run (keep 5_000)
