let input = {|[
  {"id": "A-1", "customer": "ada", "lines": [{"sku": "kb", "qty": 2, "price": 49.5}], "tags": ["gift"]},
  {"id": "A-2", "customer": "grace", "lines": [{"sku": "mon", "qty": 1, "price": 189.0}, {"sku": "cbl", "qty": 3, "price": 4.0}]},
  {"id": "A-3", "customer": "ada", "lines": [{"sku": "ms", "qty": 1, "price": 19.5}], "tags": ["rush", "gift"]}
]|}

let () =
  let orders = Orders.parse input in
  List.iter (fun o ->
    Printf.printf "%s %-6s %7.2f %s\n" o.Orders.id o.customer (Orders.total o) (String.concat "," o.tags)) orders;
  print_endline (Orders.summary orders)
