let rec eval = function
  | Ast.Num n -> n
  | Ast.Add (a, b) -> eval a + eval b
  | Ast.Mul (a, b) -> eval a * eval b
  | Ast.Neg e -> - (eval e)

let () =
  List.iter (fun s ->
    let e = Parser.main Lexer.token (Lexing.from_string s) in
    Printf.printf "%s => %s = %d\n" s (Sexplib0.Sexp.to_string (Ast.sexp_of_expr e)) (eval e))
    [ "1 + 2 * 3"; "(1 + 2) * 3"; "-4 - -2" ]
