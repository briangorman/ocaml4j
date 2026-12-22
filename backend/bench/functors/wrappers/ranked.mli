module type Score = sig val rank : int -> int end
module Make (S : Score) : sig
  exception Tie
  val choose : int list -> int
  val calls : int ref
end
module Middle (S : Score) : sig val choose : int list -> int end
