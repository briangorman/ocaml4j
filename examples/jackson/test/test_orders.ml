let () =
  let orders = Orders.parse {|[{"id":"x","customer":"c","lines":[{"sku":"s","qty":3,"price":2.5}]}]|} in
  assert (List.length orders = 1);
  assert (Orders.total (List.hd orders) = 7.5);
  assert (Orders.summary orders = {|{"customers":{"c":7.5},"largest":"x","count":1}|});
  (* malformed JSON: Jackson's exception, matched by type *)
  (match Orders.parse "[{" with
   | _ -> assert false
   | exception e ->
     assert (Com.Fasterxml.Jackson.Core.JsonProcessingException.of_exn e <> None));
  (* a field of the wrong kind: the nullable textValue becomes None *)
  (match Orders.parse {|[{"id": 1, "customer": "c", "lines": []}]|} with
   | _ -> assert false
   | exception Failure m -> assert (m = "id is not a string"));
  print_endline "test_orders: ok"
