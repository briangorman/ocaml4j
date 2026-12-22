type config = { stdlib : string; include_dirs : string list; flags : string list; prims : string option }
type result = { ok : bool; diagnostics : string }

let version = Sys.ocaml_version

(* Flags with an argument, then flags without. *)
let with_arg = [ "-w"; "-warn-error"; "-open"; "-alert"; "-for-pack"; "-I" ]

let without_arg =
  [ "-g"; "-safe-string"; "-strict-sequence"; "-strict-formats"; "-principal"; "-rectypes"; "-no-alias-deps";
    "-short-paths"; "-bin-annot"; "-keep-locs"; "-no-keep-locs"; "-nolabels"; "-unsafe"; "-thread"; "-linkall";
    "-nopervasives"; "-no-principal"; "-absname"; "-opaque"; "-annot" ]

let supported_flags = with_arg @ without_arg

let check_flags flags =
  let rec go = function
    | [] -> Ok ()
    | f :: rest when List.mem f with_arg -> (
        match rest with _ :: rest -> go rest | [] -> Error (Printf.sprintf "flag %s needs an argument" f))
    | f :: rest when List.mem f without_arg -> go rest
    | f :: _ -> Error (Printf.sprintf "unsupported compiler flag %s (supported: %s)" f (String.concat " " supported_flags))
  in
  go flags

let initial_warnings = Warnings.backup ()

(* Back to ocamlc's defaults, then the given configuration. *)
let reset cfg =
  let open Clflags in
  Warnings.restore initial_warnings;
  debug := false;
  strict_sequence := false;
  strict_formats := false;
  principal := false;
  recursive_types := false;
  transparent_modules := false;
  real_paths := true;
  binary_annotations := false;
  keep_locs := true;
  classic := false;
  unsafe := false;
  link_everything := false;
  nopervasives := false;
  absname := false;
  opaque := false;
  annotations := false;
  for_package := None;
  open_modules := [];
  no_std_include := true;
  dont_write_files := false;
  output_name := None;
  use_prims := "";
  use_runtime := "";
  with_runtime := false;
  no_check_prims := false;
  custom_runtime := false;
  make_archive := false;
  print_types := false;
  stop_after := None;
  dllibs := [];
  dllpaths := [];
  Location.input_name := "";
  let includes = ref cfg.include_dirs in
  let rec apply = function
    | [] -> ()
    | "-w" :: s :: rest -> ignore (Warnings.parse_options false s); apply rest
    | "-warn-error" :: s :: rest -> ignore (Warnings.parse_options true s); apply rest
    | "-alert" :: s :: rest -> Warnings.parse_alert_option s; apply rest
    | "-open" :: m :: rest -> open_modules := !open_modules @ [ m ]; apply rest
    | "-for-pack" :: p :: rest -> for_package := Some p; apply rest
    | "-I" :: d :: rest -> includes := !includes @ [ d ]; apply rest
    | "-g" :: rest -> debug := true; apply rest
    | ("-safe-string" | "-thread") :: rest -> apply rest
    | "-strict-sequence" :: rest -> strict_sequence := true; apply rest
    | "-strict-formats" :: rest -> strict_formats := true; apply rest
    | "-principal" :: rest -> principal := true; apply rest
    | "-no-principal" :: rest -> principal := false; apply rest
    | "-rectypes" :: rest -> recursive_types := true; apply rest
    | "-no-alias-deps" :: rest -> transparent_modules := true; apply rest
    | "-short-paths" :: rest -> real_paths := false; apply rest
    | "-bin-annot" :: rest -> binary_annotations := true; apply rest
    | "-keep-locs" :: rest -> keep_locs := true; apply rest
    | "-no-keep-locs" :: rest -> keep_locs := false; apply rest
    | "-nolabels" :: rest -> classic := true; apply rest
    | "-unsafe" :: rest -> unsafe := true; apply rest
    | "-linkall" :: rest -> link_everything := true; apply rest
    | "-nopervasives" :: rest -> nopervasives := true; apply rest
    | "-absname" :: rest -> absname := true; apply rest
    | "-opaque" :: rest -> opaque := true; apply rest
    | "-annot" :: rest -> annotations := true; apply rest
    | f :: _ -> invalid_arg ("Compiler: unsupported flag " ^ f)
  in
  apply cfg.flags;
  (* Compile re-reads these through Compmisc.init_path: include_dirs is kept reversed, as
     ocamlc's option parser builds it, and the standard library is searched last. The current
     directory is not searched, so builds don't depend on where the tool was started. *)
  include_dirs := List.rev (!includes @ [ cfg.stdlib ]);
  hidden_include_dirs := [];
  no_cwd := true;
  use_threads := false;
  Compenv.first_include_dirs := [];
  Compenv.last_include_dirs := [];
  Compmisc.init_path ()

(* Runs f with the compiler's output captured. *)
let run cfg f =
  let buf = Buffer.create 256 in
  let ppf = Format.formatter_of_buffer buf in
  let saved_warnings = !Location.formatter_for_warnings in
  Location.formatter_for_warnings := ppf;
  let ok =
    match reset cfg; f () with
    | () -> true
    | exception e -> (
        match Location.error_of_exn e with
        | Some (`Ok err) -> Location.print_report ppf err; false
        | Some `Already_displayed -> false
        | None -> Format.fprintf ppf "Error: %s@." (Printexc.to_string e); false)
  in
  Format.pp_print_flush ppf ();
  Location.formatter_for_warnings := saved_warnings;
  Warnings.restore initial_warnings;
  { ok; diagnostics = Buffer.contents buf }

let interface cfg ~source ~output_prefix =
  run cfg (fun () -> Compile.interface ~source_file:source ~output_prefix)

let implementation cfg ~source ~output_prefix =
  run cfg (fun () -> Compile.implementation ~start_from:Clflags.Compiler_pass.Parsing ~source_file:source ~output_prefix)

let library cfg ~objects ~output =
  run cfg (fun () ->
      Clflags.make_archive := true;
      Bytelibrarian.create_archive objects output)

let link cfg ?(linkall = false) ~objects ~output () =
  run cfg (fun () ->
      if linkall then Clflags.link_everything := true;
      Option.iter (fun p -> Clflags.use_prims := p) cfg.prims;
      Clflags.output_name := Some output;
      Bytelink.reset ();
      (* Bytelink adds stdlib.cma and std_exit.cmo itself *)
      Bytelink.link objects output)

let dependencies cfg ~source =
  let names = ref [] in
  let r =
    run cfg (fun () ->
        Depend.free_structure_names := Depend.String.Set.empty;
        let bound = Depend.String.Map.empty in
        if Filename.check_suffix source ".mli" then
          Depend.add_signature bound (Pparse.parse_interface ~tool_name:"ocaml4j" source)
        else Depend.add_implementation bound (Pparse.parse_implementation ~tool_name:"ocaml4j" source);
        names := Depend.String.Set.elements !Depend.free_structure_names)
  in
  if r.ok then Ok !names else Error r.diagnostics
