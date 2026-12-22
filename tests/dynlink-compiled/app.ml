let registry : (string * (int -> int)) list ref = ref []
let register name f = registry := (name, f) :: !registry
(* a typed record of the program, which a plugin makes too *)
type counter = { mutable label : string; mutable hits : int; mutable seen : string }
let counters : counter list ref = ref []
let note c = c.hits <- c.hits + 1; counters := c :: !counters
