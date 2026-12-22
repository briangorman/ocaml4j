(* Port of Are We Fast Yet's CD (benchmarks/Java/src/CD.java and cd/; Copyright (c) 2001-2016
   Stefan Marr, MIT License, see ../LICENSE), a collision detector for aircraft, after the CDx
   benchmark.

   The red-black tree is a functor over the key's ordering, its nodes a variant ([Nil] for
   Java's null) with mutable fields; [put], [get] and [remove] return an option where Java
   returns a value or null. *)

open Som

let min_x = 0.0
let min_y = 0.0
let max_x = 1000.0
let max_y = 1000.0
let min_z = 0.0
let max_z = 10.0
let proximity_radius = 1.0
let good_voxel_size = proximity_radius *. 2.0

type vector2d = { x : float; y : float }
type vector3d = { x : float; y : float; z : float }

let plus2 (a : vector2d) (b : vector2d) = { x = a.x +. b.x; y = a.y +. b.y }
let minus2 (a : vector2d) (b : vector2d) = { x = a.x -. b.x; y = a.y -. b.y }

let compare_numbers (a : float) b =
  if a = b then 0 else if a < b then -1 else if a > b then 1 else if a = a then 1 else -1

let compare2 (a : vector2d) (b : vector2d) =
  let result = compare_numbers a.x b.x in
  if result <> 0 then result else compare_numbers a.y b.y

let plus3 (a : vector3d) (b : vector3d) = { x = a.x +. b.x; y = a.y +. b.y; z = a.z +. b.z }
let minus3 (a : vector3d) (b : vector3d) = { x = a.x -. b.x; y = a.y -. b.y; z = a.z -. b.z }
let dot (a : vector3d) (b : vector3d) = (a.x *. b.x) +. (a.y *. b.y) +. (a.z *. b.z)
let squared_magnitude a = dot a a
let magnitude a = sqrt (squared_magnitude a)
let times (a : vector3d) amount = { x = a.x *. amount; y = a.y *. amount; z = a.z *. amount }

type call_sign = { value : int }

let compare_call_sign a b = if a.value = b.value then 0 else if a.value < b.value then -1 else 1

