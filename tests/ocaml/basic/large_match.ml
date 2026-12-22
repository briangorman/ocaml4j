(* A function too large for one JVM method whose body is one large match (as the dispatch
   functions of generated bindings): ocamljc compiles its arms as methods of their own. The arms
   use mutable variables, the closure, exceptions, nested matches with guards (jumps inside an
   arm), and calls to the function itself that are not tail calls. *)
exception Found of int

let make k =
  let calls = ref 0 in
  let rec dispatch name (args : int array) =
    let n = Array.length args in
    let acc = ref k in
    incr calls;
    match name, n with
    | "m0", 0 -> acc := !acc + 0; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m0:%d" !acc
    | "m1", 1 -> (match args.(0) with x when x > 1 -> Printf.sprintf "big%d" (x - 1) | 0 -> "zero" | x -> string_of_int (x * 1 + k))
    | "m2", 2 -> (try if args.(0) = args.(1) then raise (Found 2) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m3", _ -> let s = dispatch "m0" [||] in String.uppercase_ascii s ^ string_of_int (n + 3)
    | "m4", 1 when args.(0) < 0 -> failwith "m4: negative"
    | "m4", _ -> let l = List.init (n + 2) (fun x -> x * 4) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m5", 0 -> acc := !acc + 5; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m5:%d" !acc
    | "m6", 1 -> (match args.(0) with x when x > 6 -> Printf.sprintf "big%d" (x - 6) | 0 -> "zero" | x -> string_of_int (x * 6 + k))
    | "m7", 2 -> (try if args.(0) = args.(1) then raise (Found 7) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m8", _ -> let s = dispatch "m5" [||] in String.uppercase_ascii s ^ string_of_int (n + 8)
    | "m9", 1 when args.(0) < 0 -> failwith "m9: negative"
    | "m9", _ -> let l = List.init (n + 2) (fun x -> x * 9) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m10", 0 -> acc := !acc + 10; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m10:%d" !acc
    | "m11", 1 -> (match args.(0) with x when x > 11 -> Printf.sprintf "big%d" (x - 11) | 0 -> "zero" | x -> string_of_int (x * 11 + k))
    | "m12", 2 -> (try if args.(0) = args.(1) then raise (Found 12) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m13", _ -> let s = dispatch "m10" [||] in String.uppercase_ascii s ^ string_of_int (n + 13)
    | "m14", 1 when args.(0) < 0 -> failwith "m14: negative"
    | "m14", _ -> let l = List.init (n + 2) (fun x -> x * 14) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m15", 0 -> acc := !acc + 15; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m15:%d" !acc
    | "m16", 1 -> (match args.(0) with x when x > 16 -> Printf.sprintf "big%d" (x - 16) | 0 -> "zero" | x -> string_of_int (x * 16 + k))
    | "m17", 2 -> (try if args.(0) = args.(1) then raise (Found 17) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m18", _ -> let s = dispatch "m15" [||] in String.uppercase_ascii s ^ string_of_int (n + 18)
    | "m19", 1 when args.(0) < 0 -> failwith "m19: negative"
    | "m19", _ -> let l = List.init (n + 2) (fun x -> x * 19) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m20", 0 -> acc := !acc + 20; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m20:%d" !acc
    | "m21", 1 -> (match args.(0) with x when x > 21 -> Printf.sprintf "big%d" (x - 21) | 0 -> "zero" | x -> string_of_int (x * 21 + k))
    | "m22", 2 -> (try if args.(0) = args.(1) then raise (Found 22) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m23", _ -> let s = dispatch "m20" [||] in String.uppercase_ascii s ^ string_of_int (n + 23)
    | "m24", 1 when args.(0) < 0 -> failwith "m24: negative"
    | "m24", _ -> let l = List.init (n + 2) (fun x -> x * 24) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m25", 0 -> acc := !acc + 25; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m25:%d" !acc
    | "m26", 1 -> (match args.(0) with x when x > 26 -> Printf.sprintf "big%d" (x - 26) | 0 -> "zero" | x -> string_of_int (x * 26 + k))
    | "m27", 2 -> (try if args.(0) = args.(1) then raise (Found 27) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m28", _ -> let s = dispatch "m25" [||] in String.uppercase_ascii s ^ string_of_int (n + 28)
    | "m29", 1 when args.(0) < 0 -> failwith "m29: negative"
    | "m29", _ -> let l = List.init (n + 2) (fun x -> x * 29) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m30", 0 -> acc := !acc + 30; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m30:%d" !acc
    | "m31", 1 -> (match args.(0) with x when x > 31 -> Printf.sprintf "big%d" (x - 31) | 0 -> "zero" | x -> string_of_int (x * 31 + k))
    | "m32", 2 -> (try if args.(0) = args.(1) then raise (Found 32) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m33", _ -> let s = dispatch "m30" [||] in String.uppercase_ascii s ^ string_of_int (n + 33)
    | "m34", 1 when args.(0) < 0 -> failwith "m34: negative"
    | "m34", _ -> let l = List.init (n + 2) (fun x -> x * 34) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m35", 0 -> acc := !acc + 35; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m35:%d" !acc
    | "m36", 1 -> (match args.(0) with x when x > 36 -> Printf.sprintf "big%d" (x - 36) | 0 -> "zero" | x -> string_of_int (x * 36 + k))
    | "m37", 2 -> (try if args.(0) = args.(1) then raise (Found 37) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m38", _ -> let s = dispatch "m35" [||] in String.uppercase_ascii s ^ string_of_int (n + 38)
    | "m39", 1 when args.(0) < 0 -> failwith "m39: negative"
    | "m39", _ -> let l = List.init (n + 2) (fun x -> x * 39) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m40", 0 -> acc := !acc + 40; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m40:%d" !acc
    | "m41", 1 -> (match args.(0) with x when x > 41 -> Printf.sprintf "big%d" (x - 41) | 0 -> "zero" | x -> string_of_int (x * 41 + k))
    | "m42", 2 -> (try if args.(0) = args.(1) then raise (Found 42) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m43", _ -> let s = dispatch "m40" [||] in String.uppercase_ascii s ^ string_of_int (n + 43)
    | "m44", 1 when args.(0) < 0 -> failwith "m44: negative"
    | "m44", _ -> let l = List.init (n + 2) (fun x -> x * 44) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m45", 0 -> acc := !acc + 45; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m45:%d" !acc
    | "m46", 1 -> (match args.(0) with x when x > 46 -> Printf.sprintf "big%d" (x - 46) | 0 -> "zero" | x -> string_of_int (x * 46 + k))
    | "m47", 2 -> (try if args.(0) = args.(1) then raise (Found 47) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m48", _ -> let s = dispatch "m45" [||] in String.uppercase_ascii s ^ string_of_int (n + 48)
    | "m49", 1 when args.(0) < 0 -> failwith "m49: negative"
    | "m49", _ -> let l = List.init (n + 2) (fun x -> x * 49) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m50", 0 -> acc := !acc + 50; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m50:%d" !acc
    | "m51", 1 -> (match args.(0) with x when x > 51 -> Printf.sprintf "big%d" (x - 51) | 0 -> "zero" | x -> string_of_int (x * 51 + k))
    | "m52", 2 -> (try if args.(0) = args.(1) then raise (Found 52) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m53", _ -> let s = dispatch "m50" [||] in String.uppercase_ascii s ^ string_of_int (n + 53)
    | "m54", 1 when args.(0) < 0 -> failwith "m54: negative"
    | "m54", _ -> let l = List.init (n + 2) (fun x -> x * 54) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m55", 0 -> acc := !acc + 55; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m55:%d" !acc
    | "m56", 1 -> (match args.(0) with x when x > 56 -> Printf.sprintf "big%d" (x - 56) | 0 -> "zero" | x -> string_of_int (x * 56 + k))
    | "m57", 2 -> (try if args.(0) = args.(1) then raise (Found 57) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m58", _ -> let s = dispatch "m55" [||] in String.uppercase_ascii s ^ string_of_int (n + 58)
    | "m59", 1 when args.(0) < 0 -> failwith "m59: negative"
    | "m59", _ -> let l = List.init (n + 2) (fun x -> x * 59) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m60", 0 -> acc := !acc + 60; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m60:%d" !acc
    | "m61", 1 -> (match args.(0) with x when x > 61 -> Printf.sprintf "big%d" (x - 61) | 0 -> "zero" | x -> string_of_int (x * 61 + k))
    | "m62", 2 -> (try if args.(0) = args.(1) then raise (Found 62) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m63", _ -> let s = dispatch "m60" [||] in String.uppercase_ascii s ^ string_of_int (n + 63)
    | "m64", 1 when args.(0) < 0 -> failwith "m64: negative"
    | "m64", _ -> let l = List.init (n + 2) (fun x -> x * 64) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m65", 0 -> acc := !acc + 65; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m65:%d" !acc
    | "m66", 1 -> (match args.(0) with x when x > 66 -> Printf.sprintf "big%d" (x - 66) | 0 -> "zero" | x -> string_of_int (x * 66 + k))
    | "m67", 2 -> (try if args.(0) = args.(1) then raise (Found 67) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m68", _ -> let s = dispatch "m65" [||] in String.uppercase_ascii s ^ string_of_int (n + 68)
    | "m69", 1 when args.(0) < 0 -> failwith "m69: negative"
    | "m69", _ -> let l = List.init (n + 2) (fun x -> x * 69) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m70", 0 -> acc := !acc + 70; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m70:%d" !acc
    | "m71", 1 -> (match args.(0) with x when x > 71 -> Printf.sprintf "big%d" (x - 71) | 0 -> "zero" | x -> string_of_int (x * 71 + k))
    | "m72", 2 -> (try if args.(0) = args.(1) then raise (Found 72) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m73", _ -> let s = dispatch "m70" [||] in String.uppercase_ascii s ^ string_of_int (n + 73)
    | "m74", 1 when args.(0) < 0 -> failwith "m74: negative"
    | "m74", _ -> let l = List.init (n + 2) (fun x -> x * 74) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m75", 0 -> acc := !acc + 75; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m75:%d" !acc
    | "m76", 1 -> (match args.(0) with x when x > 76 -> Printf.sprintf "big%d" (x - 76) | 0 -> "zero" | x -> string_of_int (x * 76 + k))
    | "m77", 2 -> (try if args.(0) = args.(1) then raise (Found 77) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m78", _ -> let s = dispatch "m75" [||] in String.uppercase_ascii s ^ string_of_int (n + 78)
    | "m79", 1 when args.(0) < 0 -> failwith "m79: negative"
    | "m79", _ -> let l = List.init (n + 2) (fun x -> x * 79) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m80", 0 -> acc := !acc + 80; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m80:%d" !acc
    | "m81", 1 -> (match args.(0) with x when x > 81 -> Printf.sprintf "big%d" (x - 81) | 0 -> "zero" | x -> string_of_int (x * 81 + k))
    | "m82", 2 -> (try if args.(0) = args.(1) then raise (Found 82) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m83", _ -> let s = dispatch "m80" [||] in String.uppercase_ascii s ^ string_of_int (n + 83)
    | "m84", 1 when args.(0) < 0 -> failwith "m84: negative"
    | "m84", _ -> let l = List.init (n + 2) (fun x -> x * 84) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m85", 0 -> acc := !acc + 85; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m85:%d" !acc
    | "m86", 1 -> (match args.(0) with x when x > 86 -> Printf.sprintf "big%d" (x - 86) | 0 -> "zero" | x -> string_of_int (x * 86 + k))
    | "m87", 2 -> (try if args.(0) = args.(1) then raise (Found 87) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m88", _ -> let s = dispatch "m85" [||] in String.uppercase_ascii s ^ string_of_int (n + 88)
    | "m89", 1 when args.(0) < 0 -> failwith "m89: negative"
    | "m89", _ -> let l = List.init (n + 2) (fun x -> x * 89) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m90", 0 -> acc := !acc + 90; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m90:%d" !acc
    | "m91", 1 -> (match args.(0) with x when x > 91 -> Printf.sprintf "big%d" (x - 91) | 0 -> "zero" | x -> string_of_int (x * 91 + k))
    | "m92", 2 -> (try if args.(0) = args.(1) then raise (Found 92) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m93", _ -> let s = dispatch "m90" [||] in String.uppercase_ascii s ^ string_of_int (n + 93)
    | "m94", 1 when args.(0) < 0 -> failwith "m94: negative"
    | "m94", _ -> let l = List.init (n + 2) (fun x -> x * 94) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m95", 0 -> acc := !acc + 95; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m95:%d" !acc
    | "m96", 1 -> (match args.(0) with x when x > 96 -> Printf.sprintf "big%d" (x - 96) | 0 -> "zero" | x -> string_of_int (x * 96 + k))
    | "m97", 2 -> (try if args.(0) = args.(1) then raise (Found 97) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m98", _ -> let s = dispatch "m95" [||] in String.uppercase_ascii s ^ string_of_int (n + 98)
    | "m99", 1 when args.(0) < 0 -> failwith "m99: negative"
    | "m99", _ -> let l = List.init (n + 2) (fun x -> x * 99) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m100", 0 -> acc := !acc + 100; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m100:%d" !acc
    | "m101", 1 -> (match args.(0) with x when x > 101 -> Printf.sprintf "big%d" (x - 101) | 0 -> "zero" | x -> string_of_int (x * 101 + k))
    | "m102", 2 -> (try if args.(0) = args.(1) then raise (Found 102) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m103", _ -> let s = dispatch "m100" [||] in String.uppercase_ascii s ^ string_of_int (n + 103)
    | "m104", 1 when args.(0) < 0 -> failwith "m104: negative"
    | "m104", _ -> let l = List.init (n + 2) (fun x -> x * 104) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m105", 0 -> acc := !acc + 105; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m105:%d" !acc
    | "m106", 1 -> (match args.(0) with x when x > 106 -> Printf.sprintf "big%d" (x - 106) | 0 -> "zero" | x -> string_of_int (x * 106 + k))
    | "m107", 2 -> (try if args.(0) = args.(1) then raise (Found 107) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m108", _ -> let s = dispatch "m105" [||] in String.uppercase_ascii s ^ string_of_int (n + 108)
    | "m109", 1 when args.(0) < 0 -> failwith "m109: negative"
    | "m109", _ -> let l = List.init (n + 2) (fun x -> x * 109) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m110", 0 -> acc := !acc + 110; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m110:%d" !acc
    | "m111", 1 -> (match args.(0) with x when x > 111 -> Printf.sprintf "big%d" (x - 111) | 0 -> "zero" | x -> string_of_int (x * 111 + k))
    | "m112", 2 -> (try if args.(0) = args.(1) then raise (Found 112) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m113", _ -> let s = dispatch "m110" [||] in String.uppercase_ascii s ^ string_of_int (n + 113)
    | "m114", 1 when args.(0) < 0 -> failwith "m114: negative"
    | "m114", _ -> let l = List.init (n + 2) (fun x -> x * 114) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m115", 0 -> acc := !acc + 115; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m115:%d" !acc
    | "m116", 1 -> (match args.(0) with x when x > 116 -> Printf.sprintf "big%d" (x - 116) | 0 -> "zero" | x -> string_of_int (x * 116 + k))
    | "m117", 2 -> (try if args.(0) = args.(1) then raise (Found 117) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m118", _ -> let s = dispatch "m115" [||] in String.uppercase_ascii s ^ string_of_int (n + 118)
    | "m119", 1 when args.(0) < 0 -> failwith "m119: negative"
    | "m119", _ -> let l = List.init (n + 2) (fun x -> x * 119) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m120", 0 -> acc := !acc + 120; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m120:%d" !acc
    | "m121", 1 -> (match args.(0) with x when x > 121 -> Printf.sprintf "big%d" (x - 121) | 0 -> "zero" | x -> string_of_int (x * 121 + k))
    | "m122", 2 -> (try if args.(0) = args.(1) then raise (Found 122) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m123", _ -> let s = dispatch "m120" [||] in String.uppercase_ascii s ^ string_of_int (n + 123)
    | "m124", 1 when args.(0) < 0 -> failwith "m124: negative"
    | "m124", _ -> let l = List.init (n + 2) (fun x -> x * 124) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m125", 0 -> acc := !acc + 125; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m125:%d" !acc
    | "m126", 1 -> (match args.(0) with x when x > 126 -> Printf.sprintf "big%d" (x - 126) | 0 -> "zero" | x -> string_of_int (x * 126 + k))
    | "m127", 2 -> (try if args.(0) = args.(1) then raise (Found 127) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m128", _ -> let s = dispatch "m125" [||] in String.uppercase_ascii s ^ string_of_int (n + 128)
    | "m129", 1 when args.(0) < 0 -> failwith "m129: negative"
    | "m129", _ -> let l = List.init (n + 2) (fun x -> x * 129) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m130", 0 -> acc := !acc + 130; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m130:%d" !acc
    | "m131", 1 -> (match args.(0) with x when x > 131 -> Printf.sprintf "big%d" (x - 131) | 0 -> "zero" | x -> string_of_int (x * 131 + k))
    | "m132", 2 -> (try if args.(0) = args.(1) then raise (Found 132) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m133", _ -> let s = dispatch "m130" [||] in String.uppercase_ascii s ^ string_of_int (n + 133)
    | "m134", 1 when args.(0) < 0 -> failwith "m134: negative"
    | "m134", _ -> let l = List.init (n + 2) (fun x -> x * 134) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m135", 0 -> acc := !acc + 135; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m135:%d" !acc
    | "m136", 1 -> (match args.(0) with x when x > 136 -> Printf.sprintf "big%d" (x - 136) | 0 -> "zero" | x -> string_of_int (x * 136 + k))
    | "m137", 2 -> (try if args.(0) = args.(1) then raise (Found 137) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m138", _ -> let s = dispatch "m135" [||] in String.uppercase_ascii s ^ string_of_int (n + 138)
    | "m139", 1 when args.(0) < 0 -> failwith "m139: negative"
    | "m139", _ -> let l = List.init (n + 2) (fun x -> x * 139) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m140", 0 -> acc := !acc + 140; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m140:%d" !acc
    | "m141", 1 -> (match args.(0) with x when x > 141 -> Printf.sprintf "big%d" (x - 141) | 0 -> "zero" | x -> string_of_int (x * 141 + k))
    | "m142", 2 -> (try if args.(0) = args.(1) then raise (Found 142) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m143", _ -> let s = dispatch "m140" [||] in String.uppercase_ascii s ^ string_of_int (n + 143)
    | "m144", 1 when args.(0) < 0 -> failwith "m144: negative"
    | "m144", _ -> let l = List.init (n + 2) (fun x -> x * 144) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m145", 0 -> acc := !acc + 145; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m145:%d" !acc
    | "m146", 1 -> (match args.(0) with x when x > 146 -> Printf.sprintf "big%d" (x - 146) | 0 -> "zero" | x -> string_of_int (x * 146 + k))
    | "m147", 2 -> (try if args.(0) = args.(1) then raise (Found 147) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m148", _ -> let s = dispatch "m145" [||] in String.uppercase_ascii s ^ string_of_int (n + 148)
    | "m149", 1 when args.(0) < 0 -> failwith "m149: negative"
    | "m149", _ -> let l = List.init (n + 2) (fun x -> x * 149) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m150", 0 -> acc := !acc + 150; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m150:%d" !acc
    | "m151", 1 -> (match args.(0) with x when x > 151 -> Printf.sprintf "big%d" (x - 151) | 0 -> "zero" | x -> string_of_int (x * 151 + k))
    | "m152", 2 -> (try if args.(0) = args.(1) then raise (Found 152) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m153", _ -> let s = dispatch "m150" [||] in String.uppercase_ascii s ^ string_of_int (n + 153)
    | "m154", 1 when args.(0) < 0 -> failwith "m154: negative"
    | "m154", _ -> let l = List.init (n + 2) (fun x -> x * 154) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m155", 0 -> acc := !acc + 155; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m155:%d" !acc
    | "m156", 1 -> (match args.(0) with x when x > 156 -> Printf.sprintf "big%d" (x - 156) | 0 -> "zero" | x -> string_of_int (x * 156 + k))
    | "m157", 2 -> (try if args.(0) = args.(1) then raise (Found 157) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m158", _ -> let s = dispatch "m155" [||] in String.uppercase_ascii s ^ string_of_int (n + 158)
    | "m159", 1 when args.(0) < 0 -> failwith "m159: negative"
    | "m159", _ -> let l = List.init (n + 2) (fun x -> x * 159) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m160", 0 -> acc := !acc + 160; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m160:%d" !acc
    | "m161", 1 -> (match args.(0) with x when x > 161 -> Printf.sprintf "big%d" (x - 161) | 0 -> "zero" | x -> string_of_int (x * 161 + k))
    | "m162", 2 -> (try if args.(0) = args.(1) then raise (Found 162) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m163", _ -> let s = dispatch "m160" [||] in String.uppercase_ascii s ^ string_of_int (n + 163)
    | "m164", 1 when args.(0) < 0 -> failwith "m164: negative"
    | "m164", _ -> let l = List.init (n + 2) (fun x -> x * 164) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m165", 0 -> acc := !acc + 165; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m165:%d" !acc
    | "m166", 1 -> (match args.(0) with x when x > 166 -> Printf.sprintf "big%d" (x - 166) | 0 -> "zero" | x -> string_of_int (x * 166 + k))
    | "m167", 2 -> (try if args.(0) = args.(1) then raise (Found 167) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m168", _ -> let s = dispatch "m165" [||] in String.uppercase_ascii s ^ string_of_int (n + 168)
    | "m169", 1 when args.(0) < 0 -> failwith "m169: negative"
    | "m169", _ -> let l = List.init (n + 2) (fun x -> x * 169) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m170", 0 -> acc := !acc + 170; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m170:%d" !acc
    | "m171", 1 -> (match args.(0) with x when x > 171 -> Printf.sprintf "big%d" (x - 171) | 0 -> "zero" | x -> string_of_int (x * 171 + k))
    | "m172", 2 -> (try if args.(0) = args.(1) then raise (Found 172) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m173", _ -> let s = dispatch "m170" [||] in String.uppercase_ascii s ^ string_of_int (n + 173)
    | "m174", 1 when args.(0) < 0 -> failwith "m174: negative"
    | "m174", _ -> let l = List.init (n + 2) (fun x -> x * 174) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m175", 0 -> acc := !acc + 175; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m175:%d" !acc
    | "m176", 1 -> (match args.(0) with x when x > 176 -> Printf.sprintf "big%d" (x - 176) | 0 -> "zero" | x -> string_of_int (x * 176 + k))
    | "m177", 2 -> (try if args.(0) = args.(1) then raise (Found 177) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m178", _ -> let s = dispatch "m175" [||] in String.uppercase_ascii s ^ string_of_int (n + 178)
    | "m179", 1 when args.(0) < 0 -> failwith "m179: negative"
    | "m179", _ -> let l = List.init (n + 2) (fun x -> x * 179) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m180", 0 -> acc := !acc + 180; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m180:%d" !acc
    | "m181", 1 -> (match args.(0) with x when x > 181 -> Printf.sprintf "big%d" (x - 181) | 0 -> "zero" | x -> string_of_int (x * 181 + k))
    | "m182", 2 -> (try if args.(0) = args.(1) then raise (Found 182) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m183", _ -> let s = dispatch "m180" [||] in String.uppercase_ascii s ^ string_of_int (n + 183)
    | "m184", 1 when args.(0) < 0 -> failwith "m184: negative"
    | "m184", _ -> let l = List.init (n + 2) (fun x -> x * 184) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m185", 0 -> acc := !acc + 185; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m185:%d" !acc
    | "m186", 1 -> (match args.(0) with x when x > 186 -> Printf.sprintf "big%d" (x - 186) | 0 -> "zero" | x -> string_of_int (x * 186 + k))
    | "m187", 2 -> (try if args.(0) = args.(1) then raise (Found 187) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m188", _ -> let s = dispatch "m185" [||] in String.uppercase_ascii s ^ string_of_int (n + 188)
    | "m189", 1 when args.(0) < 0 -> failwith "m189: negative"
    | "m189", _ -> let l = List.init (n + 2) (fun x -> x * 189) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m190", 0 -> acc := !acc + 190; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m190:%d" !acc
    | "m191", 1 -> (match args.(0) with x when x > 191 -> Printf.sprintf "big%d" (x - 191) | 0 -> "zero" | x -> string_of_int (x * 191 + k))
    | "m192", 2 -> (try if args.(0) = args.(1) then raise (Found 192) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m193", _ -> let s = dispatch "m190" [||] in String.uppercase_ascii s ^ string_of_int (n + 193)
    | "m194", 1 when args.(0) < 0 -> failwith "m194: negative"
    | "m194", _ -> let l = List.init (n + 2) (fun x -> x * 194) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | "m195", 0 -> acc := !acc + 195; for j = 1 to 3 do acc := !acc * 2 + j done; Printf.sprintf "m195:%d" !acc
    | "m196", 1 -> (match args.(0) with x when x > 196 -> Printf.sprintf "big%d" (x - 196) | 0 -> "zero" | x -> string_of_int (x * 196 + k))
    | "m197", 2 -> (try if args.(0) = args.(1) then raise (Found 197) else Printf.sprintf "ne%d" (args.(0) + args.(1)) with Found j -> Printf.sprintf "found%d/%d" j !calls)
    | "m198", _ -> let s = dispatch "m195" [||] in String.uppercase_ascii s ^ string_of_int (n + 198)
    | "m199", 1 when args.(0) < 0 -> failwith "m199: negative"
    | "m199", _ -> let l = List.init (n + 2) (fun x -> x * 199) in Printf.sprintf "sum%d" (List.fold_left (+) !acc l)
    | _, _ -> Printf.sprintf "unknown %s/%d" name n
  in
  (dispatch, calls)

let () =
  let d, calls = make 7 in
  let show name args = try print_endline (d name args) with Failure m -> print_endline ("failure " ^ m) in
  for i = 0 to 204 do
    let name = "m" ^ string_of_int i in
    show name [||];
    show name [| i |];
    show name [| 3; 3 |];
    show name [| 3; 4 |];
    show name [| -1 |]
  done;
  Printf.printf "calls %d\n" !calls
