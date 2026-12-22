(* Shared between the main program and its plugins. *)
let plugins : (string * (int -> int)) list ref = ref []
let register name f = plugins := (name, f) :: !plugins
exception Plugin_error of string
