(* Port of Are We Fast Yet's DeltaBlue (benchmarks/Java/src/DeltaBlue.java and deltablue/),
   derived from Mario Wolczko's Smalltalk version of the DeltaBlue constraint solver; see
   ../LICENSE.

   Java's class hierarchy of constraints (unary: edit and stay; binary: equality and scale) is
   one variant, with an inline record per kind, and each virtual method a match; [No_constraint]
   is Java's null. Strengths are looked up by symbol in identity dictionaries, as in Java. *)

open Som

type sym = { hash : int }

let absolute_strongest = { hash = 0 }
let required_sym = { hash = 1 }
let strong_preferred = { hash = 2 }
let preferred = { hash = 3 }
let strong_default = { hash = 4 }
let default = { hash = 5 }
let weak_default = { hash = 6 }
let absolute_weakest_sym = { hash = 7 }

type strength = { arithmetic_value : int; symbolic_value : sym }

module Sym_dictionary = Dictionary.Identity (struct
  type t = sym

  let custom_hash s = s.hash
end)

let strength_table =
  let t = Sym_dictionary.create () in
  Sym_dictionary.at_put t absolute_strongest (-10000);
  Sym_dictionary.at_put t required_sym (-800);
  Sym_dictionary.at_put t strong_preferred (-600);
  Sym_dictionary.at_put t preferred (-400);
  Sym_dictionary.at_put t strong_default (-200);
  Sym_dictionary.at_put t default 0;
  Sym_dictionary.at_put t weak_default 500;
  Sym_dictionary.at_put t absolute_weakest_sym 10000;
  t

let strength_constant =
  let c = Sym_dictionary.create () in
  Vector.for_each (Sym_dictionary.get_keys strength_table) (fun key ->
      Sym_dictionary.at_put c key
        { arithmetic_value = Option.get (Sym_dictionary.at strength_table key); symbolic_value = key });
  c

let strength_of sym = Option.get (Sym_dictionary.at strength_constant sym)
let absolute_weakest = strength_of absolute_weakest_sym
let required = strength_of required_sym
let same_as a b = a.arithmetic_value = b.arithmetic_value
let stronger a b = a.arithmetic_value < b.arithmetic_value
let weaker a b = a.arithmetic_value > b.arithmetic_value
let weakest a s = if weaker s a then s else a

type direction = Forward | Backward | Undetermined

type variable = {
  mutable value : int;
  constraints : constr Vector.t;
  mutable determined_by : constr;
  mutable mark : int;
  mutable walk_strength : strength;
  mutable stay : bool;
}

and constr =
  | No_constraint
  | Unary of { strength : strength; output : variable; mutable satisfied : bool; input : bool }
  | Equality of { strength : strength; v1 : variable; v2 : variable; mutable direction : direction }
  | Scale of {
      strength : strength;
      v1 : variable;
      v2 : variable;
      scale : variable;
      offset : variable;
      mutable direction : direction;
    }

let new_variable () =
  { value = 0; constraints = Vector.make 2; determined_by = No_constraint; mark = 0;
    walk_strength = absolute_weakest; stay = true }

let variable_value v =
  let var = new_variable () in
  var.value <- v;
  var

let remove_constraint v c =
  ignore (Vector.remove v.constraints c);
  if v.determined_by == c then v.determined_by <- No_constraint

let strength = function
  | Unary u -> u.strength
  | Equality b -> b.strength
  | Scale s -> s.strength
  | No_constraint -> invalid_arg "strength"

let is_input = function Unary u -> u.input | _ -> false

let is_satisfied = function
  | Unary u -> u.satisfied
  | Equality b -> b.direction <> Undetermined
  | Scale s -> s.direction <> Undetermined
  | No_constraint -> false

let add_to_graph c =
  match c with
  | Unary u ->
      Vector.append u.output.constraints c;
      u.satisfied <- false
  | Equality b ->
      Vector.append b.v1.constraints c;
      Vector.append b.v2.constraints c;
      b.direction <- Undetermined
  | Scale s ->
      Vector.append s.v1.constraints c;
      Vector.append s.v2.constraints c;
      Vector.append s.scale.constraints c;
      Vector.append s.offset.constraints c;
      s.direction <- Undetermined
  | No_constraint -> ()

let remove_from_graph c =
  match c with
  | Unary u ->
      remove_constraint u.output c;
      u.satisfied <- false
  | Equality b ->
      remove_constraint b.v1 c;
      remove_constraint b.v2 c;
      b.direction <- Undetermined
  | Scale s ->
      remove_constraint s.v1 c;
      remove_constraint s.v2 c;
      remove_constraint s.scale c;
      remove_constraint s.offset c;
      s.direction <- Undetermined
  | No_constraint -> ()

(* BinaryConstraint.chooseMethod *)
let binary_direction strength v1 v2 mark =
  if v1.mark = mark then
    if v2.mark <> mark && stronger strength v2.walk_strength then Forward else Undetermined
  else if v2.mark = mark then
    if v1.mark <> mark && stronger strength v1.walk_strength then Backward else Undetermined
  else if weaker v1.walk_strength v2.walk_strength then
    if stronger strength v1.walk_strength then Backward else Undetermined
  else if stronger strength v2.walk_strength then Forward
  else Undetermined

let choose_method c mark =
  match c with
  | Unary u -> u.satisfied <- u.output.mark <> mark && stronger u.strength u.output.walk_strength
  | Equality b -> b.direction <- binary_direction b.strength b.v1 b.v2 mark
  | Scale s -> s.direction <- binary_direction s.strength s.v1 s.v2 mark
  | No_constraint -> ()

let execute = function
  | Unary _ | No_constraint -> ()
  | Equality b -> if b.direction = Forward then b.v2.value <- b.v1.value else b.v1.value <- b.v2.value
  | Scale s ->
      if s.direction = Forward then s.v2.value <- (s.v1.value * s.scale.value) + s.offset.value
      else s.v1.value <- (s.v2.value - s.offset.value) / s.scale.value

let inputs_do c fn =
  match c with
  | Unary _ | No_constraint -> ()
  | Equality b -> if b.direction = Forward then fn b.v1 else fn b.v2
  | Scale s ->
      if s.direction = Forward then begin
        fn s.v1;
        fn s.scale;
        fn s.offset
      end
      else begin
        fn s.v2;
        fn s.scale;
        fn s.offset
      end

(* Java's ScaleConstraint does not override BinaryConstraint.inputsHasOne *)
let inputs_has_one c fn =
  match c with
  | Unary _ | No_constraint -> false
  | Equality b -> if b.direction = Forward then fn b.v1 else fn b.v2
  | Scale s -> if s.direction = Forward then fn s.v1 else fn s.v2

let inputs_known c mark =
  not (inputs_has_one c (fun v -> not (v.mark = mark || v.stay || v.determined_by == No_constraint)))

let mark_unsatisfied = function
  | Unary u -> u.satisfied <- false
  | Equality b -> b.direction <- Undetermined
  | Scale s -> s.direction <- Undetermined
  | No_constraint -> ()

let get_output = function
  | Unary u -> u.output
  | Equality b -> if b.direction = Forward then b.v2 else b.v1
  | Scale s -> if s.direction = Forward then s.v2 else s.v1
  | No_constraint -> invalid_arg "get_output"

let recalculate c =
  match c with
  | Unary u ->
      u.output.walk_strength <- u.strength;
      u.output.stay <- not u.input;
      if u.output.stay then execute c
  | Equality b ->
      let input, out = if b.direction = Forward then (b.v1, b.v2) else (b.v2, b.v1) in
      out.walk_strength <- weakest b.strength input.walk_strength;
      out.stay <- input.stay;
      if out.stay then execute c
  | Scale s ->
      let input, out = if s.direction = Forward then (s.v1, s.v2) else (s.v2, s.v1) in
      out.walk_strength <- weakest s.strength input.walk_strength;
      out.stay <- input.stay && s.scale.stay && s.offset.stay;
      if out.stay then execute c
  | No_constraint -> ()

type planner = { mutable current_mark : int }

let new_mark planner =
  planner.current_mark <- planner.current_mark + 1;
  planner.current_mark

let add_constraints_consuming_to v coll =
  let determining_c = v.determined_by in
  Vector.for_each v.constraints (fun c -> if c != determining_c && is_satisfied c then Vector.append coll c)

let constraints_consuming v fn =
  let determining_c = v.determined_by in
  Vector.for_each v.constraints (fun c -> if c != determining_c && is_satisfied c then fn c)

let remove_propagate_from out =
  let unsatisfied = Vector.create () in
  out.determined_by <- No_constraint;
  out.walk_strength <- absolute_weakest;
  out.stay <- true;
  let todo = Vector.with_ out in
  let rec loop () =
    match Vector.remove_first todo with
    | None -> ()
    | Some v ->
        Vector.for_each v.constraints (fun c -> if not (is_satisfied c) then Vector.append unsatisfied c);
        constraints_consuming v (fun c ->
            recalculate c;
            Vector.append todo (get_output c));
        loop ()
  in
  loop ();
  Vector.sort unsatisfied (fun c1 c2 -> if stronger (strength c1) (strength c2) then -1 else 1);
  unsatisfied

let rec satisfy c mark planner =
  choose_method c mark;
  if is_satisfied c then begin
    inputs_do c (fun i -> i.mark <- mark);
    let out = get_output c in
    let overridden = out.determined_by in
    if overridden != No_constraint then mark_unsatisfied overridden;
    out.determined_by <- c;
    if not (add_propagate planner c mark) then failwith "Cycle encountered";
    out.mark <- mark;
    overridden
  end
  else begin
    if same_as (strength c) required then failwith "Could not satisfy a required constraint";
    No_constraint
  end

and incremental_add planner c =
  let mark = new_mark planner in
  let overridden = ref (satisfy c mark planner) in
  while !overridden != No_constraint do
    overridden := satisfy !overridden mark planner
  done

and incremental_remove planner c =
  let out = get_output c in
  mark_unsatisfied c;
  remove_from_graph c;
  let unsatisfied = remove_propagate_from out in
  Vector.for_each unsatisfied (fun u -> incremental_add planner u)

and add_propagate planner c mark =
  let todo = Vector.with_ c in
  let rec loop () =
    match Vector.remove_first todo with
    | None -> true
    | Some d ->
        if (get_output d).mark = mark then begin
          incremental_remove planner c;
          false
        end
        else begin
          recalculate d;
          add_constraints_consuming_to (get_output d) todo;
          loop ()
        end
  in
  loop ()

let add_constraint planner c =
  add_to_graph c;
  incremental_add planner c;
  c

let destroy_constraint planner c =
  if is_satisfied c then incremental_remove planner c;
  remove_from_graph c

let unary v sym planner input =
  add_constraint planner (Unary { strength = strength_of sym; output = v; satisfied = false; input })

let edit_constraint v sym planner = unary v sym planner true
let stay_constraint v sym planner = unary v sym planner false

let equality_constraint v1 v2 sym planner =
  add_constraint planner (Equality { strength = strength_of sym; v1; v2; direction = Undetermined })

let scale_constraint src scale offset dest sym planner =
  add_constraint planner
    (Scale { strength = strength_of sym; v1 = src; v2 = dest; scale; offset; direction = Undetermined })

(* a plan: Java's Plan, a Vector of initial capacity 15 *)
let make_plan planner sources =
  let mark = new_mark planner in
  let plan = Vector.make 15 in
  let todo = sources in
  let rec loop () =
    match Vector.remove_first todo with
    | None -> ()
    | Some c ->
        if (get_output c).mark <> mark && inputs_known c mark then begin
          Vector.append plan c;
          (get_output c).mark <- mark;
          add_constraints_consuming_to (get_output c) todo
        end;
        loop ()
  in
  loop ();
  plan

let extract_plan_from_constraints planner constraints =
  let sources = Vector.create () in
  Vector.for_each constraints (fun c -> if is_input c && is_satisfied c then Vector.append sources c);
  make_plan planner sources

let execute_plan plan = Vector.for_each plan execute

let change planner var new_value =
  let edit_c = edit_constraint var preferred planner in
  let edit_v = Vector.with_ edit_c in
  let plan = extract_plan_from_constraints planner edit_v in
  for _ = 0 to 9 do
    var.value <- new_value;
    execute_plan plan
  done;
  destroy_constraint planner edit_c

let chain_test n =
  let planner = { current_mark = 1 } in
  let vars = Array.init (n + 1) (fun _ -> new_variable ()) in
  for i = 0 to n - 1 do
    ignore (equality_constraint vars.(i) vars.(i + 1) required_sym planner)
  done;
  ignore (stay_constraint vars.(n) strong_default planner);
  let edit_c = edit_constraint vars.(0) preferred planner in
  let edit_v = Vector.with_ edit_c in
  let plan = extract_plan_from_constraints planner edit_v in
  for i = 0 to 99 do
    vars.(0).value <- i;
    execute_plan plan;
    if vars.(n).value <> i then failwith "Chain test failed!"
  done;
  destroy_constraint planner edit_c

let projection_test n =
  let planner = { current_mark = 1 } in
  let dests = Vector.create () in
  let scale = variable_value 10 and offset = variable_value 1000 in
  let src = ref (new_variable ()) and dst = ref (new_variable ()) in
  for i = 1 to n do
    src := variable_value i;
    dst := variable_value i;
    Vector.append dests !dst;
    ignore (stay_constraint !src default planner);
    ignore (scale_constraint !src scale offset !dst required_sym planner)
  done;
  change planner !src 17;
  if !dst.value <> 1170 then failwith "Projection test 1 failed!";
  change planner !dst 1050;
  if !src.value <> 5 then failwith "Projection test 2 failed!";
  change planner scale 5;
  for i = 0 to n - 2 do
    if (Vector.at dests i).value <> ((i + 1) * 5) + 1000 then failwith "Projection test 3 failed!"
  done;
  change planner offset 2000;
  for i = 0 to n - 2 do
    if (Vector.at dests i).value <> ((i + 1) * 5) + 2000 then failwith "Projection test 4 failed!"
  done

let make () =
  let inner_benchmark_loop inner_iterations =
    chain_test inner_iterations;
    projection_test inner_iterations;
    true
  in
  { Benchmark.inner_benchmark_loop }
