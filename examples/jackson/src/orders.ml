(* Parses orders with Jackson's tree model and builds a summary document. *)
module ObjectMapper = Com.Fasterxml.Jackson.Databind.ObjectMapper
module JsonNode = Com.Fasterxml.Jackson.Databind.JsonNode
module ObjectNode = Com.Fasterxml.Jackson.Databind.Node.ObjectNode

type line = { sku : string; qty : int; price : float }
type order = { id : string; customer : string; lines : line list; tags : string list }

let mapper = [%jvm ObjectMapper.create ()]

let iter_nodes f (n : JsonNode.t) =
  let it : _ Java.Util.Iterator.t = n#!iterator () in
  while it#!hasNext () do f (it#!next ()) done

let text (n : JsonNode.t) (field : string) = match (n#!get (field : string))#!textValue () with
  | Some s -> s
  | None -> failwith (field ^ " is not a string")

let parse (json : string) : order list =
  let root = mapper#!readTree (json : string) in
  let orders = ref [] in
  iter_nodes (fun (o : JsonNode.t) ->
    let lines = ref [] and tags = ref [] in
    iter_nodes (fun (l : JsonNode.t) ->
      lines := { sku = text l "sku"; qty = (l#!get "qty")#!asInt ();
                 price = (l#!get "price")#!asDouble () } :: !lines)
      (o#!get "lines");
    (* path, unlike get, returns a MissingNode rather than null for an absent field *)
    let t = o#!path "tags" in
    if t#!isArray () then iter_nodes (fun (t : JsonNode.t) -> tags := t#!asText () :: !tags) t;
    orders := { id = text o "id"; customer = text o "customer"; lines = List.rev !lines; tags = List.rev !tags }
              :: !orders) root;
  List.rev !orders

let total o = List.fold_left (fun acc l -> acc +. (float_of_int l.qty *. l.price)) 0. o.lines

(* Builds {"customers": {name: total, ...}, "largest": id} with ObjectNode. *)
let summary orders =
  let doc : ObjectNode.t = mapper#!createObjectNode () in
  let customers = doc#!putObject "customers" in
  List.iter (fun o ->
    let prev = (customers#!path (o.customer : string))#!asDouble 0. in
    ignore (customers#!put (o.customer : string) ((prev +. total o) : float))) orders;
  let largest = List.fold_left (fun best o -> if total o > total best then o else best) (List.hd orders) orders in
  ignore (doc#!put "largest" (largest.id : string));
  ignore (doc#!put "count" (List.length orders : int));
  mapper#!writeValueAsString doc