module Red_black_tree (K : sig
  type t

  val compare : t -> t -> int
end) =
struct
  type color = Red | Black

  type 'v node =
    | Nil
    | Node of {
        key : K.t;
        mutable value : 'v;
        mutable left : 'v node;
        mutable right : 'v node;
        mutable parent : 'v node;
        mutable color : color;
      }

  type 'v t = { mutable root : 'v node }

  let create () = { root = Nil }
  let left = function Node n -> n.left | Nil -> Nil
  let right = function Node n -> n.right | Nil -> Nil
  let parent = function Node n -> n.parent | Nil -> Nil
  let color = function Node n -> n.color | Nil -> Black
  let set_left x v = match x with Node n -> n.left <- v | Nil -> ()
  let set_right x v = match x with Node n -> n.right <- v | Nil -> ()
  let set_parent x v = match x with Node n -> n.parent <- v | Nil -> ()
  let set_color x c = match x with Node n -> n.color <- c | Nil -> ()

  let tree_minimum x =
    let rec go current = match left current with Nil -> current | l -> go l in
    go x

  let successor x =
    if right x != Nil then tree_minimum (right x)
    else
      let rec go x y = if y != Nil && x == right y then go y (parent y) else y in
      go x (parent x)

  let find_node t key =
    let rec go current =
      match current with
      | Nil -> Nil
      | Node n ->
          let comparison_result = K.compare key n.key in
          if comparison_result = 0 then current else if comparison_result < 0 then go n.left else go n.right
    in
    go t.root

  let left_rotate t x =
    let y = right x in
    set_right x (left y);
    if left y != Nil then set_parent (left y) x;
    set_parent y (parent x);
    if parent x == Nil then t.root <- y
    else if x == left (parent x) then set_left (parent x) y
    else set_right (parent x) y;
    set_left y x;
    set_parent x y;
    y

  let right_rotate t y =
    let x = left y in
    set_left y (right x);
    if right x != Nil then set_parent (right x) y;
    set_parent x (parent y);
    if parent y == Nil then t.root <- x
    else if y == left (parent y) then set_left (parent y) x
    else set_right (parent y) x;
    set_right x y;
    set_parent y x;
    x

  (* Java's treeInsert: [Error old] for an existing key, [Ok node] for a new one *)
  let tree_insert t key value =
    let rec go y x =
      match x with
      | Node n ->
          let comparison_result = K.compare key n.key in
          if comparison_result < 0 then go x n.left
          else if comparison_result > 0 then go x n.right
          else begin
            let old_value = n.value in
            n.value <- value;
            Error old_value
          end
      | Nil ->
          let z = Node { key; value; left = Nil; right = Nil; parent = y; color = Red } in
          (match y with
          | Nil -> t.root <- z
          | Node yn -> if K.compare key yn.key < 0 then yn.left <- z else yn.right <- z);
          Ok z
    in
    go Nil t.root

  let put t key value =
    match tree_insert t key value with
    | Error old_value -> Some old_value
    | Ok new_node ->
        let x = ref new_node in
        while !x != t.root && color (parent !x) = Red do
          if parent !x == left (parent (parent !x)) then begin
            let y = right (parent (parent !x)) in
            if y != Nil && color y = Red then begin
              set_color (parent !x) Black;
              set_color y Black;
              set_color (parent (parent !x)) Red;
              x := parent (parent !x)
            end
            else begin
              if !x == right (parent !x) then begin
                x := parent !x;
                ignore (left_rotate t !x)
              end;
              set_color (parent !x) Black;
              set_color (parent (parent !x)) Red;
              ignore (right_rotate t (parent (parent !x)))
            end
          end
          else begin
            let y = left (parent (parent !x)) in
            if y != Nil && color y = Red then begin
              set_color (parent !x) Black;
              set_color y Black;
              set_color (parent (parent !x)) Red;
              x := parent (parent !x)
            end
            else begin
              if !x == left (parent !x) then begin
                x := parent !x;
                ignore (right_rotate t !x)
              end;
              set_color (parent !x) Black;
              set_color (parent (parent !x)) Red;
              ignore (left_rotate t (parent (parent !x)))
            end
          end
        done;
        set_color t.root Black;
        None

  let remove_fixup t x x_parent =
    let x = ref x and x_parent = ref x_parent in
    while !x != t.root && (!x == Nil || color !x = Black) do
      if !x == left !x_parent then begin
        let w = ref (right !x_parent) in
        if color !w = Red then begin
          set_color !w Black;
          set_color !x_parent Red;
          ignore (left_rotate t !x_parent);
          w := right !x_parent
        end;
        if (left !w == Nil || color (left !w) = Black) && (right !w == Nil || color (right !w) = Black) then begin
          set_color !w Red;
          x := !x_parent;
          x_parent := parent !x
        end
        else begin
          if right !w == Nil || color (right !w) = Black then begin
            set_color (left !w) Black;
            set_color !w Red;
            ignore (right_rotate t !w);
            w := right !x_parent
          end;
          set_color !w (color !x_parent);
          set_color !x_parent Black;
          if right !w != Nil then set_color (right !w) Black;
          ignore (left_rotate t !x_parent);
          x := t.root;
          x_parent := parent !x
        end
      end
      else begin
        let w = ref (left !x_parent) in
        if color !w = Red then begin
          set_color !w Black;
          set_color !x_parent Red;
          ignore (right_rotate t !x_parent);
          w := left !x_parent
        end;
        if (right !w == Nil || color (right !w) = Black) && (left !w == Nil || color (left !w) = Black) then begin
          set_color !w Red;
          x := !x_parent;
          x_parent := parent !x
        end
        else begin
          if left !w == Nil || color (left !w) = Black then begin
            set_color (right !w) Black;
            set_color !w Red;
            ignore (left_rotate t !w);
            w := left !x_parent
          end;
          set_color !w (color !x_parent);
          set_color !x_parent Black;
          if left !w != Nil then set_color (left !w) Black;
          ignore (right_rotate t !x_parent);
          x := t.root;
          x_parent := parent !x
        end
      end
    done;
    if !x != Nil then set_color !x Black

  let remove t key =
    match find_node t key with
    | Nil -> None
    | Node zn as z ->
        let y = if zn.left == Nil || zn.right == Nil then z else successor z in
        let x = if left y != Nil then left y else right y in
        let x_parent =
          if x != Nil then begin
            set_parent x (parent y);
            parent x
          end
          else parent y
        in
        if parent y == Nil then t.root <- x
        else if y == left (parent y) then set_left (parent y) x
        else set_right (parent y) x;
        if y != z then begin
          if color y = Black then remove_fixup t x x_parent;
          set_parent y zn.parent;
          set_color y zn.color;
          set_left y zn.left;
          set_right y zn.right;
          if zn.left != Nil then set_parent zn.left y;
          if zn.right != Nil then set_parent zn.right y;
          if zn.parent != Nil then begin
            if left zn.parent == z then set_left zn.parent y else set_right zn.parent y
          end
          else t.root <- y
        end
        else if color y = Black then remove_fixup t x x_parent;
        Some zn.value

  let get t key = match find_node t key with Nil -> None | Node n -> Some n.value

  (* Java's forEach gives the function an Entry(key, value) *)
  let for_each t fn =
    if t.root != Nil then begin
      let rec go current =
        match current with
        | Nil -> ()
        | Node n ->
            fn n.key n.value;
            go (successor current)
      in
      go (tree_minimum t.root)
    end
end

module Call_sign_tree = Red_black_tree (struct
  type t = call_sign

  let compare = compare_call_sign
end)

module Voxel_tree = Red_black_tree (struct
  type t = vector2d

  let compare = compare2
end)

type aircraft = { callsign : call_sign; position : vector3d }
type motion = { callsign : call_sign; pos_one : vector3d; pos_two : vector3d }
type collision = { aircraft_a : call_sign; aircraft_b : call_sign; position : vector3d }

let delta m = minus3 m.pos_two m.pos_one

let find_intersection m other =
  let init1 = m.pos_one and init2 = other.pos_one in
  let vec1 = delta m and vec2 = delta other in
  let radius = proximity_radius in
  let a = squared_magnitude (minus3 vec2 vec1) in
  if a <> 0.0 then begin
    let b = 2.0 *. dot (minus3 init1 init2) (minus3 vec1 vec2) in
    let c = (-.radius *. radius) +. squared_magnitude (minus3 init2 init1) in
    let discr = (b *. b) -. (4.0 *. a *. c) in
    if discr < 0.0 then None
    else
      let v1 = (-.b -. sqrt discr) /. (2.0 *. a) in
      let v2 = (-.b +. sqrt discr) /. (2.0 *. a) in
      if v1 <= v2 && ((v1 <= 1.0 && 1.0 <= v2) || (v1 <= 0.0 && 0.0 <= v2) || (0.0 <= v1 && v2 <= 1.0)) then begin
        let v = if v1 <= 0.0 then 0.0 else v1 in
        let result1 = plus3 init1 (times vec1 v) in
        let result2 = plus3 init2 (times vec2 v) in
        let result = times (plus3 result1 result2) 0.5 in
        if result.x >= min_x && result.x <= max_x && result.y >= min_y && result.y <= max_y && result.z >= min_z
           && result.z <= max_z
        then Some result
        else None
      end
      else None
  end
  else
    let dist = magnitude (minus3 init2 init1) in
    if dist <= radius then Some (times (plus3 init1 init2) 0.5) else None

let is_in_voxel (voxel : vector2d) motion =
  if voxel.x > max_x || voxel.x < min_x || voxel.y > max_y || voxel.y < min_y then false
  else begin
    let init = motion.pos_one and fin = motion.pos_two in
    let v_s = good_voxel_size and r = proximity_radius /. 2.0 in
    let v_x = voxel.x and x0 = init.x and xv = fin.x -. init.x in
    let v_y = voxel.y and y0 = init.y and yv = fin.y -. init.y in
    let low_x = (v_x -. r -. x0) /. xv and high_x = (v_x +. v_s +. r -. x0) /. xv in
    let low_x, high_x = if xv < 0.0 then (high_x, low_x) else (low_x, high_x) in
    let low_y = (v_y -. r -. y0) /. yv and high_y = (v_y +. v_s +. r -. y0) /. yv in
    let low_y, high_y = if yv < 0.0 then (high_y, low_y) else (low_y, high_y) in
    ((xv = 0.0 && v_x <= x0 +. r && x0 -. r <= v_x +. v_s)
    || (low_x <= 1.0 && 1.0 <= high_x)
    || (low_x <= 0.0 && 0.0 <= high_x)
    || (0.0 <= low_x && high_x <= 1.0))
    && ((yv = 0.0 && v_y <= y0 +. r && y0 -. r <= v_y +. v_s)
       || (low_y <= 1.0 && 1.0 <= high_y)
       || (low_y <= 0.0 && 0.0 <= high_y)
       || (0.0 <= low_y && high_y <= 1.0))
    && (xv = 0.0 || yv = 0.0
       || (low_y <= high_x && high_x <= high_y)
       || (low_y <= low_x && low_x <= high_y)
       || (low_x <= low_y && high_y <= high_x))
  end

let horizontal : vector2d = { x = good_voxel_size; y = 0.0 }
let vertical : vector2d = { x = 0.0; y = good_voxel_size }

let put_into_map voxel_map voxel motion =
  let array =
    match Voxel_tree.get voxel_map voxel with
    | Some array -> array
    | None ->
        let array = Vector.create () in
        ignore (Voxel_tree.put voxel_map voxel array);
        array
  in
  Vector.append array motion

let rec recurse voxel_map seen next_voxel motion =
  if is_in_voxel next_voxel motion then
    match Voxel_tree.put seen next_voxel true with
    | Some true -> ()
    | _ ->
        put_into_map voxel_map next_voxel motion;
        recurse voxel_map seen (minus2 next_voxel horizontal) motion;
        recurse voxel_map seen (plus2 next_voxel horizontal) motion;
        recurse voxel_map seen (minus2 next_voxel vertical) motion;
        recurse voxel_map seen (plus2 next_voxel vertical) motion;
        recurse voxel_map seen (minus2 (minus2 next_voxel horizontal) vertical) motion;
        recurse voxel_map seen (plus2 (minus2 next_voxel horizontal) vertical) motion;
        recurse voxel_map seen (minus2 (plus2 next_voxel horizontal) vertical) motion;
        recurse voxel_map seen (plus2 (plus2 next_voxel horizontal) vertical) motion

let voxel_hash (position : vector3d) : vector2d =
  let x_div = truncate (position.x /. good_voxel_size) and y_div = truncate (position.y /. good_voxel_size) in
  let x = good_voxel_size *. float_of_int x_div and y = good_voxel_size *. float_of_int y_div in
  let x = if position.x < 0. then x -. good_voxel_size else x in
  let y = if position.y < 0. then y -. good_voxel_size else y in
  { x; y }

let draw_motion_on_voxel_map voxel_map motion =
  let seen = Voxel_tree.create () in
  recurse voxel_map seen (voxel_hash motion.pos_one) motion

let reduce_collision_set motions =
  let voxel_map = Voxel_tree.create () in
  Vector.for_each motions (fun motion -> draw_motion_on_voxel_map voxel_map motion);
  let result = Vector.create () in
  Voxel_tree.for_each voxel_map (fun _ value -> if Vector.size value > 1 then Vector.append result value);
  result

let handle_new_frame state (frame : aircraft Vector.t) =
  let motions = Vector.create () in
  let seen = Call_sign_tree.create () in
  Vector.for_each frame (fun (aircraft : aircraft) ->
      let old_position = Call_sign_tree.put state aircraft.callsign aircraft.position in
      let new_position = aircraft.position in
      ignore (Call_sign_tree.put seen aircraft.callsign true);
      let old_position = match old_position with Some p -> p | None -> new_position in
      Vector.append motions { callsign = aircraft.callsign; pos_one = old_position; pos_two = new_position });
  let to_remove = Vector.create () in
  Call_sign_tree.for_each state (fun key _ ->
      match Call_sign_tree.get seen key with Some true -> () | _ -> Vector.append to_remove key);
  Vector.for_each to_remove (fun e -> ignore (Call_sign_tree.remove state e));
  let all_reduced = reduce_collision_set motions in
  let collisions = Vector.create () in
  Vector.for_each all_reduced (fun reduced ->
      for i = 0 to Vector.size reduced - 1 do
        let motion1 = Vector.at reduced i in
        for j = i + 1 to Vector.size reduced - 1 do
          let motion2 = Vector.at reduced j in
          match find_intersection motion1 motion2 with
          | Some collision ->
              Vector.append collisions
                { aircraft_a = motion1.callsign; aircraft_b = motion2.callsign; position = collision }
          | None -> ()
        done
      done);
  collisions

let simulate aircraft time =
  let frame = Vector.create () in
  let i = ref 0 in
  while !i < Vector.size aircraft do
    let fi = float_of_int !i in
    Vector.append frame
      { callsign = Vector.at aircraft !i; position = { x = time; y = (cos time *. 2.) +. (fi *. 3.); z = 10. } };
    Vector.append frame
      { callsign = Vector.at aircraft (!i + 1); position = { x = time; y = (sin time *. 2.) +. (fi *. 3.); z = 10. } };
    i := !i + 2
  done;
  frame

let benchmark num_aircrafts =
  let num_frames = 200 in
  let aircraft = Vector.create () in
  for i = 0 to num_aircrafts - 1 do
    Vector.append aircraft { value = i }
  done;
  let state = Call_sign_tree.create () in
  let actual_collisions = ref 0 in
  for i = 0 to num_frames - 1 do
    let time = float_of_int i /. 10.0 in
    let collisions = handle_new_frame state (simulate aircraft time) in
    actual_collisions := !actual_collisions + Vector.size collisions
  done;
  !actual_collisions

let verify_result actual_collisions num_aircrafts =
  match num_aircrafts with
  | 1000 -> actual_collisions = 14484
  | 500 -> actual_collisions = 14484
  | 250 -> actual_collisions = 10830
  | 200 -> actual_collisions = 8655
  | 100 -> actual_collisions = 4305
  | 10 -> actual_collisions = 390
  | 2 -> actual_collisions = 42
  | _ ->
      Printf.printf "No verification result for %d found\nResult is: %d\n" num_aircrafts actual_collisions;
      false

let make () =
  { Benchmark.inner_benchmark_loop = (fun inner_iterations -> verify_result (benchmark inner_iterations) inner_iterations) }
