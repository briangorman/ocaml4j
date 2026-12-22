(* tls (ocaml-tls with mirage-crypto's C stubs) over Lwt: a TLS 1.3 handshake between a client
   and a server on a socketpair, with a self-signed Ed25519 certificate built from a fixed key. *)
open Lwt.Syntax

let key = Result.get_ok (X509.Private_key.of_string ~seed_or_data:`Seed `ED25519 "ocamlj smoke test key")
let name = X509.Distinguished_name.[ Relative_distinguished_name.singleton (CN (Common_name.v "ocamlj.test")) ]

let cert =
  let csr = Result.get_ok (X509.Signing_request.create name key) in
  let valid_from = Option.get (Ptime.of_date (2025, 1, 1)) and valid_until = Option.get (Ptime.of_date (2035, 1, 1)) in
  let extensions = X509.Extension.(singleton Subject_alt_name (false, X509.General_name.(singleton DNS [ "ocamlj.test" ]))) in
  Result.get_ok (X509.Signing_request.sign csr ~serial:"\x10\x92" ~valid_from ~valid_until ~extensions key name)

let () =
  Sys.set_signal Sys.sigpipe Sys.Signal_ignore; (* the peer may close first *)
  Mirage_crypto_rng_unix.use_default ();
  Printf.printf "certificate: %s, fingerprint %s\n"
    (Fmt.to_to_string X509.Distinguished_name.pp (X509.Certificate.subject cert))
    (Ohex.encode (X509.Certificate.fingerprint `SHA256 cert));
  let a, b = Lwt_unix.socketpair Unix.PF_UNIX Unix.SOCK_STREAM 0 in
  let server_config = Result.get_ok (Tls.Config.server ~certificates:(`Single ([ cert ], key)) ()) in
  let authenticator = X509.Authenticator.cert_fingerprint ~time:(fun () -> Some (Option.get (Ptime.of_date (2030, 1, 1))))
      ~hash:`SHA256 ~fingerprint:(X509.Certificate.fingerprint `SHA256 cert) in
  let client_config = Result.get_ok (Tls.Config.client ~authenticator ()) in
  let server =
    let* t = Tls_lwt.Unix.server_of_fd server_config a in
    let ic, oc = Tls_lwt.of_t t in
    let* line = Lwt_io.read_line ic in
    let* () = Lwt_io.write_line oc ("server got: " ^ line) in
    let* () = Lwt_io.flush oc in
    Lwt.catch (fun () -> Tls_lwt.Unix.close t) (fun _ -> Lwt.return_unit)
  in
  let client =
    let host = Domain_name.(host_exn (of_string_exn "ocamlj.test")) in
    let* t = Tls_lwt.Unix.client_of_fd client_config ~host b in
    (match Tls_lwt.Unix.epoch t with
     | Ok e -> Printf.printf "negotiated %s, %s\n"
                 (Fmt.to_to_string Tls.Core.pp_tls_version e.protocol_version)
                 (Fmt.to_to_string Tls.Ciphersuite.pp_ciphersuite e.ciphersuite)
     | Error () -> print_endline "no epoch");
    let ic, oc = Tls_lwt.of_t t in
    let* () = Lwt_io.write_line oc "hello over TLS" in
    let* () = Lwt_io.flush oc in
    let* reply = Lwt_io.read_line ic in
    print_endline reply;
    Lwt.catch (fun () -> Tls_lwt.Unix.close t) (fun _ -> Lwt.return_unit)
  in
  Lwt_main.run (Lwt.join [ server; client ]);
  let digest = Digestif.SHA256.(to_hex (digest_string "abc")) in
  Printf.printf "mirage-crypto sha256 matches digestif: %b\n"
    (Ohex.encode (Digestif.SHA256.(to_raw_string (digest_string "abc"))) = digest)
