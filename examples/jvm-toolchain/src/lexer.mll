{ open Parser }
rule token = parse
  | [' ' '\t' '\n'] { token lexbuf }
  | ['0'-'9']+ as n { INT (int_of_string n) }
  | '+' { PLUS } | '*' { TIMES } | '-' { MINUS }
  | '(' { LPAREN } | ')' { RPAREN }
  | eof { EOF }
