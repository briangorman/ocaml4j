(* Port of Are We Fast Yet's Havlak (benchmarks/Java/src/Havlak.java and havlak/), Havlak's
   loop recognition algorithm, from Robert Hundt's "Loop Recognition in C++/Java/Go/Scala"
   (Copyright 2011 Google Inc., Apache License 2.0; see ../LICENSE).

   Java's nullable references are options; the control flow graph's map of basic blocks, a
   Vector that Java reads as null past its end, is a vector of options. *)

open Som

type basic_block = { in_edges : basic_block Vector.t; out_edges : basic_block Vector.t; name : int }

let new_basic_block name = { in_edges = Vector.make 2; out_edges = Vector.make 2; name }
let num_pred bb = Vector.size bb.in_edges

module Block_dictionary = Dictionary.Identity (struct
  type t = basic_block

  let custom_hash bb = bb.name
end)

type cfg = {
  basic_block_map : basic_block option Vector.t;
  mutable start_node : basic_block option;
  edge_list : (basic_block * basic_block) Vector.t;
}

let num_nodes cfg = Vector.size cfg.basic_block_map

let create_node cfg name =
  let node =
    match if name < Vector.size cfg.basic_block_map then Vector.at cfg.basic_block_map name else None with
    | Some node -> node
    | None ->
        let node = new_basic_block name in
        while Vector.size cfg.basic_block_map < name do
          Vector.append cfg.basic_block_map None
        done;
        Vector.at_put cfg.basic_block_map name (Some node);
        node
  in
  if num_nodes cfg = 1 then cfg.start_node <- Some node;
  node

