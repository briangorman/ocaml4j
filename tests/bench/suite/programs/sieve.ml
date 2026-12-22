(* From the OCaml 5.2.1 distribution, testsuite/tests/misc/sieve.ml (LGPL-2.1 with the
   OCaml linking exception); its driver is replaced by Bench.run. *)

(* Eratosthene's sieve *)

(* interval min max = [min; min+1; ...; max-1; max] *)

let rec interval min max =
  if min > max then [] else min :: interval (min + 1) max


(* filter p L returns the list of the elements in list L
   that satisfy predicate p *)

let rec filter p = function
     []  -> []
  | a::r -> if p a then a :: filter p r else filter p r


(* Application: removing all numbers multiple of n from a list of integers *)

let remove_multiples_of n =
  filter (fun m -> m mod n <> 0)


(* The sieve itself *)

let sieve max =
  let rec filter_again = function
     [] -> []
  | n::r as l ->
      if n*n > max then l else n :: filter_again (remove_multiples_of n r)
  in
    filter_again (interval 2 max)


let rec do_list f = function
    [] -> ()
  | a::l -> f a; do_list f l

let () =
  Bench.run (fun () ->
    let primes = ref 0 and sum = ref 0 in
    for _ = 1 to 4 do
      primes := 0; sum := 0;
      do_list (fun n -> incr primes; sum := !sum + n) (sieve 200000)
    done;
    Printf.sprintf "%d primes, sum %d\n" !primes !sum)
