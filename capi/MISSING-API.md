# OCaml C API coverage of the shim

Checked 2026-12-08 against OCaml 5.5.2. **Public** means declared in an installed `caml/*.h`
header when it is preprocessed without `CAML_INTERNALS` (what a third-party stub can see), and
exported by `libcamlrun_shared.so`, `dllunixbyt.so` or `dllthreads.so`. Each such symbol was
checked against what `libocaml4j_capi.so` exports. `count-api.sh` makes the count (it lists `caml_ba_kind` and `caml_ba_layout`
too, which are not counted; see the end).

| Library | Public API | Implemented | Not implemented |
|---|---|---|---|
| Runtime (`libcamlrun`) | 196 | 181 | 15 (none applicable, below) |
| Unix (`dllunixbyt`) | 15 | 15 | 0 |
| Systhreads (`dllthreads`) | 3 | 3 | 0 |

## Not implemented: not applicable to ocamlj

| Header | Symbols | Why |
|---|---|---|
| callback.h | `caml_main`, `caml_shutdown`, `caml_init_callbacks` (and the inline `caml_startup*`) | embedding OCaml in a C program; on ocamlj the JVM is the host |
| runtime_events.h | `caml_runtime_events_start`, `_pause`, `_resume`, `_are_active` | control of the runtime's own event tracing; no stub is known to call them |
| misc.h | `caml_fatal_error_hook`, `caml_domain_terminated_hook`, `caml_finalise_begin_hook`/`_end_hook`, `caml_major_slice_begin_hook`/`_end_hook`, `caml_minor_gc_begin_hook`/`_end_hook` | hooks into OCaml's own GC and domains; nothing would call them on the JVM |

## Implemented with JVM semantics

- **GC pacing is a no-op:** `caml_alloc_dependent_memory`, `caml_free_dependent_memory`,
  `caml_adjust_gc_speed`, `caml_adjust_minor_gc_speed`, `caml_check_urgent_gc`, `caml_minor_collection`.
  `caml_custom_get_max_major` returns a fixed value, the figure for a 256 MB heap.
- **No pending actions:** `caml_check_pending_actions` returns 0. Signals and finalisers run at the
  interpreter's poll points, not from C.
- **Through runtime primitives (an upcall into Java):**
  - marshalling: `caml_output_value_to_malloc`/`_to_block` and `caml_input_value_from_malloc`/`_from_block`
    (the compressed format included, once `caml_zstd_initialize` ran, as in OCaml);
  - objects: `caml_get_public_method`, `caml_set_oo_id`;
  - `caml_record_backtraces`, `caml_iterate_named_values`.
- **No profiling info:** `caml_alloc_shr_reserved` drops the reserved header bits.

## Tests

- `tests/capi-stubs` (`CApiStubsTest`) calls the runtime functions from C stubs. Its output is
  identical on `ocamlrun` and ocaml4j.
- The Unix helpers were checked once against `ocamlrun` with a throwaway stub library;
  lwt.unix's smoke program in `tests/compat` uses the socket ones.

## Not counted

- About 870 other symbols that `libcamlrun_shared.so` exports are not declared in a public header:
  primitives (implemented in Java) and runtime internals. Stubs occasionally use internals anyway,
  as lwt does with `caml_unix_socket_domain_table` (now provided). Such cases show up only when a
  library fails to load.
- The `caml_runtime_events_*` cursor functions belong to the separate `runtime_events` library;
  `caml_alloc_boxed`, the `caml_*_overflow` helpers and similar are inline functions or macros.
- `caml_ba_kind` and `caml_ba_layout` are exported functions (the `Bigarray.kind` and `layout`
  primitives, implemented in Java) whose names `bigarray.h` uses only as enum tags.
- 5.5 hides `addrmap.h` behind `CAML_INTERNALS`; 5.2 did not, and counted its 7 functions.
