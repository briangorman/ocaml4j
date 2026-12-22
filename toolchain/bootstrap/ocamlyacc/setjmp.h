/* setjmp.h for wasm32-wasi without the exception-handling proposal: enough for OCaml's headers
   (caml/fail.h declares a jmp_buf). ocamlyacc never calls setjmp. */
#ifndef OCAMLJ_WASM_SETJMP_H
#define OCAMLJ_WASM_SETJMP_H
typedef long jmp_buf[8];
typedef long sigjmp_buf[8];
int setjmp(jmp_buf env);
_Noreturn void longjmp(jmp_buf env, int val);
#define sigsetjmp(env, save) setjmp(env)
#define siglongjmp(env, val) longjmp(env, val)
#endif
