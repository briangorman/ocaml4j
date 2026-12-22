(* EDN reader/printer and project model. *)
let failures = ref 0

let check name cond =
  if not cond then (
    incr failures;
    Printf.printf "FAIL %s\n%!" name)

let parse_error s =
  match Edn.of_string s with
  | _ -> "no error"
  | exception Edn.Parse_error (p, m) -> Printf.sprintf "%d:%d %s" p.line p.col m

let roundtrip s =
  let v = Edn.of_string s in
  let v' = Edn.of_string (Edn.to_string v) and v'' = Edn.of_string (Edn.pretty v) in
  Edn.equal v v' && Edn.equal v v''

let () =
  let open Edn in
  check "scalars"
    (of_string_many "nil true false 42 -7 +3 1.5 -2e3 10N 1.25M \"a\\nb\\u00e9\" \\a \\newline \\u0041 :kw :ns/kw sym ns/sym + - ."
    = [ Nil; Bool true; Bool false; Int 42; Int (-7); Int 3; Float 1.5; Float (-2000.); Int 10; Float 1.25;
        String "a\nb\xc3\xa9"; Char 97; Char 10; Char 65; Keyword "kw"; Keyword "ns/kw"; Symbol "sym";
        Symbol "ns/sym"; Symbol "+"; Symbol "-"; Symbol "." ]);
  check "collections"
    (of_string "{:a [1 2 (3 4)], \"b\" #{x y} nil #inst \"2026-12-02\"}"
    = Map [ (Keyword "a", Vector [ Int 1; Int 2; List [ Int 3; Int 4 ] ]); (String "b", Set [ Symbol "x"; Symbol "y" ]);
            (Nil, Tagged ("inst", String "2026-12-02")) ]);
  check "comments and discard" (of_string "; c\n [1 #_2 3 #_ #_ 4 5] ; end" = Vector [ Int 1; Int 3 ]);
  check "discard before close" (of_string "[1 #_2]" = Vector [ Int 1 ]);
  check "map equality ignores order" (equal (of_string "{:a 1 :b 2}") (of_string "{:b 2, :a 1}"));
  check "set equality" (equal (of_string "#{1 2 3}") (of_string "#{3 1 2}"));
  check "not equal" (not (equal (of_string "{:a 1}") (of_string "{:a 2}")));
  check "find" (find (of_string "{:a 1 b 2}") (Symbol "b") = Some (Int 2));
  List.iter
    (fun s -> check ("roundtrip " ^ s) (roundtrip s))
    [ "{:a \"x\\\"y\\\\z\\t\" :b [1.5 -0.25 1e100 3.0] c #{\\space \\a}}"; "(1 (2 (3)))"; "#my/tag {:x 1}";
      "[\"\\u0001\" \\u00e9 \\tab]";
      "{:name \"example\" :deps {yojson {:opam/version \"2.2.2\"} org.apache.kafka/kafka-clients {:mvn/version \"3.9.0\"} a {:opam/version \"1\"} b {:opam/version \"1\"} c {:opam/version \"1\"}}}" ];
  let errors =
    [ ("[1 2", "1:5 missing ']'"); ("{:a}", "1:1 map key :a has no value"); ("{:a 1 :a 2}", "1:1 duplicate map key :a");
      ("#{1 1}", "1:2 duplicate set 1"); ("\"abc", "1:1 unterminated string"); (")", "1:1 unexpected ')'");
      ("1 2", "1:3 unexpected '2' after the value"); ("99999999999999999999", "1:21 invalid or too large integer 99999999999999999999");
      ("\n  :", "2:4 invalid keyword :"); ("\"\\q\"", "1:4 invalid escape \\q in string") ] in
  List.iter (fun (s, e) -> let got = parse_error s in check (Printf.sprintf "error %S: got %S" s got) (got = e)) errors;
  check "pretty is multi-line when long"
    (let p = pretty (of_string (String.concat " " ("{" :: List.init 20 (fun i -> Printf.sprintf ":k%d \"value %d\"" i i) @ [ "}" ]))) in
     List.length (String.split_on_char '\n' p) = 20)

let project s = Project.of_edn ~dir:"." ~file:"project.edn" (Edn.of_string s)
let invalid s = match project s with _ -> "valid" | exception Project.Invalid m -> m

let () =
  let p =
    project
      {|{:name "example"
         :version "0.1.0"
         :paths ["src"]
         :deps {yojson {:opam/version "2.2.2"}
                org.apache.kafka/kafka-clients {:mvn/version "3.9.0"}
                re {}
                mylib {:local/root "../mylib"}}
         :targets {:app {:type :executable :main "Main"}
                   :lib {:type :library}
                   :test {:type :test :paths ["test"] :deps {alcotest {:opam/version "1.9.1"}}}}
         :release {:type :uberjar :target :app}}|}
  in
  let open Project in
  check "name" (p.name = "example" && p.version = "0.1.0");
  check "opam deps" (opam_deps p.deps = [ ("yojson", Some "2.2.2"); ("re", None) ]);
  check "maven deps" (maven_deps p.deps = [ ("org.apache.kafka", "kafka-clients", "3.9.0") ]);
  check "local dep" (List.exists (fun d -> d.source = Local { root = "../mylib" }) p.deps);
  check "targets" (List.map (fun t -> t.target_name) p.targets = [ "app"; "lib"; "test" ]);
  check "app" ((Option.get (find_target p "app")).main = Some "Main");
  check "test paths" ((Option.get (find_target p "test")).paths = [ "src"; "test" ]);
  check "test deps" (opam_deps (Option.get (find_target p "test")).target_deps = [ ("alcotest", Some "1.9.1") ]);
  check "release" (p.release = Some { release_type = Uberjar; release_target = Some "app" });
  check "default opam repo" ((List.hd p.opam_repos).url = "https://opam.ocaml.org");
  check "default target" ((project {|{:name "x"}|}).targets |> List.map (fun t -> t.kind) = [ Library ]);
  List.iter
    (fun (s, e) -> let got = invalid s in check (Printf.sprintf "invalid %s: got %S" s got) (got = e))
    [ ({|{:version "1"}|}, "project.edn: needs a :name");
      ({|{:name "x" :colour 1}|}, "project.edn: has unknown key :colour (expected one of :name, :version, :paths, :deps, :targets, :release, :flags, :mvn/repos, :opam/repos, :jvm/overrides)");
      ({|{:name "x" :targets {:app {:type :binary}}}|}, "project.edn: :targets :app :type must be one of :executable, :library, :test");
      ({|{:name "x" :targets {:app {:type :executable}}}|}, "project.edn: :targets :app is an executable, so it needs :main");
      ({|{:name "x" :deps {kafka {:mvn/version "1"}}}|}, "project.edn: :deps kafka names a Maven artifact, so it must be group/artifact");
      ({|{:name "x" :deps {a {:mvn/version "1" :opam/version "2"}}}|}, "project.edn: :deps a must have exactly one of :opam/version, :mvn/version, :local/root");
      ({|{:name "x" :paths "src"}|}, "project.edn: :paths must be a vector of strings, not a string");
      ({|{:name "x" :release {:type :zip}}|}, "project.edn: :release :type must be one of :bytecode, :library, :jar, :uberjar, :maven");
      ({|{:name "x" :release {:type :jar :target :app}}|}, "project.edn: :release :target names :app, which is not one of the :targets");
      ({|{:name "x" :targets {:app {:type :executable :main "not a module"}}}|}, "project.edn: :targets :app :main must be a module name, like \"Main\"") ];
  if !failures = 0 then print_endline "edn: all tests passed" else exit 1