(* BasicBlockEdge's constructor *)
let new_edge cfg from_name to_name =
  let from = create_node cfg from_name in
  let to_ = create_node cfg to_name in
  Vector.append from.out_edges to_;
  Vector.append to_.in_edges from;
  Vector.append cfg.edge_list (from, to_)

type simple_loop = {
  basic_blocks : basic_block Set.t;
  children : simple_loop Set.t;
  mutable parent : simple_loop option;
  header : basic_block option;
  is_reducible : bool;
  mutable is_root : bool;
  mutable nesting_level : int;
  mutable counter : int;
  mutable depth_level : int;
}

let new_simple_loop bb is_reducible =
  let loop =
    { basic_blocks = Set.identity (); children = Set.identity (); parent = None; header = bb; is_reducible;
      is_root = false; nesting_level = 0; counter = 0; depth_level = 0 }
  in
  Option.iter (fun bb -> Set.add loop.basic_blocks bb) bb;
  loop

let set_parent loop parent =
  loop.parent <- Some parent;
  Set.add parent.children loop

let set_nesting_level loop level =
  loop.nesting_level <- level;
  if level = 0 then loop.is_root <- true

type lsg = { root : simple_loop; loops : simple_loop Vector.t; mutable loop_counter : int }

let new_lsg () =
  let root = new_simple_loop None true in
  set_nesting_level root 0;
  root.counter <- 0;
  let loops = Vector.create () in
  Vector.append loops root;
  { root; loops; loop_counter = 1 }

let create_new_loop lsg bb is_reducible =
  let loop = new_simple_loop (Some bb) is_reducible in
  loop.counter <- lsg.loop_counter;
  lsg.loop_counter <- lsg.loop_counter + 1;
  Vector.append lsg.loops loop;
  loop

let calculate_nesting_level lsg =
  Vector.for_each lsg.loops (fun liter ->
      if (not liter.is_root) && Option.is_none liter.parent then set_parent liter lsg.root);
  let rec calculate_nesting_level_rec loop depth =
    loop.depth_level <- depth;
    Set.for_each loop.children (fun liter ->
        calculate_nesting_level_rec liter (depth + 1);
        set_nesting_level loop (max loop.nesting_level (1 + liter.nesting_level)))
  in
  calculate_nesting_level_rec lsg.root 0

type union_find_node = {
  mutable parent : union_find_node;
  mutable bb : basic_block option;
  mutable loop : simple_loop option;
  mutable dfs_number : int;
}

let new_union_find_node () =
  let rec node = { parent = node; bb = None; loop = None; dfs_number = 0 } in
  node

let init_node node bb dfs_number =
  node.parent <- node;
  node.bb <- Some bb;
  node.dfs_number <- dfs_number;
  node.loop <- None

(* as Java's, which sets the parent of the path's nodes to this node's parent *)
let find_set node =
  let node_list = Vector.create () in
  let n = ref node in
  while !n != !n.parent do
    if !n.parent != !n.parent.parent then Vector.append node_list !n;
    n := !n.parent
  done;
  let parent = node.parent in
  Vector.for_each node_list (fun iter -> iter.parent <- parent);
  !n

type basic_block_class = BB_top | BB_nonheader | BB_reducible | BB_self | BB_irreducible | BB_dead | BB_last

let unvisited = 2147483647
let max_non_back_preds = 32 * 1024

type finder = {
  cfg : cfg;
  lsg : lsg;
  non_back_preds : int Set.t Vector.t;
  back_preds : int Vector.t Vector.t;
  number : int Block_dictionary.t;
  mutable max_size : int;
  mutable header : int array;
  mutable type_ : basic_block_class array;
  mutable last : int array;
  mutable nodes : union_find_node array;
}

let new_finder cfg lsg =
  { cfg; lsg; non_back_preds = Vector.create (); back_preds = Vector.create (); number = Block_dictionary.create ();
    max_size = 0; header = [||]; type_ = [||]; last = [||]; nodes = [||] }

let is_ancestor f w v = w <= v && v <= f.last.(w)
let number_of f bb = Option.get (Block_dictionary.at f.number bb)

let rec do_dfs f current_node current =
  init_node f.nodes.(current) current_node current;
  Block_dictionary.at_put f.number current_node current;
  let last_id = ref current in
  let outer_blocks = current_node.out_edges in
  for i = 0 to Vector.size outer_blocks - 1 do
    let target = Vector.at outer_blocks i in
    if number_of f target = unvisited then last_id := do_dfs f target (!last_id + 1)
  done;
  f.last.(current) <- !last_id;
  !last_id

let init_all_nodes f =
  Vector.for_each f.cfg.basic_block_map (function
    | Some bb -> Block_dictionary.at_put f.number bb unvisited
    | None -> ());
  ignore (do_dfs f (Option.get f.cfg.start_node) 0)

let process_edges f node_w w =
  if num_pred node_w > 0 then
    Vector.for_each node_w.in_edges (fun node_v ->
        let v = number_of f node_v in
        if v <> unvisited then
          if is_ancestor f w v then Vector.append (Vector.at f.back_preds w) v
          else Set.add (Vector.at f.non_back_preds w) v)

let identify_edges f size =
  for w = 0 to size - 1 do
    f.header.(w) <- 0;
    f.type_.(w) <- BB_nonheader;
    match f.nodes.(w).bb with None -> f.type_.(w) <- BB_dead | Some node_w -> process_edges f node_w w
  done

let step_e_process_non_back_preds f w node_pool work_list x =
  Set.for_each (Vector.at f.non_back_preds x.dfs_number) (fun iter ->
      let y = f.nodes.(iter) in
      let ydash = find_set y in
      if not (is_ancestor f w ydash.dfs_number) then begin
        f.type_.(w) <- BB_irreducible;
        Set.add (Vector.at f.non_back_preds w) ydash.dfs_number
      end
      else if ydash.dfs_number <> w then
        if not (Vector.has_some node_pool (fun e -> e == ydash)) then begin
          Vector.append work_list ydash;
          Vector.append node_pool ydash
        end)

let set_loop_attributes f w node_pool loop =
  f.nodes.(w).loop <- Some loop;
  Vector.for_each node_pool (fun node ->
      f.header.(node.dfs_number) <- w;
      node.parent <- f.nodes.(w);
      match node.loop with
      | Some l -> set_parent l loop
      | None -> Set.add loop.basic_blocks (Option.get node.bb))

let step_d f w node_pool =
  Vector.for_each (Vector.at f.back_preds w) (fun v ->
      if v <> w then Vector.append node_pool (find_set f.nodes.(v)) else f.type_.(w) <- BB_self)

exception Done

let find_loops f =
  if Option.is_some f.cfg.start_node then begin
    let size = num_nodes f.cfg in
    Vector.remove_all f.non_back_preds;
    Vector.remove_all f.back_preds;
    Block_dictionary.remove_all f.number;
    if size > f.max_size then begin
      f.header <- Array.make size 0;
      f.type_ <- Array.make size BB_top;
      f.last <- Array.make size 0;
      f.nodes <- Array.make size (new_union_find_node ());
      f.max_size <- size
    end;
    for i = 0 to size - 1 do
      Vector.append f.non_back_preds (Set.create Int.equal);
      Vector.append f.back_preds (Vector.create ());
      f.nodes.(i) <- new_union_find_node ()
    done;
    init_all_nodes f;
    identify_edges f size;
    f.header.(0) <- 0;
    try
      for w = size - 1 downto 0 do
        let node_pool = Vector.create () in
        match f.nodes.(w).bb with
        | None -> ()
        | Some node_w ->
            step_d f w node_pool;
            let work_list = Vector.create () in
            Vector.for_each node_pool (fun niter -> Vector.append work_list niter);
            if Vector.size node_pool <> 0 then f.type_.(w) <- BB_reducible;
            let rec work () =
              match Vector.remove_first work_list with
              | None -> ()
              | Some x ->
                  let non_back_size = Set.size (Vector.at f.non_back_preds x.dfs_number) in
                  if non_back_size > max_non_back_preds then raise Done;
                  step_e_process_non_back_preds f w node_pool work_list x;
                  work ()
            in
            work ();
            if Vector.size node_pool > 0 || f.type_.(w) = BB_self then begin
              let loop = create_new_loop f.lsg node_w (f.type_.(w) <> BB_irreducible) in
              set_loop_attributes f w node_pool loop
            end
      done
    with Done -> ()
  end

type app = { app_cfg : cfg; app_lsg : lsg }

let build_diamond app start =
  let bb0 = start in
  new_edge app.app_cfg bb0 (bb0 + 1);
  new_edge app.app_cfg bb0 (bb0 + 2);
  new_edge app.app_cfg (bb0 + 1) (bb0 + 3);
  new_edge app.app_cfg (bb0 + 2) (bb0 + 3);
  bb0 + 3

let build_connect app start end_ = new_edge app.app_cfg start end_

let build_straight app start n =
  for i = 0 to n - 1 do
    build_connect app (start + i) (start + i + 1)
  done;
  start + n

let build_base_loop app from =
  let header = build_straight app from 1 in
  let diamond1 = build_diamond app header in
  let d11 = build_straight app diamond1 1 in
  let diamond2 = build_diamond app d11 in
  let footer = build_straight app diamond2 1 in
  build_connect app diamond2 d11;
  build_connect app diamond1 header;
  build_connect app footer from;
  build_straight app footer 1

let app_find_loops app loop_structure = find_loops (new_finder app.app_cfg loop_structure)

let construct_simple_cfg app =
  ignore (create_node app.app_cfg 0);
  ignore (build_base_loop app 0);
  ignore (create_node app.app_cfg 1);
  new_edge app.app_cfg 0 2

let add_dummy_loops app num_dummy_loops =
  for _ = 0 to num_dummy_loops - 1 do
    app_find_loops app app.app_lsg
  done

let construct_cfg app par_loops ppar_loops pppar_loops =
  let n = ref 2 in
  for _ = 0 to par_loops - 1 do
    ignore (create_node app.app_cfg (!n + 1));
    build_connect app 2 (!n + 1);
    n := !n + 1;
    for _ = 0 to ppar_loops - 1 do
      let top = !n in
      n := build_straight app !n 1;
      for _ = 0 to pppar_loops - 1 do
        n := build_base_loop app !n
      done;
      let bottom = build_straight app !n 1 in
      build_connect app !n top;
      n := bottom
    done;
    build_connect app !n 1
  done

let main num_dummy_loops find_loop_iterations par_loops ppar_loops pppar_loops =
  let app =
    { app_cfg = { basic_block_map = Vector.create (); start_node = None; edge_list = Vector.create () }; app_lsg = new_lsg () }
  in
  ignore (create_node app.app_cfg 0);
  construct_simple_cfg app;
  add_dummy_loops app num_dummy_loops;
  construct_cfg app par_loops ppar_loops pppar_loops;
  app_find_loops app app.app_lsg;
  for _ = 0 to find_loop_iterations - 1 do
    app_find_loops app (new_lsg ())
  done;
  calculate_nesting_level app.app_lsg;
  (Vector.size app.app_lsg.loops, num_nodes app.app_cfg)

let verify_result (loops, nodes) inner_iterations =
  match inner_iterations with
  | 15000 -> loops = 46602 && nodes = 5213
  | 1500 -> loops = 6102 && nodes = 5213
  | 150 -> loops = 2052 && nodes = 5213
  | 15 -> loops = 1647 && nodes = 5213
  | 1 -> loops = 1605 && nodes = 5213
  | _ ->
      Printf.printf "No verification result for %d found\nResult is: %d, %d\n" inner_iterations loops nodes;
      false

let make () =
  let inner_benchmark_loop inner_iterations =
    verify_result (main inner_iterations 50 10 10 5) inner_iterations
  in
  { Benchmark.inner_benchmark_loop }
