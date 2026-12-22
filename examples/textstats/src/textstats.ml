let words s =
  Str.split (Str.regexp "[^A-Za-z0-9]+") s

let word_count s = List.length (words s)

let longest_word s =
  List.fold_left (fun best w -> if String.length w > String.length best then w else best) "" (words s)

let mean_length s =
  match words s with
  | [] -> 0.
  | ws -> float_of_int (List.fold_left (fun n w -> n + String.length w) 0 ws) /. float_of_int (List.length ws)

let is_palindrome s =
  let c = String.lowercase_ascii (String.concat "" (words s)) in
  let n = String.length c in
  let rec go i = i >= n / 2 || (c.[i] = c.[n - 1 - i] && go (i + 1)) in
  go 0
