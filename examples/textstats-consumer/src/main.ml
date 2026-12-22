let text = "A man, a plan, a canal: Panama"

let () =
  Printf.printf "words: %s\n" (String.concat "|" (Textstats.words text));
  Printf.printf "count %d, longest %S, mean %.3f, palindrome %b\n" (Textstats.word_count text)
    (Textstats.longest_word text) (Textstats.mean_length text) (Textstats.is_palindrome text)
