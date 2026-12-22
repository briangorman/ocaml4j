(* Port of Are We Fast Yet's Towers (benchmarks/Java/src/Towers.java; based on the SOM class
   library, MIT License, see ../LICENSE). A pile is a chain of disks, [No_disk] for Java's null. *)

type disk = No_disk | Disk of { size : int; mutable next : disk }
type t = { mutable piles : disk array; mutable moves_done : int }

let push_disk t disk pile =
  match disk with
  | No_disk -> ()
  | Disk d ->
      let top = t.piles.(pile) in
      (match top with
      | Disk top when d.size >= top.size -> failwith "Cannot put a big disk on a smaller one"
      | _ -> ());
      d.next <- top;
      t.piles.(pile) <- disk

let pop_disk_from t pile =
  match t.piles.(pile) with
  | No_disk -> failwith "Attempting to remove a disk from an empty pile"
  | Disk d as top ->
      t.piles.(pile) <- d.next;
      d.next <- No_disk;
      top

let move_top_disk t from_pile to_pile =
  push_disk t (pop_disk_from t from_pile) to_pile;
  t.moves_done <- t.moves_done + 1

let build_tower_at t pile disks =
  for i = disks downto 0 do
    push_disk t (Disk { size = i; next = No_disk }) pile
  done

let rec move_disks t disks from_pile to_pile =
  if disks = 1 then move_top_disk t from_pile to_pile
  else begin
    let other_pile = 3 - from_pile - to_pile in
    move_disks t (disks - 1) from_pile other_pile;
    move_top_disk t from_pile to_pile;
    move_disks t (disks - 1) other_pile to_pile
  end

let make () =
  let t = { piles = [||]; moves_done = 0 } in
  let benchmark () =
    t.piles <- Array.make 3 No_disk;
    build_tower_at t 0 13;
    t.moves_done <- 0;
    move_disks t 13 0 1;
    t.moves_done
  in
  Benchmark.make ~benchmark ~verify_result:(fun result -> result = 8191)
