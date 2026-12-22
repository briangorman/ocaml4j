%token <int> INT
%token PLUS TIMES MINUS LPAREN RPAREN EOF
%left PLUS MINUS
%left TIMES
%nonassoc UMINUS
%start <Ast.expr> main
%%
main: e = expr EOF { e }
expr:
  | i = INT { Ast.Num i }
  | LPAREN e = expr RPAREN { e }
  | a = expr PLUS b = expr { Ast.Add (a, b) }
  | a = expr TIMES b = expr { Ast.Mul (a, b) }
  | a = expr MINUS b = expr { Ast.Add (a, Ast.Neg b) }
  | MINUS e = expr %prec UMINUS { Ast.Neg e }
