(* Port of Renaissance's mnemonics and par-mnemonics workload (MnemonicsCoderWithStream.java,
   renaissance-benchmarks/renaissance v0.16.2; Copyright 2019, Charles University in Prague,
   Johannes Kepler University Linz, Università della Svizzera italiana, Universidad Privada
   Boliviana; MIT License, see ../../LICENSE.MIT): every way to write a phone number as words
   of a dictionary. As the
   original, the map from digit strings to words is rebuilt on every call of [encode], and the
   phrases built from [current] (always empty) are carried along. *)

module SS = Set.Make (String)
module SM = Map.Make (String)

let mnemonics = [ ('2', "ABC"); ('3', "DEF"); ('4', "GHI"); ('5', "JKL"); ('6', "MNO"); ('7', "PQRS"); ('8', "TUV"); ('9', "WXYZ") ]

(* 'A' .. 'Z' to '2' .. '9' *)
let char_code =
  let t = Array.make 256 '\000' in
  List.iter (fun (digit, letters) -> String.iter (fun c -> t.(Char.code c) <- digit) letters) mnemonics;
  t

(* "Java" -> "5282" *)
let word_code word = String.map (fun c -> char_code.(Char.code (Char.uppercase_ascii c))) word

(* digit strings to the words that represent them *)
let words_for_num words =
  List.fold_left
    (fun m w -> SM.update (word_code w) (function None -> Some [ w ] | Some ws -> Some (w :: ws)) m)
    SM.empty words

(* the phrases of [number], for one dictionary word [x] that ends it *)
let rec phrases words number current x =
  let rest = String.sub number 0 (String.length number - String.length x) in
  let intermediate = encode words rest (SS.map (fun y -> x ^ y) current) in
  if String.length x = String.length number then SS.singleton x
  else SS.map (fun y -> y ^ " " ^ x) intermediate

and encode words number current =
  SM.fold
    (fun code ws acc ->
      if String.ends_with ~suffix:code number then
        List.fold_left (fun acc x -> SS.union (phrases words number current x) acc) acc ws
      else acc)
    (words_for_num words) SS.empty

let translate words number = encode words number SS.empty

(* par-mnemonics: the words that end the number are encoded in parallel (as the parallel stream
   of parallelEncode), by a domain per available core taking them in turn *)
let parallel_translate words number =
  let candidates =
    SM.fold
      (fun code ws acc -> if String.ends_with ~suffix:code number then List.rev_append ws acc else acc)
      (words_for_num words) []
    |> Array.of_list
  in
  let n = Array.length candidates in
  let results = Array.make n SS.empty in
  let next = Atomic.make 0 in
  let rec work () =
    let i = Atomic.fetch_and_add next 1 in
    if i < n then begin
      results.(i) <- phrases words number SS.empty candidates.(i);
      work ()
    end
  in
  let helpers = List.init (max 0 (min n (Domain.recommended_domain_count ()) - 1)) (fun _ -> Domain.spawn work) in
  work ();
  List.iter Domain.join helpers;
  Array.fold_left SS.union SS.empty results
