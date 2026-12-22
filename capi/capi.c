/* libocaml4j_capi: the OCaml C runtime interface for running opam packages'
   own compiled C stubs (lib/stublibs/dll*.so) on ocaml4j.

   Compiled against OCaml 5.5.2's own headers, so value layout, custom
   operations, bigarray and domain-state structures match the stubs exactly.

   Memory model:
   - every stub call runs inside an arena: a list of chunks exposed to C as the
     "minor heap" through caml_state's young_ptr/young_limit, so caml_alloc*
     and the inline Alloc_small macro both bump-allocate there. Java copies
     arguments into the arena, calls the stub, converts results back, and
     releases the arena;
   - custom blocks (caml_alloc_custom) and values reachable from registered
     global roots live in permanent malloc'd memory;
   - exceptions raised by C (caml_raise*, caml_failwith, ...) longjmp back to
     the trampoline (capi_call), which returns a status to Java. */

#define CAML_INTERNALS
#include <errno.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <setjmp.h>
#include <pthread.h>

#include <caml/mlvalues.h>
#include <caml/alloc.h>
#include <caml/memory.h>
#include <caml/fail.h>
#include <caml/callback.h>
#include <caml/custom.h>
#include <caml/bigarray.h>
#include <caml/intext.h>
#include <caml/hash.h>
#include <caml/signals.h>
#include <caml/domain_state.h>
#include <caml/minor_gc.h>
#include <caml/printexc.h>
#include <caml/backtrace.h>
#include <caml/weak.h>
#include <math.h>
#include <dirent.h>
#include <stddef.h>
#include <unistd.h>
#include <fcntl.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <caml/socketaddr.h>

#define EXPORT __attribute__((visibility("default")))

/* ------------------------------------------------------------------ per-thread state */

CAMLexport CAMLthread_local caml_domain_state *caml_state = NULL;

#ifndef HAS_FULL_THREAD_VARIABLES
/* Where thread-local variables cannot be shared between shared libraries (macOS), stubs compiled
   against the OCaml headers reach caml_state through this getter, as runtime/domain.c exports. */
CAMLexport caml_domain_state *caml_get_domain_state(void);
CAMLexport caml_domain_state *caml_get_domain_state(void) {
  return caml_state;
}
#endif

typedef struct chunk {
  struct chunk *prev;
  value *start;   /* young_start */
  value *end;     /* young_end */
} chunk;

typedef struct handler {
  jmp_buf buf;
  struct handler *prev;
  struct caml__roots_block *local_roots;
} handler;

typedef struct fresh_custom {
  value v;
  int adopted;
} fresh_custom;

typedef struct thread_state {
  chunk *chunk;
  handler *handler;
  /* custom blocks allocated by C, freed at release unless Java adopted them or a root pinned them */
  fresh_custom *fresh;
  size_t nfresh, cap_fresh;
  /* exception being raised */
  int exn_kind;
  value exn_value;
  char *exn_message;
  /* serialisation buffers */
  unsigned char *ser_buf;
  size_t ser_len, ser_cap;
  const unsigned char *de_buf;
  size_t de_pos, de_len;
  /* caml_enter_blocking_section: inside one, and the master lock holds to restore on leaving */
  int blocking;
  intnat held;
  /* a thread created by C (caml_c_thread_register) */
  int foreign;
} thread_state;

static CAMLthread_local thread_state *ts = NULL;

/* ocaml.CApiCheck: poison arena memory after each call, so a stub that keeps an unregistered
   pointer to an OCaml block fails loudly instead of reading reused memory. */
static int capi_check = 0;

EXPORT void capi_set_check(int on) { capi_check = on; }

#define CHUNK_WORDS ((size_t)1 << 16) /* 512 KB */

static void set_young(chunk *c) {
  caml_state->young_start = c->start;
  caml_state->young_end = c->end;
  caml_state->young_limit = (uintnat)c->start;
}

static chunk *new_chunk(size_t words, chunk *prev) {
  chunk *c = malloc(sizeof(chunk) + words * sizeof(value));
  if (c == NULL) { fprintf(stderr, "ocamlj capi: out of memory\n"); abort(); }
  c->prev = prev;
  c->start = (value *)(c + 1);
  c->end = c->start + words;
  return c;
}

/* Sets up caml_state and the arena for the calling thread. */
EXPORT void capi_thread_init(void) {
  if (caml_state != NULL) return;
  caml_state = calloc(1, sizeof(caml_domain_state));
  ts = calloc(1, sizeof(thread_state));
  ts->chunk = new_chunk(CHUNK_WORDS, NULL);
  set_young(ts->chunk);
  caml_state->young_ptr = ts->chunk->end;
  caml_state->local_roots = NULL;
}

CAMLexport void caml_bad_caml_state(void) {
  fprintf(stderr, "ocamlj capi: C stub called on a thread without OCaml state\n");
  abort();
}

/* Called by Alloc_small when the current chunk is exhausted: young_ptr was already decremented. */
void caml_alloc_small_dispatch(caml_domain_state *dom, intnat wosize, int flags, int nallocs,
                               unsigned char *encoded_alloc_lens) {
  (void)flags;
  (void)nallocs;
  (void)encoded_alloc_lens;
  size_t whsize = Whsize_wosize(wosize);
  dom->young_ptr += whsize; /* undo */
  size_t words = whsize > CHUNK_WORDS ? whsize : CHUNK_WORDS;
  ts->chunk = new_chunk(words, ts->chunk);
  set_young(ts->chunk);
  dom->young_ptr = ts->chunk->end - whsize;
}

static value alloc_arena(mlsize_t wosize, tag_t tag) {
  if (wosize == 0) return Atom(tag);
  size_t whsize = Whsize_wosize(wosize);
  caml_state->young_ptr -= whsize;
  if ((uintnat)caml_state->young_ptr < caml_state->young_limit) {
    caml_alloc_small_dispatch(caml_state, wosize, 0, 1, NULL);
  }
  Hd_hp(caml_state->young_ptr) = Make_header(wosize, tag, 0);
  return Val_hp(caml_state->young_ptr);
}

static value alloc_perm(mlsize_t wosize, tag_t tag) {
  header_t *hp = malloc(Bhsize_wosize(wosize));
  if (hp == NULL) caml_raise_out_of_memory();
  *hp = Make_header(wosize, tag, 0);
  return Val_hp(hp);
}

/* Atoms (zero-sized blocks) are static. */
static header_t atoms[256 * 2];
static int atoms_ready = 0;

CAMLexport value caml_atom(tag_t tag) {
  if (!atoms_ready) {
    for (int i = 0; i < 256; i++) atoms[2 * i] = Make_header(0, i, 0);
    atoms_ready = 1;
  }
  return Val_hp(&atoms[2 * tag]);
}

EXPORT value capi_alloc(uintnat wosize, int tag) { return alloc_arena(wosize, tag); }
EXPORT value capi_alloc_perm(uintnat wosize, int tag) { return wosize == 0 ? Atom(tag) : alloc_perm(wosize, tag); }

/* ------------------------------------------------------------------ arena marks */

typedef struct mark {
  chunk *chunk;
  value *young_ptr;
  size_t nfresh;
} mark;

static int in_range(value v, chunk *upto, value *ptr) {
  /* is v in a chunk newer than upto, or in upto below ptr (allocated after the mark)? */
  if (Is_long(v)) return 0;
  value *p = (value *)v;
  for (chunk *c = ts->chunk; c != NULL; c = c->prev) {
    if (c == upto) return p >= c->start && p < ptr;
    if (p >= c->start && p < c->end) return 1;
  }
  return 0;
}

/* Fills released arena memory with a pattern so misuse shows up immediately. */
static void poison(value *from, value *to) {
  if (!capi_check || from >= to) return;
  memset(from, 0x5a, (size_t)(to - from) * sizeof(value));
}

EXPORT intnat capi_mark(mark *out) {
  out->chunk = ts->chunk;
  out->young_ptr = caml_state->young_ptr;
  out->nfresh = ts->nfresh;
  return 0;
}

/* global roots: addresses of C variables holding values */
static pthread_mutex_t roots_lock = PTHREAD_MUTEX_INITIALIZER;
static value **roots = NULL;
static size_t nroots = 0, cap_roots = 0;
/* handle ids referenced from pinned values: Java must keep those objects */
static intnat *pinned_handles = NULL;
static size_t npinned = 0, cap_pinned = 0;

static struct custom_operations handle_ops;
static void closure_marker(void) {}

static void note_pinned_handle(intnat id) {
  if (npinned == cap_pinned) {
    cap_pinned = cap_pinned ? 2 * cap_pinned : 64;
    pinned_handles = realloc(pinned_handles, cap_pinned * sizeof(intnat));
  }
  pinned_handles[npinned++] = id;
}

/* Deep copy of an arena value into permanent memory (for roots). */
typedef struct { value from, to; } fwd;
static value pin(value v, chunk *upto, value *ptr, fwd **map, size_t *n, size_t *cap) {
  if (!in_range(v, upto, ptr)) {
    if (Is_block(v) && Tag_val(v) == Custom_tag) {
      for (size_t i = 0; i < ts->nfresh; i++) if (ts->fresh[i].v == v) ts->fresh[i].adopted = 1;
    }
    return v;
  }
  for (size_t i = 0; i < *n; i++) if ((*map)[i].from == v) return (*map)[i].to;
  mlsize_t sz = Wosize_val(v);
  tag_t tag = Tag_val(v);
  value copy = alloc_perm(sz, tag);
  if (*n == *cap) { *cap = *cap ? 2 * *cap : 64; *map = realloc(*map, *cap * sizeof(fwd)); }
  (*map)[*n].from = v; (*map)[*n].to = copy; (*n)++;
  if (tag >= No_scan_tag) {
    memcpy((void *)copy, (void *)v, sz * sizeof(value));
    if (tag == Custom_tag && Custom_ops_val(v) == &handle_ops) note_pinned_handle(*(intnat *)Data_custom_val(v));
  } else if (tag == Closure_tag && Field(v, 0) == (value)closure_marker) {
    memcpy((void *)copy, (void *)v, sz * sizeof(value));
    note_pinned_handle(Long_val(Field(v, 2)));
  } else {
    for (mlsize_t i = 0; i < sz; i++) Field(copy, i) = Field(v, i);
    for (mlsize_t i = 0; i < sz; i++) Field(copy, i) = pin(Field(v, i), upto, ptr, map, n, cap);
  }
  return copy;
}

static void finalize_custom(value v) {
  const struct custom_operations *ops = Custom_ops_val(v);
  if (ops->finalize != NULL) ops->finalize(v);
  free((void *)Hp_val(v));
}

EXPORT void capi_release(mark *m) {
  /* values reachable from global roots outlive the arena */
  pthread_mutex_lock(&roots_lock);
  fwd *map = NULL;
  size_t n = 0, cap = 0;
  for (size_t i = 0; i < nroots; i++) {
    if (roots[i] != NULL) *roots[i] = pin(*roots[i], m->chunk, m->young_ptr, &map, &n, &cap);
  }
  free(map);
  pthread_mutex_unlock(&roots_lock);
  /* custom blocks created by this call that nothing kept */
  for (size_t i = m->nfresh; i < ts->nfresh; i++) {
    if (!ts->fresh[i].adopted) finalize_custom(ts->fresh[i].v);
  }
  ts->nfresh = m->nfresh;
  if (capi_check) {
    for (chunk *c = ts->chunk; c != m->chunk; c = c->prev) poison(c->start, c->end);
    poison(m->young_ptr, m->chunk->end);
  }
  while (ts->chunk != m->chunk) {
    chunk *c = ts->chunk;
    ts->chunk = c->prev;
    free(c);
  }
  set_young(ts->chunk);
  caml_state->young_ptr = m->young_ptr;
}

/* Java took ownership of a custom block created by C (it now finalizes it). */
EXPORT void capi_adopt(value v) {
  for (size_t i = 0; i < ts->nfresh; i++) if (ts->fresh[i].v == v) { ts->fresh[i].adopted = 1; return; }
}

EXPORT intnat capi_take_pinned_handles(intnat *out, intnat max) {
  pthread_mutex_lock(&roots_lock);
  intnat k = (intnat)npinned < max ? (intnat)npinned : max;
  memcpy(out, pinned_handles, k * sizeof(intnat));
  memmove(pinned_handles, pinned_handles + k, (npinned - k) * sizeof(intnat));
  npinned -= k;
  pthread_mutex_unlock(&roots_lock);
  return k;
}

EXPORT void capi_finalize_custom(value v) { finalize_custom(v); }

/* ------------------------------------------------------------------ exceptions */

enum { EXN_VALUE = 1, EXN_FAILURE, EXN_INVALID_ARGUMENT, EXN_NOT_FOUND, EXN_END_OF_FILE, EXN_ZERO_DIVIDE,
       EXN_OUT_OF_MEMORY, EXN_SYS_ERROR, EXN_STACK_OVERFLOW, EXN_BOUND_ERROR, EXN_JAVA };


__attribute__((noreturn)) static void raise_kind(int kind, value v, const char *msg) {
  if (ts == NULL || ts->handler == NULL) {
    fprintf(stderr, "ocamlj capi: exception raised outside a stub call (%s)\n", msg ? msg : "");
    abort();
  }
  ts->exn_kind = kind;
  ts->exn_value = v;
  free(ts->exn_message);
  ts->exn_message = msg ? strdup(msg) : NULL;
  handler *h = ts->handler;
  caml_state->local_roots = h->local_roots;
  longjmp(h->buf, 1);
}

EXPORT int capi_exn_kind(void) { return ts->exn_kind; }
EXPORT value capi_exn_value(void) { return ts->exn_value; }
EXPORT const char *capi_exn_message(void) { return ts->exn_message; }

CAMLexport void caml_raise(value v) { raise_kind(EXN_VALUE, v, NULL); }
CAMLexport void caml_raise_constant(value tag) { raise_kind(EXN_VALUE, tag, NULL); }
CAMLexport void caml_raise_with_arg(value tag, value arg) {
  value b = alloc_arena(2, 0);
  Field(b, 0) = tag;
  Field(b, 1) = arg;
  raise_kind(EXN_VALUE, b, NULL);
}
CAMLexport void caml_raise_with_args(value tag, int nargs, value args[]) {
  value b = alloc_arena(nargs + 1, 0);
  Field(b, 0) = tag;
  for (int i = 0; i < nargs; i++) Field(b, i + 1) = args[i];
  raise_kind(EXN_VALUE, b, NULL);
}
CAMLexport void caml_raise_with_string(value tag, char const *msg) {
  caml_raise_with_arg(tag, caml_copy_string(msg));
}
CAMLexport void caml_failwith(char const *msg) { raise_kind(EXN_FAILURE, 0, msg); }
CAMLexport void caml_failwith_value(value msg) { raise_kind(EXN_FAILURE, 0, String_val(msg)); }
CAMLexport void caml_invalid_argument(char const *msg) { raise_kind(EXN_INVALID_ARGUMENT, 0, msg); }
CAMLexport void caml_invalid_argument_value(value msg) { raise_kind(EXN_INVALID_ARGUMENT, 0, String_val(msg)); }
CAMLexport void caml_raise_not_found(void) { raise_kind(EXN_NOT_FOUND, 0, NULL); }
CAMLexport void caml_raise_end_of_file(void) { raise_kind(EXN_END_OF_FILE, 0, NULL); }
CAMLexport void caml_raise_zero_divide(void) { raise_kind(EXN_ZERO_DIVIDE, 0, NULL); }
CAMLexport void caml_raise_out_of_memory(void) { raise_kind(EXN_OUT_OF_MEMORY, 0, NULL); }
CAMLexport void caml_raise_stack_overflow(void) { raise_kind(EXN_STACK_OVERFLOW, 0, NULL); }
CAMLexport void caml_array_bound_error(void) { raise_kind(EXN_BOUND_ERROR, 0, NULL); }
CAMLexport void caml_raise_sys_error(value msg) { raise_kind(EXN_SYS_ERROR, 0, String_val(msg)); }
CAMLexport void caml_raise_sys_blocked_io(void) { raise_kind(EXN_SYS_ERROR, 0, "Sys_blocked_io"); }

/* fail.h (OCaml 5.3+): the exceptions the caml_raise_* functions raise, as values, for a stub to
   return with Result_exception after cleaning up. The predefined ones come from the runtime. */
static value call_primitive(const char *name, int argc, value *args);
static value exception_value(int kind, const char *msg) {
  value args[2] = { Val_int(kind), msg != NULL ? caml_copy_string(msg) : Val_unit };
  return call_primitive("ocamlj_capi_exception", 2, args);
}
CAMLexport value caml_exception_constant(value tag) { return tag; }
CAMLexport value caml_exception_with_arg(value tag, value arg) {
  value b = alloc_arena(2, 0);
  Field(b, 0) = tag;
  Field(b, 1) = arg;
  return b;
}
CAMLexport value caml_exception_with_args(value tag, int nargs, value args[]) {
  value b = alloc_arena(nargs + 1, 0);
  Field(b, 0) = tag;
  for (int i = 0; i < nargs; i++) Field(b, i + 1) = args[i];
  return b;
}
CAMLexport value caml_exception_with_string(value tag, char const *msg) {
  return caml_exception_with_arg(tag, caml_copy_string(msg));
}
CAMLexport value caml_exception_failure(char const *msg) { return exception_value(EXN_FAILURE, msg); }
CAMLexport value caml_exception_failure_value(value msg) { return exception_value(EXN_FAILURE, String_val(msg)); }
CAMLexport value caml_exception_invalid_argument(char const *msg) { return exception_value(EXN_INVALID_ARGUMENT, msg); }
CAMLexport value caml_exception_invalid_argument_value(value msg) {
  return exception_value(EXN_INVALID_ARGUMENT, String_val(msg));
}
CAMLexport value caml_exception_out_of_memory(void) { return exception_value(EXN_OUT_OF_MEMORY, NULL); }
CAMLexport value caml_exception_stack_overflow(void) { return exception_value(EXN_STACK_OVERFLOW, NULL); }
CAMLexport value caml_exception_sys_error(value msg) { return exception_value(EXN_SYS_ERROR, String_val(msg)); }
CAMLexport value caml_exception_end_of_file(void) { return exception_value(EXN_END_OF_FILE, NULL); }
CAMLexport value caml_exception_zero_divide(void) { return exception_value(EXN_ZERO_DIVIDE, NULL); }
CAMLexport value caml_exception_not_found(void) { return exception_value(EXN_NOT_FOUND, NULL); }
CAMLexport value caml_exception_array_bound_error(void) { return exception_value(EXN_BOUND_ERROR, NULL); }
CAMLexport value caml_exception_sys_blocked_io(void) { return exception_value(EXN_SYS_ERROR, "Sys_blocked_io"); }
CAMLexport void caml_sys_error(value arg) {
  char buf[1024];
  const char *err = strerror(errno);
  if (arg == NO_ARG) snprintf(buf, sizeof buf, "%s", err);
  else snprintf(buf, sizeof buf, "%s: %s", String_val(arg), err);
  raise_kind(EXN_SYS_ERROR, 0, buf);
}

/* ------------------------------------------------------------------ upcalls into Java */

static int (*up_apply)(value closure, intnat argc, value *args, value *result) = NULL;
static value (*up_named_value)(const char *name) = NULL;
static intnat (*up_channel_fd)(intnat handle) = NULL;
static void (*up_unix_error)(intnat err, const char *cmd, value arg) = NULL;
/* the master lock: BLOCK_RELEASE returns the holds to restore,
   BLOCK_ACQUIRE restores them (taking the lock), BLOCK_THREAD_EXIT forgets a C thread */
static intnat (*up_blocking)(intnat op, intnat held) = NULL;
/* a runtime primitive by name (marshalling, objects, backtraces): the protocol of up_apply */
static int (*up_primitive)(const char *name, intnat argc, value *args, value *result) = NULL;
EXPORT void capi_set_primitive_upcall(void *primitive) { up_primitive = primitive; }

EXPORT void capi_set_upcalls(void *apply, void *named, void *chan_fd, void *unix_error) {
  up_apply = apply;
  up_named_value = named;
  up_channel_fd = chan_fd;
  up_unix_error = unix_error;
}
EXPORT void capi_set_blocking_upcall(void *blocking) { up_blocking = blocking; }

/* Java raised (or prepared) an exception during an upcall: unwind the C frames. */
EXPORT void capi_raise_java(void) { raise_kind(EXN_JAVA, 0, NULL); }

CAMLexport value caml_callbackN_exn(value closure, int narg, value args[]) {
  value result = Val_unit;
  int status = up_apply(closure, narg, args, &result);
  if (status == 0) return result;
  if (status == 1) return Make_exception_result(result);
  raise_kind(EXN_JAVA, 0, NULL); /* a Java-level failure: propagate as is */
  return Val_unit;
}
CAMLexport value caml_callback_exn(value closure, value arg) { return caml_callbackN_exn(closure, 1, &arg); }
CAMLexport value caml_callback2_exn(value closure, value a1, value a2) {
  value args[] = {a1, a2};
  return caml_callbackN_exn(closure, 2, args);
}
CAMLexport value caml_callback3_exn(value closure, value a1, value a2, value a3) {
  value args[] = {a1, a2, a3};
  return caml_callbackN_exn(closure, 3, args);
}
/* callback.h (OCaml 5.3+): the result as a caml_result, an exception not raised */
CAMLexport caml_result caml_callbackN_res(value closure, int narg, value args[]) {
  value r = caml_callbackN_exn(closure, narg, args);
  return Is_exception_result(r) ? Result_exception(Extract_exception(r)) : Result_value(r);
}
CAMLexport caml_result caml_callback_res(value closure, value arg) { return caml_callbackN_res(closure, 1, &arg); }
CAMLexport caml_result caml_callback2_res(value closure, value a1, value a2) {
  value args[] = {a1, a2};
  return caml_callbackN_res(closure, 2, args);
}
CAMLexport caml_result caml_callback3_res(value closure, value a1, value a2, value a3) {
  value args[] = {a1, a2, a3};
  return caml_callbackN_res(closure, 3, args);
}
CAMLexport value caml_callbackN(value closure, int narg, value args[]) {
  value r = caml_callbackN_exn(closure, narg, args);
  if (Is_exception_result(r)) caml_raise(Extract_exception(r));
  return r;
}
CAMLexport value caml_callback(value closure, value arg) { return caml_callbackN(closure, 1, &arg); }
CAMLexport value caml_callback2(value closure, value a1, value a2) {
  value args[] = {a1, a2};
  return caml_callbackN(closure, 2, args);
}
CAMLexport value caml_callback3(value closure, value a1, value a2, value a3) {
  value args[] = {a1, a2, a3};
  return caml_callbackN(closure, 3, args);
}

/* caml_named_value returns a pointer to a value cell that stays valid. */
typedef struct named { char *name; value cell; struct named *next; } named;
static named *named_values = NULL;
static pthread_mutex_t named_lock = PTHREAD_MUTEX_INITIALIZER;

CAMLexport const value *caml_named_value(char const *name) {
  pthread_mutex_lock(&named_lock);
  for (named *n = named_values; n != NULL; n = n->next) {
    if (strcmp(n->name, name) == 0) { pthread_mutex_unlock(&named_lock); return &n->cell; }
  }
  pthread_mutex_unlock(&named_lock);
  value v = up_named_value(name); /* a permanent copy, or 0 when not registered */
  if (v == 0) return NULL;
  pthread_mutex_lock(&named_lock);
  named *n = malloc(sizeof(named));
  n->name = strdup(name);
  n->cell = v;
  n->next = named_values;
  named_values = n;
  pthread_mutex_unlock(&named_lock);
  return &n->cell;
}

/* Values that stand for Java objects without an OCaml memory representation
   (closures, Java references, channels, ...): a handle id that Java maps back. */
static int handle_compare(value a, value b) {
  intnat x = *(intnat *)Data_custom_val(a), y = *(intnat *)Data_custom_val(b);
  return x < y ? -1 : x > y;
}
static struct custom_operations handle_ops = {
  "_ocaml4j_handle", NULL, handle_compare, NULL, NULL, NULL, NULL, NULL
};
static struct custom_operations channel_ops = {
  "_chan", NULL, handle_compare, NULL, NULL, NULL, NULL, NULL
};

EXPORT value capi_alloc_handle(intnat id, int channel, int perm) {
  value v = perm ? alloc_perm(2, Custom_tag) : alloc_arena(2, Custom_tag);
  Field(v, 0) = (value)(channel ? &channel_ops : &handle_ops);
  *(intnat *)Data_custom_val(v) = id;
  return v;
}

EXPORT value capi_alloc_closure_handle(intnat id, int perm) {
  value v = perm ? alloc_perm(3, Closure_tag) : alloc_arena(3, Closure_tag);
  Field(v, 0) = (value)closure_marker;
  Field(v, 1) = Make_closinfo(1, 2);
  Field(v, 2) = Val_long(id);
  return v;
}

/* Kind of a value for Java: 0 other, 1 handle, 2 closure handle, 3 channel */
EXPORT intnat capi_handle_of(value v) {
  if (Is_long(v)) return -1;
  if (Tag_val(v) == Custom_tag && (Custom_ops_val(v) == &handle_ops || Custom_ops_val(v) == &channel_ops))
    return *(intnat *)Data_custom_val(v);
  if (Tag_val(v) == Closure_tag && Field(v, 0) == (value)closure_marker) return Long_val(Field(v, 2));
  return -1;
}

/* As in runtime/io.c: a primitive returning Val_int(fd), Sys_error EBADF for a closed channel. */
CAMLexport value caml_channel_descriptor(value vchannel) {
  if (Tag_val(vchannel) != Custom_tag || Custom_ops_val(vchannel) != &channel_ops)
    caml_invalid_argument("caml_channel_descriptor: not a channel");
  int fd = (int)up_channel_fd(*(intnat *)Data_custom_val(vchannel));
  if (fd == -1) { errno = EBADF; caml_sys_error(Val_int(0)); }
  return Val_int(fd);
}

void caml_unix_error(int errcode, const char *cmdname, value arg) {
  up_unix_error(errcode, cmdname, arg);
  raise_kind(EXN_JAVA, 0, NULL);
}
CAMLexport void caml_uerror(const char *cmdname, value arg) { caml_unix_error(errno, cmdname, arg); }
CAMLexport void unix_error(int errcode, const char *cmdname, value arg) { caml_unix_error(errcode, cmdname, arg); }
CAMLexport void uerror(const char *cmdname, value arg) { caml_unix_error(errno, cmdname, arg); }

/* ------------------------------------------------------------------ Unix socket helpers
   What otherlibs/unix exports to other stub libraries (lwt_unix): socket addresses
   (otherlibs/unix/socketaddr.c), the socket constant tables and the cloexec default.
   Unix.inet_addr is a 4- or 16-byte string, Unix.sockaddr is ADDR_UNIX of string (tag 0)
   | ADDR_INET of inet_addr * int (tag 1), as in OCaml. */

CAMLexport int caml_unix_cloexec_default = 0;
CAMLexport int caml_unix_socket_domain_table[] = { PF_UNIX, PF_INET, PF_INET6 };
CAMLexport int caml_unix_socket_type_table[] = { SOCK_STREAM, SOCK_DGRAM, SOCK_RAW, SOCK_SEQPACKET };

CAMLexport value caml_unix_alloc_inet_addr(struct in_addr *a) {
  return caml_alloc_initialized_string(4, (const char *)a);
}

CAMLexport value caml_unix_alloc_inet6_addr(struct in6_addr *a) {
  return caml_alloc_initialized_string(16, (const char *)a);
}

/* The names are parenthesised: OCaml 5.4+ headers also define them as macros accepting
   either address type (socketaddr.h). */
CAMLexport void (caml_unix_get_sockaddr)(value mladdr, struct sockaddr_storage *storage, socklen_t *adr_len) {
  union sock_addr_union *adr = (union sock_addr_union *)storage;
  switch (Tag_val(mladdr)) {
  case 0: { /* ADDR_UNIX */
    value path = Field(mladdr, 0);
    mlsize_t len = caml_string_length(path);
    memset(&adr->s_unix, 0, sizeof(struct sockaddr_un));
    adr->s_unix.sun_family = AF_UNIX;
    if (len >= sizeof(adr->s_unix.sun_path)) caml_unix_error(ENAMETOOLONG, "", path);
    /* Linux abstract sockets have names starting with '\0' */
    if (len > 0 && Byte(path, 0) != 0 && !caml_string_is_c_safe(path)) caml_unix_error(ENOENT, "", path);
    memmove(adr->s_unix.sun_path, String_val(path), len + 1);
    *adr_len = offsetof(struct sockaddr_un, sun_path) + len;
    break;
  }
  case 1: /* ADDR_INET */
    if (caml_string_length(Field(mladdr, 0)) == 16) {
      memset(&adr->s_inet6, 0, sizeof(struct sockaddr_in6));
      adr->s_inet6.sin6_family = AF_INET6;
      adr->s_inet6.sin6_addr = GET_INET6_ADDR(Field(mladdr, 0));
      adr->s_inet6.sin6_port = htons(Int_val(Field(mladdr, 1)));
      *adr_len = sizeof(struct sockaddr_in6);
    } else {
      memset(&adr->s_inet, 0, sizeof(struct sockaddr_in));
      adr->s_inet.sin_family = AF_INET;
      adr->s_inet.sin_addr = GET_INET_ADDR(Field(mladdr, 0));
      adr->s_inet.sin_port = htons(Int_val(Field(mladdr, 1)));
      *adr_len = sizeof(struct sockaddr_in);
    }
    break;
  }
}

CAMLexport value (caml_unix_alloc_sockaddr)(struct sockaddr *sa, socklen_t adr_len, int close_on_error) {
  union sock_addr_union *adr = (union sock_addr_union *)sa;
  value res, a;
  if (adr_len < offsetof(struct sockaddr, sa_data)) { /* an unnamed Unix domain socket */
    res = caml_alloc(1, 0);
    Field(res, 0) = caml_alloc_string(0);
    return res;
  }
  switch (adr->s_gen.sa_family) {
  case AF_UNIX: {
    size_t n = 0;
    if (adr_len > offsetof(struct sockaddr_un, sun_path)) {
      n = adr_len - offsetof(struct sockaddr_un, sun_path);
      /* NUL-terminated, except for abstract names */
      if (adr->s_unix.sun_path[0] != '\0') n = strnlen(adr->s_unix.sun_path, n);
    }
    a = caml_alloc_initialized_string(n, adr->s_unix.sun_path);
    res = caml_alloc(1, 0);
    Field(res, 0) = a;
    return res;
  }
  case AF_INET:
    a = caml_unix_alloc_inet_addr(&adr->s_inet.sin_addr);
    res = caml_alloc(2, 1);
    Field(res, 0) = a;
    Field(res, 1) = Val_int(ntohs(adr->s_inet.sin_port));
    return res;
  case AF_INET6:
    a = caml_unix_alloc_inet6_addr(&adr->s_inet6.sin6_addr);
    res = caml_alloc(2, 1);
    Field(res, 0) = a;
    Field(res, 1) = Val_int(ntohs(adr->s_inet6.sin6_port));
    return res;
  default:
    if (close_on_error != -1) close(close_on_error);
    caml_unix_error(EAFNOSUPPORT, "", Val_int(0));
    return Val_unit; /* not reached */
  }
}

/* ------------------------------------------------------------------ calling stubs */

/* Calls a primitive; returns 0 with *result set, or 1 when it raised (see capi_exn_*). */
EXPORT int capi_call(void *fn, intnat argc, value *args, value *result) {
  handler h;
  h.prev = ts->handler;
  h.local_roots = caml_state->local_roots;
  ts->handler = &h;
  if (setjmp(h.buf) != 0) {
    ts->handler = h.prev;
    caml_state->local_roots = h.local_roots;
    return 1;
  }
  value r;
  switch (argc) {
    case 0: r = ((value(*)(void))fn)(); break;
    case 1: r = ((value(*)(value))fn)(args[0]); break;
    case 2: r = ((value(*)(value, value))fn)(args[0], args[1]); break;
    case 3: r = ((value(*)(value, value, value))fn)(args[0], args[1], args[2]); break;
    case 4: r = ((value(*)(value, value, value, value))fn)(args[0], args[1], args[2], args[3]); break;
    case 5: r = ((value(*)(value, value, value, value, value))fn)(args[0], args[1], args[2], args[3], args[4]); break;
    default: r = ((value(*)(value *, int))fn)(args, (int)argc); break;
  }
  ts->handler = h.prev;
  caml_state->local_roots = h.local_roots;
  *result = r;
  return 0;
}


#define CAPI_TRY(h, on_raise) if (setjmp((h).buf) != 0) { ts->handler = (h).prev; on_raise; }

/* Calls a function pointer of a custom_operations structure through the trampoline. */
EXPORT int capi_custom_compare(value a, value b, int *out) {
  handler h;
  h.prev = ts->handler;
  h.local_roots = caml_state->local_roots;
  ts->handler = &h;
  CAPI_TRY(h, return 1)
  int (*cmp)(value, value) = Custom_ops_val(a)->compare;
  caml_state->compare_unordered = 0;
  *out = cmp == NULL ? (a < b ? -1 : a > b) : cmp(a, b);
  ts->handler = h.prev;
  return caml_state->compare_unordered ? 3 : 0;
}

/* compare_ext between an immediate and a custom block, in caller order: 0 ok, 1 raised, 2 no compare_ext. */
EXPORT int capi_custom_compare_ext(value a, value b, int *out) {
  value custom = Is_long(a) ? b : a;
  int (*cmp)(value, value) = Custom_ops_val(custom)->compare_ext;
  if (cmp == NULL) return 2;
  handler h;
  h.prev = ts->handler;
  h.local_roots = caml_state->local_roots;
  ts->handler = &h;
  CAPI_TRY(h, return 1)
  *out = cmp(a, b);
  ts->handler = h.prev;
  return 0;
}

EXPORT intnat capi_custom_hash(value v) {
  intnat (*h)(value) = Custom_ops_val(v)->hash;
  return h == NULL ? 0 : h(v);
}

EXPORT const char *capi_custom_identifier(value v) { return Custom_ops_val(v)->identifier; }

/* ------------------------------------------------------------------ allocation API */

CAMLexport value caml_alloc(mlsize_t wosize, tag_t tag) {
  value v = alloc_arena(wosize, tag);
  if (tag < No_scan_tag) for (mlsize_t i = 0; i < wosize; i++) Field(v, i) = Val_unit;
  return v;
}
CAMLexport value caml_alloc_small(mlsize_t wosize, tag_t tag) { return caml_alloc(wosize, tag); }
CAMLexport value caml_alloc_shr(mlsize_t wosize, tag_t tag) { return caml_alloc(wosize, tag); }
CAMLexport value caml_alloc_shr_noexc(mlsize_t wosize, tag_t tag) { return caml_alloc(wosize, tag); }
CAMLexport value caml_alloc_tuple(mlsize_t wosize) { return caml_alloc(wosize, 0); }
CAMLexport value caml_alloc_1(tag_t tag, value a) { value v = alloc_arena(1, tag); Field(v, 0) = a; return v; }
CAMLexport value caml_alloc_2(tag_t tag, value a, value b) {
  value v = alloc_arena(2, tag); Field(v, 0) = a; Field(v, 1) = b; return v;
}
CAMLexport value caml_alloc_3(tag_t tag, value a, value b, value c) {
  value v = alloc_arena(3, tag); Field(v, 0) = a; Field(v, 1) = b; Field(v, 2) = c; return v;
}
CAMLexport value caml_alloc_some(value x) { return caml_alloc_1(0, x); }
CAMLexport value caml_alloc_float_array(mlsize_t len) {
  return len == 0 ? Atom(0) : alloc_arena(len * Double_wosize, Double_array_tag);
}
CAMLexport value caml_alloc_string(mlsize_t len) {
  mlsize_t wosize = (len + sizeof(value)) / sizeof(value);
  value v = alloc_arena(wosize, String_tag);
  Field(v, wosize - 1) = 0;
  mlsize_t offset = Bsize_wsize(wosize) - 1;
  Byte(v, offset) = offset - len;
  return v;
}
CAMLexport value caml_alloc_initialized_string(mlsize_t len, const char *p) {
  value v = caml_alloc_string(len);
  memcpy((char *)String_val(v), p, len);
  return v;
}
CAMLexport value caml_copy_string(char const *s) { return caml_alloc_initialized_string(strlen(s), s); }
CAMLexport value caml_copy_string_array(char const *const *arr) {
  mlsize_t n = 0;
  while (arr[n] != NULL) n++;
  if (n == 0) return Atom(0);
  value v = caml_alloc(n, 0);
  for (mlsize_t i = 0; i < n; i++) Field(v, i) = caml_copy_string(arr[i]);
  return v;
}
CAMLexport value caml_alloc_array(value (*f)(char const *), char const *const *arr) {
  mlsize_t n = 0;
  while (arr[n] != NULL) n++;
  if (n == 0) return Atom(0);
  value v = caml_alloc(n, 0);
  for (mlsize_t i = 0; i < n; i++) Field(v, i) = f(arr[i]);
  return v;
}
CAMLexport value caml_copy_double(double d) {
  value v = alloc_arena(Double_wosize, Double_tag);
  Store_double_val(v, d);
  return v;
}
CAMLexport mlsize_t caml_string_length(value s) {
  mlsize_t temp = Bosize_val(s) - 1;
  return temp - Byte(s, temp);
}
CAMLexport int caml_string_is_c_safe(value s) { return strlen(String_val(s)) == caml_string_length(s); }
CAMLexport void caml_modify(volatile value *fp, value v) { *fp = v; }
CAMLexport void caml_initialize(volatile value *fp, value v) { *fp = v; }
CAMLexport int caml_is_double_array(value v) { return Tag_val(v) == Double_array_tag; }

/* Custom blocks: permanent memory, freed when Java drops them (or at release if nothing kept them). */
static value alloc_custom(const struct custom_operations *ops, uintnat bsz) {
  mlsize_t wosize = 1 + (bsz + sizeof(value) - 1) / sizeof(value);
  value v = alloc_perm(wosize, Custom_tag);
  Field(v, 0) = (value)ops;
  if (ts->nfresh == ts->cap_fresh) {
    ts->cap_fresh = ts->cap_fresh ? 2 * ts->cap_fresh : 64;
    ts->fresh = realloc(ts->fresh, ts->cap_fresh * sizeof(fresh_custom));
  }
  ts->fresh[ts->nfresh].v = v;
  ts->fresh[ts->nfresh].adopted = 0;
  ts->nfresh++;
  return v;
}
CAMLexport value caml_alloc_custom(const struct custom_operations *ops, uintnat size, mlsize_t mem, mlsize_t max) {
  (void)mem; (void)max;
  return alloc_custom(ops, size);
}
CAMLexport value caml_alloc_custom_mem(const struct custom_operations *ops, uintnat size, mlsize_t mem) {
  (void)mem;
  return alloc_custom(ops, size);
}
CAMLexport value caml_alloc_custom_dep(const struct custom_operations *ops, uintnat size, mlsize_t mem) {
  (void)mem;
  return alloc_custom(ops, size);
}

/* registered custom operations, by identifier (for unmarshalling) */
typedef struct ops_entry { const struct custom_operations *ops; struct ops_entry *next; } ops_entry;
static ops_entry *custom_ops_table = NULL;
static pthread_mutex_t ops_lock = PTHREAD_MUTEX_INITIALIZER;
CAMLexport void caml_register_custom_operations(const struct custom_operations *ops) {
  pthread_mutex_lock(&ops_lock);
  ops_entry *e = malloc(sizeof(ops_entry));
  e->ops = ops;
  e->next = custom_ops_table;
  custom_ops_table = e;
  pthread_mutex_unlock(&ops_lock);
}
EXPORT const struct custom_operations *capi_find_custom_ops(const char *id) {
  pthread_mutex_lock(&ops_lock);
  for (ops_entry *e = custom_ops_table; e != NULL; e = e->next) {
    if (strcmp(e->ops->identifier, id) == 0) { pthread_mutex_unlock(&ops_lock); return e->ops; }
  }
  pthread_mutex_unlock(&ops_lock);
  return NULL;
}

/* Boxed integers use the standard identifiers so marshalled data matches ocamlrun. */
static int int32_cmp(value a, value b) { int32_t x = Int32_val(a), y = Int32_val(b); return (x > y) - (x < y); }
static intnat int32_hash(value v) { return Int32_val(v); }
static int int64_cmp(value a, value b) { int64_t x = Int64_val(a), y = Int64_val(b); return (x > y) - (x < y); }
static intnat int64_hash(value v) { int64_t x = Int64_val(v); return (uint32_t)x ^ (uint32_t)(x >> 32); }
static int nativeint_cmp(value a, value b) { intnat x = Nativeint_val(a), y = Nativeint_val(b); return (x > y) - (x < y); }
CAMLexport const struct custom_operations caml_int32_ops = { "_i", NULL, int32_cmp, int32_hash, NULL, NULL, NULL, NULL };
CAMLexport const struct custom_operations caml_int64_ops = { "_j", NULL, int64_cmp, int64_hash, NULL, NULL, NULL, NULL };
CAMLexport const struct custom_operations caml_nativeint_ops = { "_n", NULL, nativeint_cmp, int64_hash, NULL, NULL, NULL, NULL };

CAMLexport value caml_copy_int32(int32_t i) {
  value v = alloc_arena(2, Custom_tag);
  Field(v, 0) = (value)&caml_int32_ops;
  *(int32_t *)Data_custom_val(v) = i;
  return v;
}
CAMLexport value caml_copy_int64(int64_t i) {
  value v = alloc_arena(2, Custom_tag);
  Field(v, 0) = (value)&caml_int64_ops;
  *(int64_t *)Data_custom_val(v) = i;
  return v;
}
CAMLexport value caml_copy_nativeint(intnat i) {
  value v = alloc_arena(2, Custom_tag);
  Field(v, 0) = (value)&caml_nativeint_ops;
  *(intnat *)Data_custom_val(v) = i;
  return v;
}

/* Bigarrays */
CAMLexport const int caml_ba_element_size[] = {
  4 /*FLOAT32*/, 8 /*FLOAT64*/, 1 /*SINT8*/, 1 /*UINT8*/, 2 /*SINT16*/, 2 /*UINT16*/, 4 /*INT32*/,
  8 /*INT64*/, sizeof(value) /*CAML_INT*/, sizeof(value) /*NATIVE_INT*/, 8 /*COMPLEX32*/, 16 /*COMPLEX64*/,
  1 /*CHAR*/, 2 /*FLOAT16*/
};
static void ba_finalize(value v) {
  struct caml_ba_array *b = Caml_ba_array_val(v);
  if ((b->flags & CAML_BA_MANAGED_MASK) == CAML_BA_MANAGED && b->proxy == NULL) free(b->data);
}
CAMLexport const struct custom_operations caml_ba_ops = { "_bigarr02", ba_finalize, NULL, NULL, NULL, NULL, NULL, NULL };

CAMLexport uintnat caml_ba_num_elts(struct caml_ba_array *b) {
  uintnat n = 1;
  for (int i = 0; i < b->num_dims; i++) n *= b->dim[i];
  return n;
}
CAMLexport uintnat caml_ba_byte_size(struct caml_ba_array *b) {
  return caml_ba_num_elts(b) * caml_ba_element_size[b->flags & CAML_BA_KIND_MASK];
}
CAMLexport value caml_ba_alloc(int flags, int num_dims, void *data, intnat *dim) {
  uintnat bytes = caml_ba_element_size[flags & CAML_BA_KIND_MASK];
  for (int i = 0; i < num_dims; i++) bytes *= dim[i];
  if (data == NULL) {
    data = calloc(bytes ? bytes : 1, 1);
    if (data == NULL) caml_raise_out_of_memory();
    flags |= CAML_BA_MANAGED;
  }
  value v = alloc_custom(&caml_ba_ops, SIZEOF_BA_ARRAY + num_dims * sizeof(intnat));
  struct caml_ba_array *b = Caml_ba_array_val(v);
  b->data = data;
  b->num_dims = num_dims;
  b->flags = flags;
  b->proxy = NULL;
  for (int i = 0; i < num_dims; i++) b->dim[i] = dim[i];
  return v;
}
CAMLexport value caml_ba_alloc_dims(int flags, int num_dims, void *data, ...) {
  va_list ap;
  intnat dim[CAML_BA_MAX_NUM_DIMS];
  va_start(ap, data);
  for (int i = 0; i < num_dims; i++) dim[i] = va_arg(ap, intnat);
  va_end(ap);
  return caml_ba_alloc(flags, num_dims, data, dim);
}

/* A bigarray custom block over Java-owned memory (external: C never frees it). */
EXPORT value capi_alloc_bigarray(int flags, int num_dims, void *data, intnat *dim) {
  mlsize_t wosize = 1 + (SIZEOF_BA_ARRAY + num_dims * sizeof(intnat) + sizeof(value) - 1) / sizeof(value);
  value v = alloc_arena(wosize, Custom_tag);
  Field(v, 0) = (value)&caml_ba_ops;
  struct caml_ba_array *b = Caml_ba_array_val(v);
  b->data = data;
  b->num_dims = num_dims;
  b->flags = flags & ~CAML_BA_MANAGED_MASK;
  b->proxy = NULL;
  for (int i = 0; i < num_dims; i++) b->dim[i] = dim[i];
  return v;
}

/* ------------------------------------------------------------------ global roots */

static void add_root(value *r) {
  pthread_mutex_lock(&roots_lock);
  if (nroots == cap_roots) {
    cap_roots = cap_roots ? 2 * cap_roots : 64;
    roots = realloc(roots, cap_roots * sizeof(value *));
  }
  roots[nroots++] = r;
  pthread_mutex_unlock(&roots_lock);
}
static void remove_root(value *r) {
  pthread_mutex_lock(&roots_lock);
  for (size_t i = 0; i < nroots; i++) {
    if (roots[i] == r) { roots[i] = roots[--nroots]; break; }
  }
  pthread_mutex_unlock(&roots_lock);
}
CAMLexport void caml_register_global_root(value *r) { add_root(r); }
CAMLexport void caml_remove_global_root(value *r) { remove_root(r); }
CAMLexport void caml_register_generational_global_root(value *r) { add_root(r); }
CAMLexport void caml_remove_generational_global_root(value *r) { remove_root(r); }
CAMLexport void caml_modify_generational_global_root(value *r, value v) { *r = v; }

/* ------------------------------------------------------------------ threads, signals, memory */

#define BLOCK_RELEASE 0
#define BLOCK_ACQUIRE 1
#define BLOCK_THREAD_EXIT 2

/* Blocking sections release the domain's master lock, so that other OCaml threads run while C
   blocks (caml_release_runtime_system / caml_acquire_runtime_system are the same functions). */
CAMLexport void caml_enter_blocking_section(void) {
  if (ts == NULL || ts->blocking) return;
  ts->blocking = 1;
  ts->held = up_blocking != NULL ? up_blocking(BLOCK_RELEASE, 0) : 0;
}
CAMLexport void caml_leave_blocking_section(void) {
  if (ts == NULL || !ts->blocking) return;
  ts->blocking = 0;
  if (up_blocking != NULL) up_blocking(BLOCK_ACQUIRE, ts->held);
  ts->held = 0;
}
CAMLexport void caml_enter_blocking_section_no_pending(void) { caml_enter_blocking_section(); }
CAMLexport void caml_process_pending_actions(void) {}
CAMLexport value caml_process_pending_actions_exn(void) { return Val_unit; }
CAMLexport caml_result caml_process_pending_actions_res(void) { return Result_unit; }

/* A thread created by C becomes known to the runtime, outside the master lock: it takes the lock
   with caml_leave_blocking_section (caml_acquire_runtime_system) before calling OCaml. Returns 0
   if the thread already has OCaml state, as OCaml does. */
CAMLexport int caml_c_thread_register(void) {
  if (ts != NULL) return 0;
  capi_thread_init();
  ts->foreign = 1;
  ts->blocking = 1;
  ts->held = 1; /* leaving the blocking section takes the lock once */
  return 1;
}

/* threads.h (OCaml 5.5): a C thread registered in a given domain. Domains here are JVM threads
   sharing one runtime, and a C thread runs its callbacks wherever it is: the domain is not
   recorded. */
CAMLexport int caml_c_thread_register_in_domain(uintnat dom_unique_id) {
  (void)dom_unique_id;
  return caml_c_thread_register();
}

CAMLexport int caml_c_thread_unregister(void) {
  if (ts == NULL || !ts->foreign) return 0;
  /* drops the callback context (Java) and the lock, if the thread still holds it */
  if (up_blocking != NULL) up_blocking(BLOCK_THREAD_EXIT, ts->blocking ? 0 : 1);
  while (ts->chunk != NULL) {
    chunk *c = ts->chunk;
    ts->chunk = c->prev;
    free(c);
  }
  free(ts->fresh);
  free(ts->ser_buf);
  free(ts);
  ts = NULL;
  free(caml_state);
  caml_state = NULL;
  return 1;
}

CAMLexport caml_stat_block caml_stat_alloc(asize_t sz) {
  void *p = malloc(sz ? sz : 1);
  if (p == NULL) caml_raise_out_of_memory();
  return p;
}
CAMLexport caml_stat_block caml_stat_alloc_noexc(asize_t sz) { return malloc(sz ? sz : 1); }
CAMLexport caml_stat_block caml_stat_calloc_noexc(asize_t n, asize_t sz) { return calloc(n ? n : 1, sz ? sz : 1); }
CAMLexport void caml_stat_free(caml_stat_block p) { free(p); }
CAMLexport caml_stat_block caml_stat_resize(caml_stat_block p, asize_t sz) {
  void *q = realloc(p, sz ? sz : 1);
  if (q == NULL) caml_raise_out_of_memory();
  return q;
}
CAMLexport caml_stat_block caml_stat_resize_noexc(caml_stat_block p, asize_t sz) { return realloc(p, sz ? sz : 1); }
CAMLexport caml_stat_string caml_stat_strdup(const char *s) { return strdup(s); }
CAMLexport caml_stat_block caml_stat_calloc(asize_t n, asize_t sz) {
  void *p = calloc(n ? n : 1, sz ? sz : 1);
  if (p == NULL) caml_raise_out_of_memory();
  return p;
}
/* a copy of the first size bytes (NULs included), NUL-terminated as OCaml's */
CAMLexport caml_stat_string caml_stat_memdup(const char *s, asize_t size, asize_t *out_size) {
  /* as OCaml's: exactly [size] bytes, not NUL-terminated */
  char *p = caml_stat_alloc(size);
  memcpy(p, s, size);
  if (out_size != NULL) *out_size = size;
  return p;
}

/* ------------------------------------------------------------------ hashing (runtime/hash.c) */

#define ROTL32(x, n) ((x) << n | (x) >> (32 - n))
#define MIX(h, d) \
  d *= 0xcc9e2d51; d = ROTL32(d, 15); d *= 0x1b873593; h ^= d; h = ROTL32(h, 13); h = h * 5 + 0xe6546b64;

CAMLexport uint32_t caml_hash_mix_uint32(uint32_t h, uint32_t d) { MIX(h, d); return h; }
CAMLexport uint32_t caml_hash_mix_intnat(uint32_t h, intnat d) {
#ifdef ARCH_SIXTYFOUR
  uint32_t n = (uint32_t)(d >> 32) ^ (uint32_t)(d >> 63) ^ (uint32_t)d;
#else
  uint32_t n = (uint32_t)d;
#endif
  return caml_hash_mix_uint32(h, n);
}
CAMLexport uint32_t caml_hash_mix_int64(uint32_t h, int64_t d) {
  h = caml_hash_mix_uint32(h, (uint32_t)d);
  return caml_hash_mix_uint32(h, (uint32_t)(d >> 32));
}
CAMLexport uint32_t caml_hash_mix_double(uint32_t hash, double d) {
  union { double d; uint64_t i; } u;
  u.d = d;
  uint32_t h = (uint32_t)(u.i >> 32), l = (uint32_t)u.i;
  if ((h & 0x7FF00000) == 0x7FF00000 && (l | (h & 0xFFFFF)) != 0) { h = 0x7FF00000; l = 0x00000001; }
  else if (h == 0x80000000 && l == 0) { h = 0; }
  hash = caml_hash_mix_uint32(hash, l);
  return caml_hash_mix_uint32(hash, h);
}
CAMLexport uint32_t caml_hash_mix_float(uint32_t hash, float d) {
  union { float f; uint32_t i; } u;
  u.f = d;
  uint32_t n = u.i;
  if ((n & 0x7F800000) == 0x7F800000 && (n & 0x007FFFFF) != 0) n = 0x7F800001;
  else if (n == 0x80000000) n = 0;
  return caml_hash_mix_uint32(hash, n);
}
CAMLexport value caml_hash_variant(char const *tag) {
  /* runtime/hash.c: hash of a variant name, as used by caml_get_public_method callers */
  uint32_t accu = 0;
  for (; *tag != 0; tag++) accu = 223 * accu + (unsigned char)*tag;
  return Val_long(accu & 0x3FFFFFFF);
}

CAMLexport uint32_t caml_hash_mix_string(uint32_t h, value s) {
  mlsize_t len = caml_string_length(s);
  mlsize_t i;
  uint32_t w;
  for (i = 0; i + 4 <= len; i += 4) {
    memcpy(&w, &Byte_u(s, i), 4);
    MIX(h, w);
  }
  w = 0;
  switch (len & 3) {
    case 3: w = Byte_u(s, i + 2) << 16; /* fallthrough */
    case 2: w |= Byte_u(s, i + 1) << 8; /* fallthrough */
    case 1: w |= Byte_u(s, i); MIX(h, w);
  }
  h ^= (uint32_t)len;
  return h;
}

/* ------------------------------------------------------------------ (de)serialisation for custom blocks */

static void ser_put(const void *p, size_t n) {
  if (ts->ser_len + n > ts->ser_cap) {
    ts->ser_cap = (ts->ser_len + n) * 2 + 64;
    ts->ser_buf = realloc(ts->ser_buf, ts->ser_cap);
  }
  memcpy(ts->ser_buf + ts->ser_len, p, n);
  ts->ser_len += n;
}
static void ser_be(uint64_t v, int n) {
  unsigned char b[8];
  for (int i = 0; i < n; i++) b[i] = (unsigned char)(v >> (8 * (n - 1 - i)));
  ser_put(b, n);
}
CAMLexport void caml_serialize_int_1(int i) { ser_be((uint64_t)i, 1); }
CAMLexport void caml_serialize_int_2(int i) { ser_be((uint64_t)i, 2); }
CAMLexport void caml_serialize_int_4(int32_t i) { ser_be((uint64_t)(uint32_t)i, 4); }
CAMLexport void caml_serialize_int_8(int64_t i) { ser_be((uint64_t)i, 8); }
CAMLexport void caml_serialize_float_4(float f) { union { float f; uint32_t i; } u; u.f = f; ser_be(u.i, 4); }
CAMLexport void caml_serialize_float_8(double f) { union { double f; uint64_t i; } u; u.f = f; ser_be(u.i, 8); }
static void ser_block(const void *data, intnat len, int sz) {
  const unsigned char *p = data;
  for (intnat i = 0; i < len; i++) {
    uint64_t v = 0;
    memcpy(&v, p + i * sz, sz); /* little-endian host */
    ser_be(v, sz);
  }
}
CAMLexport void caml_serialize_block_1(void *data, intnat len) { ser_put(data, len); }
CAMLexport void caml_serialize_block_2(void *data, intnat len) { ser_block(data, len, 2); }
CAMLexport void caml_serialize_block_4(void *data, intnat len) { ser_block(data, len, 4); }
CAMLexport void caml_serialize_block_8(void *data, intnat len) { ser_block(data, len, 8); }
CAMLexport void caml_serialize_block_float_8(void *data, intnat len) { ser_block(data, len, 8); }

static uint64_t de_be(int n) {
  if (ts->de_pos + n > ts->de_len) caml_failwith("input_value: truncated custom block");
  uint64_t v = 0;
  for (int i = 0; i < n; i++) v = (v << 8) | ts->de_buf[ts->de_pos + i];
  ts->de_pos += n;
  return v;
}
CAMLexport int caml_deserialize_uint_1(void) { return (int)de_be(1); }
CAMLexport int caml_deserialize_sint_1(void) { return (int8_t)de_be(1); }
CAMLexport int caml_deserialize_uint_2(void) { return (int)de_be(2); }
CAMLexport int caml_deserialize_sint_2(void) { return (int16_t)de_be(2); }
CAMLexport uint32_t caml_deserialize_uint_4(void) { return (uint32_t)de_be(4); }
CAMLexport int32_t caml_deserialize_sint_4(void) { return (int32_t)de_be(4); }
CAMLexport uint64_t caml_deserialize_uint_8(void) { return de_be(8); }
CAMLexport int64_t caml_deserialize_sint_8(void) { return (int64_t)de_be(8); }
CAMLexport float caml_deserialize_float_4(void) { union { float f; uint32_t i; } u; u.i = (uint32_t)de_be(4); return u.f; }
CAMLexport double caml_deserialize_float_8(void) { union { double f; uint64_t i; } u; u.i = de_be(8); return u.f; }
static void de_block(void *data, intnat len, int sz) {
  unsigned char *p = data;
  for (intnat i = 0; i < len; i++) { uint64_t v = de_be(sz); memcpy(p + i * sz, &v, sz); }
}
CAMLexport void caml_deserialize_block_1(void *data, intnat len) {
  if (ts->de_pos + len > ts->de_len) caml_failwith("input_value: truncated custom block");
  memcpy(data, ts->de_buf + ts->de_pos, len);
  ts->de_pos += len;
}
CAMLexport void caml_deserialize_block_2(void *data, intnat len) { de_block(data, len, 2); }
CAMLexport void caml_deserialize_block_4(void *data, intnat len) { de_block(data, len, 4); }
CAMLexport void caml_deserialize_block_8(void *data, intnat len) { de_block(data, len, 8); }
CAMLexport void caml_deserialize_block_float_8(void *data, intnat len) { de_block(data, len, 8); }
CAMLexport void caml_deserialize_error(const char *msg) { caml_failwith(msg); }

/* Serializes a custom block: returns its bytes (valid until the next call) and sizes. */
EXPORT const unsigned char *capi_serialize(value v, intnat *len, uintnat *sz32, uintnat *sz64, int *status) {
  handler h;
  h.prev = ts->handler;
  h.local_roots = caml_state->local_roots;
  ts->handler = &h;
  CAPI_TRY(h, *status = 1; return NULL)
  ts->ser_len = 0;
  void (*s)(value, uintnat *, uintnat *) = Custom_ops_val(v)->serialize;
  if (s == NULL) caml_invalid_argument("output_value: abstract value (Custom)");
  s(v, sz32, sz64);
  ts->handler = h.prev;
  *len = (intnat)ts->ser_len;
  *status = 0;
  return ts->ser_buf;
}

/* Deserializes a custom block with registered operations; returns the (permanent) block. */
EXPORT value capi_deserialize(const struct custom_operations *ops, const unsigned char *data, intnat len,
                              uintnat size, intnat *consumed, int *status) {
  handler h;
  h.prev = ts->handler;
  h.local_roots = caml_state->local_roots;
  ts->handler = &h;
  CAPI_TRY(h, *status = 1; return Val_unit)
  value v = alloc_custom(ops, size);
  ts->de_buf = data;
  ts->de_pos = 0;
  ts->de_len = (size_t)len;
  ops->deserialize(Data_custom_val(v));
  *consumed = (intnat)ts->de_pos;
  ts->handler = h.prev;
  *status = 0;
  return v;
}

/* Layout facts Java checks at startup against its own assumptions. */
EXPORT intnat capi_abi(int what) {
  switch (what) {
    case 0: return 50502; /* OCaml version the headers are from: 5.5.2 */
    case 1: return sizeof(value);
    case 2: return Make_header(3, 7, 0);
    case 3: return SIZEOF_BA_ARRAY;
    case 4: return Make_closinfo(1, 2);
    default: return -1;
  }
}

/* ------------------------------------------------------------------ more runtime functions (needed by dune's stubs) */

CAMLexport int caml_convert_flag_list(value list, const int *flags)
{
  int res = 0;
  for (/*nothing*/; list != Val_emptylist; list = Field(list, 1))
    res |= flags[Int_val(Field(list, 0))];
  return res;
}

#include <signal.h>
#ifndef SIGPOLL
#define SIGPOLL -1 /* macOS: no such signal */
#endif
static const int posix_signals[] = {
  SIGABRT, SIGALRM, SIGFPE, SIGHUP, SIGILL, SIGINT, SIGKILL, SIGPIPE, SIGQUIT, SIGSEGV, SIGTERM, SIGUSR1,
  SIGUSR2, SIGCHLD, SIGCONT, SIGSTOP, SIGTSTP, SIGTTIN, SIGTTOU, SIGVTALRM, SIGPROF, SIGBUS, SIGPOLL,
  SIGSYS, SIGTRAP, SIGURG, SIGXCPU, SIGXFSZ };
CAMLexport int caml_convert_signal_number(int signo)
{
  if (signo < 0 && signo >= -(sizeof(posix_signals) / sizeof(int)))
    return posix_signals[-signo-1];
  else
    return signo;
}

CAMLexport int caml_rev_convert_signal_number(int signo)
{
  int i;
  for (i = 0; i < sizeof(posix_signals) / sizeof(int); i++)
    if (signo == posix_signals[i]) return -i - 1;
  return signo;
}

void caml_unix_check_path(value path, const char *cmdname) {
  if (!caml_string_is_c_safe(path)) caml_unix_error(ENOENT, cmdname, path);
}

/* MD5 (runtime/md5.c: Colin Plumb's public-domain implementation, as in the OCaml runtime) */
#include <caml/md5.h>
/* all supported platforms are little-endian */
#define byteReverse(buf, len)   /* Nothing */

CAMLexport void caml_MD5Init(struct MD5Context *ctx)
{
    ctx->buf[0] = 0x67452301;
    ctx->buf[1] = 0xefcdab89;
    ctx->buf[2] = 0x98badcfe;
    ctx->buf[3] = 0x10325476;

    ctx->bits[0] = 0;
    ctx->bits[1] = 0;
}

/*
 * Update context to reflect the concatenation of another buffer full
 * of bytes.
 */
CAMLexport void caml_MD5Update(struct MD5Context *ctx, unsigned char *buf,
                               uintnat len)
{
    uint32_t t;

    /* Update bitcount */

    t = ctx->bits[0];
    if ((ctx->bits[0] = t + ((uint32_t) len << 3)) < t)
        ctx->bits[1]++;         /* Carry from low to high */
    ctx->bits[1] += len >> 29;

    t = (t >> 3) & 0x3f;        /* Bytes already in shsInfo->data */

    /* Handle any leading odd-sized chunks */

    if (t) {
        unsigned char *p = (unsigned char *) ctx->in + t;

        t = 64 - t;
        if (len < t) {
            memcpy(p, buf, len);
            return;
        }
        memcpy(p, buf, t);
        byteReverse(ctx->in, 16);
        caml_MD5Transform(ctx->buf, (uint32_t *) ctx->in);
        buf += t;
        len -= t;
    }
    /* Process data in 64-byte chunks */

    while (len >= 64) {
        memcpy(ctx->in, buf, 64);
        byteReverse(ctx->in, 16);
        caml_MD5Transform(ctx->buf, (uint32_t *) ctx->in);
        buf += 64;
        len -= 64;
    }

    /* Handle any remaining bytes of data. */

    memcpy(ctx->in, buf, len);
}

/*
 * Final wrapup - pad to 64-byte boundary with the bit pattern
 * 1 0* (64-bit count of bits processed, MSB-first)
 */
CAMLexport void caml_MD5Final(unsigned char *digest, struct MD5Context *ctx)
{
    unsigned count;
    unsigned char *p;

    /* Compute number of bytes mod 64 */
    count = (ctx->bits[0] >> 3) & 0x3F;

    /* Set the first char of padding to 0x80.  This is safe since there is
       always at least one byte free */
    p = ctx->in + count;
    *p++ = 0x80;

    /* Bytes of padding needed to make 64 bytes */
    count = 64 - 1 - count;

    /* Pad out to 56 mod 64 */
    if (count < 8) {
        /* Two lots of padding:  Pad the first block to 64 bytes */
        memset(p, 0, count);
        byteReverse(ctx->in, 16);
        caml_MD5Transform(ctx->buf, (uint32_t *) ctx->in);

        /* Now fill the next block with 56 bytes */
        memset(ctx->in, 0, 56);
    } else {
        /* Pad block to 56 bytes */
        memset(p, 0, count - 8);
    }
    byteReverse(ctx->in, 14);

    /* Append length in bits and transform */
    ((uint32_t *) ctx->in)[14] = ctx->bits[0];
    ((uint32_t *) ctx->in)[15] = ctx->bits[1];

    caml_MD5Transform(ctx->buf, (uint32_t *) ctx->in);
    byteReverse((unsigned char *) ctx->buf, 4);
    memcpy(digest, ctx->buf, 16);
    memset(ctx, 0, sizeof(*ctx));        /* In case it's sensitive */
}

/* The four core functions - F1 is optimized somewhat */

/* #define F1(x, y, z) (x & y | ~x & z) */
#define F1(x, y, z) (z ^ (x & (y ^ z)))
#define F2(x, y, z) F1(z, x, y)
#define F3(x, y, z) (x ^ y ^ z)
#define F4(x, y, z) (y ^ (x | ~z))

/* This is the central step in the MD5 algorithm. */
#define MD5STEP(f, w, x, y, z, data, s) \
        ( w += f(x, y, z) + data,  w = w<<s | w>>(32-s),  w += x )

/*
 * The core of the MD5 algorithm, this alters an existing MD5 hash to
 * reflect the addition of 16 longwords of new data.  caml_MD5Update blocks
 * the data and converts bytes into longwords for this routine.
 */
CAMLexport void caml_MD5Transform(uint32_t *buf, uint32_t *in)
{
    register uint32_t a, b, c, d;

    a = buf[0];
    b = buf[1];
    c = buf[2];
    d = buf[3];

    MD5STEP(F1, a, b, c, d, in[0] + 0xd76aa478, 7);
    MD5STEP(F1, d, a, b, c, in[1] + 0xe8c7b756, 12);
    MD5STEP(F1, c, d, a, b, in[2] + 0x242070db, 17);
    MD5STEP(F1, b, c, d, a, in[3] + 0xc1bdceee, 22);
    MD5STEP(F1, a, b, c, d, in[4] + 0xf57c0faf, 7);
    MD5STEP(F1, d, a, b, c, in[5] + 0x4787c62a, 12);
    MD5STEP(F1, c, d, a, b, in[6] + 0xa8304613, 17);
    MD5STEP(F1, b, c, d, a, in[7] + 0xfd469501, 22);
    MD5STEP(F1, a, b, c, d, in[8] + 0x698098d8, 7);
    MD5STEP(F1, d, a, b, c, in[9] + 0x8b44f7af, 12);
    MD5STEP(F1, c, d, a, b, in[10] + 0xffff5bb1, 17);
    MD5STEP(F1, b, c, d, a, in[11] + 0x895cd7be, 22);
    MD5STEP(F1, a, b, c, d, in[12] + 0x6b901122, 7);
    MD5STEP(F1, d, a, b, c, in[13] + 0xfd987193, 12);
    MD5STEP(F1, c, d, a, b, in[14] + 0xa679438e, 17);
    MD5STEP(F1, b, c, d, a, in[15] + 0x49b40821, 22);

    MD5STEP(F2, a, b, c, d, in[1] + 0xf61e2562, 5);
    MD5STEP(F2, d, a, b, c, in[6] + 0xc040b340, 9);
    MD5STEP(F2, c, d, a, b, in[11] + 0x265e5a51, 14);
    MD5STEP(F2, b, c, d, a, in[0] + 0xe9b6c7aa, 20);
    MD5STEP(F2, a, b, c, d, in[5] + 0xd62f105d, 5);
    MD5STEP(F2, d, a, b, c, in[10] + 0x02441453, 9);
    MD5STEP(F2, c, d, a, b, in[15] + 0xd8a1e681, 14);
    MD5STEP(F2, b, c, d, a, in[4] + 0xe7d3fbc8, 20);
    MD5STEP(F2, a, b, c, d, in[9] + 0x21e1cde6, 5);
    MD5STEP(F2, d, a, b, c, in[14] + 0xc33707d6, 9);
    MD5STEP(F2, c, d, a, b, in[3] + 0xf4d50d87, 14);
    MD5STEP(F2, b, c, d, a, in[8] + 0x455a14ed, 20);
    MD5STEP(F2, a, b, c, d, in[13] + 0xa9e3e905, 5);
    MD5STEP(F2, d, a, b, c, in[2] + 0xfcefa3f8, 9);
    MD5STEP(F2, c, d, a, b, in[7] + 0x676f02d9, 14);
    MD5STEP(F2, b, c, d, a, in[12] + 0x8d2a4c8a, 20);

    MD5STEP(F3, a, b, c, d, in[5] + 0xfffa3942, 4);
    MD5STEP(F3, d, a, b, c, in[8] + 0x8771f681, 11);
    MD5STEP(F3, c, d, a, b, in[11] + 0x6d9d6122, 16);
    MD5STEP(F3, b, c, d, a, in[14] + 0xfde5380c, 23);
    MD5STEP(F3, a, b, c, d, in[1] + 0xa4beea44, 4);
    MD5STEP(F3, d, a, b, c, in[4] + 0x4bdecfa9, 11);
    MD5STEP(F3, c, d, a, b, in[7] + 0xf6bb4b60, 16);
    MD5STEP(F3, b, c, d, a, in[10] + 0xbebfbc70, 23);
    MD5STEP(F3, a, b, c, d, in[13] + 0x289b7ec6, 4);
    MD5STEP(F3, d, a, b, c, in[0] + 0xeaa127fa, 11);
    MD5STEP(F3, c, d, a, b, in[3] + 0xd4ef3085, 16);
    MD5STEP(F3, b, c, d, a, in[6] + 0x04881d05, 23);
    MD5STEP(F3, a, b, c, d, in[9] + 0xd9d4d039, 4);
    MD5STEP(F3, d, a, b, c, in[12] + 0xe6db99e5, 11);
    MD5STEP(F3, c, d, a, b, in[15] + 0x1fa27cf8, 16);
    MD5STEP(F3, b, c, d, a, in[2] + 0xc4ac5665, 23);

    MD5STEP(F4, a, b, c, d, in[0] + 0xf4292244, 6);
    MD5STEP(F4, d, a, b, c, in[7] + 0x432aff97, 10);
    MD5STEP(F4, c, d, a, b, in[14] + 0xab9423a7, 15);
    MD5STEP(F4, b, c, d, a, in[5] + 0xfc93a039, 21);
    MD5STEP(F4, a, b, c, d, in[12] + 0x655b59c3, 6);
    MD5STEP(F4, d, a, b, c, in[3] + 0x8f0ccc92, 10);
    MD5STEP(F4, c, d, a, b, in[10] + 0xffeff47d, 15);
    MD5STEP(F4, b, c, d, a, in[1] + 0x85845dd1, 21);
    MD5STEP(F4, a, b, c, d, in[8] + 0x6fa87e4f, 6);
    MD5STEP(F4, d, a, b, c, in[15] + 0xfe2ce6e0, 10);
    MD5STEP(F4, c, d, a, b, in[6] + 0xa3014314, 15);
    MD5STEP(F4, b, c, d, a, in[13] + 0x4e0811a1, 21);
    MD5STEP(F4, a, b, c, d, in[4] + 0xf7537e82, 6);
    MD5STEP(F4, d, a, b, c, in[11] + 0xbd3af235, 10);
    MD5STEP(F4, c, d, a, b, in[2] + 0x2ad7d2bb, 15);
    MD5STEP(F4, b, c, d, a, in[9] + 0xeb86d391, 21);

    buf[0] += a;
    buf[1] += b;
    buf[2] += c;
    buf[3] += d;
}

/* ------------------------------------------------------------------ more of the public C API
   Functions declared in OCaml 5.5.2's installed headers that stubs may call (capi/MISSING-API.md),
   most ported from OCaml's runtime. */

/* Runs the runtime primitive name (implemented in Java) on args; raises its exception. */
static value call_primitive(const char *name, int argc, value *args) {
  value result = Val_unit;
  int status = up_primitive(name, argc, args, &result);
  if (status == 1) caml_raise(result);
  if (status != 0) capi_raise_java();
  return result;
}

CAMLexport value caml_alloc_4(tag_t tag, value a, value b, value c, value d) {
  value v = alloc_arena(4, tag);
  Field(v, 0) = a; Field(v, 1) = b; Field(v, 2) = c; Field(v, 3) = d;
  return v;
}
CAMLexport value caml_alloc_5(tag_t tag, value a, value b, value c, value d, value e) {
  value v = alloc_arena(5, tag);
  Field(v, 0) = a; Field(v, 1) = b; Field(v, 2) = c; Field(v, 3) = d; Field(v, 4) = e;
  return v;
}
CAMLexport value caml_alloc_6(tag_t tag, value a, value b, value c, value d, value e, value f) {
  value v = alloc_arena(6, tag);
  Field(v, 0) = a; Field(v, 1) = b; Field(v, 2) = c; Field(v, 3) = d; Field(v, 4) = e; Field(v, 5) = f;
  return v;
}
CAMLexport value caml_alloc_7(tag_t tag, value a, value b, value c, value d, value e, value f, value g) {
  value v = alloc_arena(7, tag);
  Field(v, 0) = a; Field(v, 1) = b; Field(v, 2) = c; Field(v, 3) = d; Field(v, 4) = e; Field(v, 5) = f;
  Field(v, 6) = g;
  return v;
}
CAMLexport value caml_alloc_8(tag_t tag, value a, value b, value c, value d, value e, value f, value g,
                              value h) {
  value v = alloc_arena(8, tag);
  Field(v, 0) = a; Field(v, 1) = b; Field(v, 2) = c; Field(v, 3) = d; Field(v, 4) = e; Field(v, 5) = f;
  Field(v, 6) = g; Field(v, 7) = h;
  return v;
}
CAMLexport value caml_alloc_9(tag_t tag, value a, value b, value c, value d, value e, value f, value g,
                              value h, value i) {
  value v = alloc_arena(9, tag);
  Field(v, 0) = a; Field(v, 1) = b; Field(v, 2) = c; Field(v, 3) = d; Field(v, 4) = e; Field(v, 5) = f;
  Field(v, 6) = g; Field(v, 7) = h; Field(v, 8) = i;
  return v;
}

CAMLexport value caml_alloc_sprintf(const char *format, ...) {
  va_list args;
  char small[128];
  va_start(args, format);
  int n = vsnprintf(small, sizeof small, format, args);
  va_end(args);
  if (n < 0) caml_failwith("caml_alloc_sprintf");
  if ((size_t)n < sizeof small) return caml_alloc_initialized_string((mlsize_t)n, small);
  value res = caml_alloc_string((mlsize_t)n);
  va_start(args, format);
  vsnprintf((char *)Bytes_val(res), (size_t)n + 1, format, args);
  va_end(args);
  return res;
}

CAMLexport value caml_alloc_shr_reserved(mlsize_t wosize, tag_t tag, reserved_t reserved) {
  (void)reserved; /* header reserved bits (profiling info) are not kept */
  return caml_alloc_shr(wosize, tag);
}

/* custom blocks with only a finaliser (custom.c): one set of operations per function */
typedef struct final_ops { struct custom_operations ops; struct final_ops *next; } final_ops;
static final_ops *final_ops_list = NULL;
static pthread_mutex_t final_ops_lock = PTHREAD_MUTEX_INITIALIZER;

CAMLexport value caml_alloc_final(mlsize_t len, final_fun fn, mlsize_t mem, mlsize_t max) {
  pthread_mutex_lock(&final_ops_lock);
  final_ops *f = final_ops_list;
  while (f != NULL && f->ops.finalize != fn) f = f->next;
  if (f == NULL) {
    f = calloc(1, sizeof *f);
    if (f == NULL) { pthread_mutex_unlock(&final_ops_lock); caml_raise_out_of_memory(); }
    f->ops.identifier = "_final";
    f->ops.finalize = fn; /* compare, hash, serialize: the defaults (NULL) */
    f->next = final_ops_list;
    final_ops_list = f;
  }
  pthread_mutex_unlock(&final_ops_lock);
  return caml_alloc_custom(&f->ops, len * sizeof(value), mem, max);
}

CAMLexport mlsize_t caml_array_length(value array) {
  if (Tag_val(array) == Double_array_tag) return Wosize_val(array) / Double_wosize;
  return Wosize_val(array);
}

CAMLexport void caml_fatal_error(const char *msg, ...) {
  va_list ap;
  fputs("Fatal error: ", stderr);
  va_start(ap, msg);
  vfprintf(stderr, msg, ap);
  va_end(ap);
  fputc('\n', stderr);
  fflush(stderr);
  abort();
}

/* GC pacing: the JVM's collector paces itself */
CAMLexport void caml_alloc_dependent_memory(mlsize_t bsz) { (void)bsz; }
CAMLexport void caml_free_dependent_memory(mlsize_t bsz) { (void)bsz; }
CAMLexport void caml_adjust_gc_speed(mlsize_t res, mlsize_t max) { (void)res; (void)max; }
CAMLexport void caml_adjust_minor_gc_speed(mlsize_t res, mlsize_t max) { (void)res; (void)max; }
CAMLexport value caml_check_urgent_gc(value v) { return v; }
CAMLexport void caml_minor_collection(void) {}
/* OCaml: heap size / 150 * custom_major_ratio (44); a 256 MB heap stands in for the JVM's */
CAMLexport mlsize_t caml_custom_get_max_major(void) { return ((mlsize_t)256 << 20) / 150 * 44; }
/* signals and finalisers are handled by the interpreter at its poll points, not from C */
CAMLexport int caml_check_pending_actions(void) { return 0; }

/* caml_record_signal: a C signal handler's way to make a signal pending for OCaml (eio installs
   such handlers). It runs in signal context, so it only sets a bit and writes to a pipe; the
   Java thread waiting in capi_wait_signals hands the signals to the runtime's delivery, which
   runs the OCaml handlers at the next poll point, as for signals the JVM catches. */
static uint64_t recorded_signals = 0;
static int signal_pipe[2] = {-1, -1};
CAMLexport void caml_record_signal(int signal_number) {
  if (signal_number < 1 || signal_number > 64) return;
  __atomic_fetch_or(&recorded_signals, (uint64_t)1 << (signal_number - 1), __ATOMIC_SEQ_CST);
  int fd = signal_pipe[1];
  if (fd >= 0) {
    int saved = errno;
    ssize_t written = write(fd, "!", 1);
    (void) written;
    errno = saved;
  }
}

/* Blocks until caml_record_signal has recorded signals; returns their mask (bit n-1: signal n),
   or 0 if the pipe failed. Called repeatedly by one Java daemon thread. */
EXPORT uint64_t capi_wait_signals(void) {
  if (signal_pipe[0] < 0) {
    int ends[2];
    if (pipe(ends) == -1) return 0;
    for (int i = 0; i < 2; i++) fcntl(ends[i], F_SETFD, FD_CLOEXEC);
    fcntl(ends[1], F_SETFL, fcntl(ends[1], F_GETFL) | O_NONBLOCK); /* a handler never blocks */
    signal_pipe[0] = ends[0];
    signal_pipe[1] = ends[1];
  }
  for (;;) {
    uint64_t mask = __atomic_exchange_n(&recorded_signals, 0, __ATOMIC_SEQ_CST);
    if (mask != 0) return mask;
    char buf[64];
    ssize_t n = read(signal_pipe[0], buf, sizeof buf);
    if (n == 0 || (n < 0 && errno != EINTR)) return 0;
  }
}

CAMLexport caml_stat_string caml_stat_strdup_noexc(const char *s) { return strdup(s); }

CAMLexport caml_stat_string caml_stat_strconcat(int n, ...) {
  va_list args;
  size_t len = 0;
  va_start(args, n);
  for (int i = 0; i < n; i++) len += strlen(va_arg(args, const char *));
  va_end(args);
  char *res = caml_stat_alloc(len + 1), *p = res;
  va_start(args, n);
  for (int i = 0; i < n; i++) {
    const char *s = va_arg(args, const char *);
    size_t l = strlen(s);
    memcpy(p, s, l);
    p += l;
  }
  va_end(args);
  *p = 0;
  return res;
}

/* memory.c: an address aligned so that address + modulo is page-aligned; *b is what to free */
CAMLexport void *caml_stat_alloc_aligned_noexc(asize_t sz, int modulo, caml_stat_block *b) {
  char *raw = caml_stat_alloc_noexc(sz + Page_size);
  if (raw == NULL) return NULL;
  *b = raw;
  raw += modulo;
  uintnat aligned = ((uintnat)raw / Page_size + 1) * Page_size;
  return (char *)(aligned - modulo);
}
CAMLexport void *caml_stat_alloc_aligned(asize_t sz, int modulo, caml_stat_block *b) {
  void *p = caml_stat_alloc_aligned_noexc(sz, modulo, b);
  if (p == NULL) caml_raise_out_of_memory();
  return p;
}

CAMLexport value caml_atomic_cas_field(value obj, value vfield, value oldval, value newval) {
  return Val_bool(__atomic_compare_exchange_n(&Field(obj, Long_val(vfield)), &oldval, newval, 0,
                                              __ATOMIC_SEQ_CST, __ATOMIC_SEQ_CST));
}

CAMLexport double caml_log1p(double x) { return log1p(x); }

/* ext tables (misc.c) */
#define MAX_EXT_TABLE_CAPACITY (INT_MAX / sizeof(void *))
CAMLexport void caml_ext_table_init(struct ext_table *tbl, int init_capa) {
  tbl->size = 0;
  tbl->capacity = init_capa;
  tbl->contents = caml_stat_alloc(sizeof(void *) * (asize_t)init_capa);
}
CAMLexport int caml_ext_table_add_noexc(struct ext_table *tbl, caml_stat_block data) {
  if (tbl->size >= tbl->capacity) {
    if ((size_t)tbl->capacity == MAX_EXT_TABLE_CAPACITY) return -1;
    int capa = (size_t)tbl->capacity <= MAX_EXT_TABLE_CAPACITY / 2 ? tbl->capacity * 2 : (int)MAX_EXT_TABLE_CAPACITY;
    if (capa == 0) capa = 8;
    void **contents = caml_stat_resize_noexc(tbl->contents, sizeof(void *) * (asize_t)capa);
    if (contents == NULL) return -1;
    tbl->capacity = capa;
    tbl->contents = contents;
  }
  int res = tbl->size;
  tbl->contents[res] = data;
  tbl->size++;
  return res;
}
CAMLexport int caml_ext_table_add(struct ext_table *tbl, caml_stat_block data) {
  int res = caml_ext_table_add_noexc(tbl, data);
  if (res == -1) caml_raise_out_of_memory();
  return res;
}
CAMLexport void caml_ext_table_remove(struct ext_table *tbl, caml_stat_block data) {
  for (int i = 0; i < tbl->size; i++) {
    if (tbl->contents[i] == data) {
      caml_stat_free(tbl->contents[i]);
      memmove(&tbl->contents[i], &tbl->contents[i + 1], (size_t)(tbl->size - i - 1) * sizeof(void *));
      tbl->size--;
    }
  }
}
CAMLexport void caml_ext_table_clear(struct ext_table *tbl, int free_entries) {
  if (free_entries) for (int i = 0; i < tbl->size; i++) caml_stat_free(tbl->contents[i]);
  tbl->size = 0;
}
CAMLexport void caml_ext_table_free(struct ext_table *tbl, int free_entries) {
  caml_ext_table_clear(tbl, free_entries);
  caml_stat_free(tbl->contents);
}

/* unix.c */
CAMLexport int caml_read_directory(char *dirname, struct ext_table *contents) {
  DIR *d = opendir(dirname);
  if (d == NULL) return -1;
  for (struct dirent *e; (e = readdir(d)) != NULL; ) {
    if (strcmp(e->d_name, ".") == 0 || strcmp(e->d_name, "..") == 0) continue;
    if (caml_ext_table_add_noexc(contents, caml_stat_strdup(e->d_name)) == -1) {
      closedir(d);
      errno = ENOMEM;
      return -1;
    }
  }
  closedir(d);
  return 0;
}

/* printexc.c */
struct stringbuf { char *ptr; char *end; char data[256]; };
static void add_char(struct stringbuf *buf, char c) { if (buf->ptr < buf->end) *(buf->ptr++) = c; }
static void add_string(struct stringbuf *buf, const char *s) {
  size_t len = strlen(s);
  if (buf->ptr + len > buf->end) len = (size_t)(buf->end - buf->ptr);
  if (len > 0) memmove(buf->ptr, s, len);
  buf->ptr += len;
}
/* caml_is_special_exception: exceptions whose argument tuple is printed as the arguments */
static int special_exception(value constr) {
  const char *n = String_val(Field(constr, 0));
  return strcmp(n, "Match_failure") == 0 || strcmp(n, "Assert_failure") == 0 ||
         strcmp(n, "Undefined_recursive_module") == 0;
}
CAMLexport char *caml_format_exception(value exn) {
  mlsize_t start, i;
  value bucket, v;
  struct stringbuf buf;
  char intbuf[64];
  buf.ptr = buf.data;
  buf.end = buf.data + sizeof(buf.data) - 1;
  if (Tag_val(exn) == 0) {
    add_string(&buf, String_val(Field(Field(exn, 0), 0)));
    if (Wosize_val(exn) == 2 && Is_block(Field(exn, 1)) && Tag_val(Field(exn, 1)) == 0 &&
        special_exception(Field(exn, 0))) {
      bucket = Field(exn, 1);
      start = 0;
    } else {
      bucket = exn;
      start = 1;
    }
    add_char(&buf, '(');
    for (i = start; i < Wosize_val(bucket); i++) {
      if (i > start) add_string(&buf, ", ");
      v = Field(bucket, i);
      if (Is_long(v)) {
        snprintf(intbuf, sizeof intbuf, "%" ARCH_INTNAT_PRINTF_FORMAT "d", Long_val(v));
        add_string(&buf, intbuf);
      } else if (Tag_val(v) == String_tag) {
        add_char(&buf, '"');
        add_string(&buf, String_val(v));
        add_char(&buf, '"');
      } else {
        add_char(&buf, '_');
      }
    }
    add_char(&buf, ')');
  } else {
    add_string(&buf, String_val(Field(exn, 0)));
  }
  *buf.ptr = 0;
  i = (mlsize_t)(buf.ptr - buf.data + 1);
  char *res = caml_stat_alloc_noexc(i);
  if (res == NULL) return NULL;
  memmove(res, buf.data, i);
  return res;
}

/* ephemerons: the marker for "no key/data", a static block no OCaml value can be */
static header_t ephe_none_block[2] = { 0, 0 };
CAMLexport value caml_ephe_none = (value)&ephe_none_block[1];
/* and the marker of a field being updated (weak.h's caml_ephe_get_key waits on it): never set */
static header_t ephe_locked_block[2] = { 0, 0 };
CAMLexport value caml_ephe_locked = (value)&ephe_locked_block[1];

/* Variables the public headers' macros read. No value a stub sees is in a minor heap (Is_young
   is false); the custom-block ratio is OCAMLRUNPARAM's default (M=44). */
CAMLexport uintnat caml_minor_heaps_start = 0;
CAMLexport uintnat caml_minor_heaps_end = 0;
CAMLexport atomic_uintnat caml_custom_major_ratio = 44;
CAMLexport atomic_uintnat caml_major_slice_epoch = 0;

/* Marshalling to and from C buffers, through Marshal's primitives */
CAMLexport void caml_output_value_to_malloc(value v, value flags, char **buf, intnat *len) {
  value args[2] = { v, flags };
  value bytes = call_primitive("caml_output_value_to_bytes", 2, args);
  mlsize_t n = caml_string_length(bytes);
  char *res = caml_stat_alloc(n ? n : 1);
  memcpy(res, String_val(bytes), n);
  *buf = res;
  *len = (intnat)n;
}

/* flags without Compression (constructor 3): extern.c does not compress into a caller's buffer */
static value without_compression(value flags) {
  if (!Is_block(flags)) return flags;
  value rest = without_compression(Field(flags, 1));
  if (Field(flags, 0) == Val_int(3)) return rest;
  return caml_alloc_2(0, Field(flags, 0), rest);
}

CAMLexport intnat caml_output_value_to_block(value v, value flags, char *data, intnat len) {
  value args[2] = { v, without_compression(flags) };
  value bytes = call_primitive("caml_output_value_to_bytes", 2, args);
  mlsize_t n = caml_string_length(bytes);
  if ((intnat)n > len) caml_failwith("Marshal.to_buffer: buffer overflow");
  memcpy(data, String_val(bytes), n);
  return (intnat)n;
}

CAMLexport value caml_input_value_from_block(const char *data, intnat len) {
  value args[2] = { caml_alloc_initialized_string((mlsize_t)len, data), Val_int(0) };
  return call_primitive("caml_input_value_from_bytes", 2, args);
}

/* The length of marshalled data from its header (intern.c), or -1. */
static intnat marshalled_length(const unsigned char *p) {
  uint32_t magic = (uint32_t)p[0] << 24 | (uint32_t)p[1] << 16 | (uint32_t)p[2] << 8 | p[3];
  if (magic == 0x8495A6BE) /* small: 20-byte header, data length at 4 */
    return 20 + (intnat)((uint32_t)p[4] << 24 | (uint32_t)p[5] << 16 | (uint32_t)p[6] << 8 | p[7]);
  if (magic == 0x8495A6BF) { /* big: 32-byte header, 64-bit data length at 8 */
    uint64_t n = 0;
    for (int i = 8; i < 16; i++) n = n << 8 | p[i];
    return 32 + (intnat)n;
  }
  if (magic == 0x8495A6BD) { /* compressed: header length in byte 4, then the data length (base 128) */
    intnat hlen = p[4] & 0x3F, n = 0;
    const unsigned char *q = p + 5;
    unsigned char c;
    do { c = *q++; n = (n << 7) | (c & 0x7F); } while (c & 0x80);
    return hlen + n;
  }
  return -1;
}

CAMLexport value caml_input_value_from_malloc(char *data, intnat ofs, uintnat size) {
  intnat len = marshalled_length((unsigned char *)data + ofs);
  if (len < 0 || (uintnat)len > size) {
    free(data);
    caml_failwith("input_value_from_malloc: bad object");
  }
  value args[2] = { caml_alloc_initialized_string((mlsize_t)len, data + ofs), Val_int(0) };
  free(data);
  return call_primitive("caml_input_value_from_bytes", 2, args);
}

CAMLexport void caml_record_backtraces(int flag) {
  value arg = Val_bool(flag);
  call_primitive("caml_record_backtrace", 1, &arg);
}

/* objects (obj.c): method lookup and object ids */
CAMLexport value caml_get_public_method(value obj, value tag) {
  value args[2] = { obj, tag };
  value m = call_primitive("caml_get_public_method", 2, args);
  return m == Val_int(0) ? (value)0 : m; /* the primitive's "not found" is the int 0; C expects NULL */
}

CAMLexport value caml_set_oo_id(value obj) {
  value unit = Val_unit;
  Field(obj, 1) = call_primitive("caml_fresh_oo_id", 1, &unit);
  return obj;
}

/* Calls f on every value registered with Callback.register (names from Java, NUL-separated). */
CAMLexport void caml_iterate_named_values(caml_named_action f) {
  value unit = Val_unit;
  value names = call_primitive("ocamlj_capi_named_value_names", 1, &unit);
  mlsize_t n = caml_string_length(names);
  char *copy = malloc(n + 1);
  if (copy == NULL) caml_raise_out_of_memory();
  memcpy(copy, String_val(names), n);
  copy[n] = 0;
  for (char *p = copy; p < copy + n; p += strlen(p) + 1) {
    const value *v = caml_named_value(p);
    if (v != NULL) f(v, p);
  }
  free(copy);
}

/* Runtime internals some libraries read (Jane Street's core: gc_stubs.c). The runtime answers
   those stubs itself (JaneStreetPrims); these only let the libraries load. */
CAMLexport atomic_uintnat caml_minor_collections_count = 0;
CAMLexport uintnat caml_major_cycles_completed = 0;

/* io.c: raise Sys_error for errno (Sys_blocked_io for EAGAIN) */
CAMLexport void caml_sys_io_error(value arg) {
  if (errno == EAGAIN || errno == EWOULDBLOCK) caml_raise_sys_blocked_io();
  caml_sys_error(arg);
}

/* Channels are Java objects (a handle in a custom block), not OCaml's struct channel, so C cannot
   lock or read one; the known users (Bigstring_unix's channel I/O) are replaced by the runtime. */
CAMLexport void caml_channel_lock(struct channel *chan) {
  (void)chan;
  caml_fatal_error("ocamlj: a C stub used OCaml's struct channel (caml_channel_lock), which ocamlj does not have");
}
CAMLexport void caml_channel_unlock(struct channel *chan) { (void)chan; }

/* ------------------------------------------------------------------ Unix support (unixsupport_unix.c, cstringv.c) */
#include <fcntl.h>

CAMLexport int caml_unix_cloexec_p(value cloexec) {
  if (Is_block(cloexec)) return Bool_val(Field(cloexec, 0));
  return caml_unix_cloexec_default;
}

CAMLexport void caml_unix_set_cloexec(int fd, char *cmdname, value cmdarg) {
  int flags = fcntl(fd, F_GETFD, 0);
  if (flags == -1 || fcntl(fd, F_SETFD, flags | FD_CLOEXEC) == -1) caml_uerror(cmdname, cmdarg);
}

CAMLexport void caml_unix_clear_cloexec(int fd, char *cmdname, value cmdarg) {
  int flags = fcntl(fd, F_GETFD, 0);
  if (flags == -1 || fcntl(fd, F_SETFD, flags & ~FD_CLOEXEC) == -1) caml_uerror(cmdname, cmdarg);
}

/* the constructors of Unix.error, in order (EUNKNOWNERR of int is the only non-constant one) */
static const int error_table[] = {
  E2BIG, EACCES, EAGAIN, EBADF, EBUSY, ECHILD, EDEADLK, EDOM,
  EEXIST, EFAULT, EFBIG, EINTR, EINVAL, EIO, EISDIR, EMFILE, EMLINK,
  ENAMETOOLONG, ENFILE, ENODEV, ENOENT, ENOEXEC, ENOLCK, ENOMEM, ENOSPC,
  ENOSYS, ENOTDIR, ENOTEMPTY, ENOTTY, ENXIO, EPERM, EPIPE, ERANGE,
  EROFS, ESPIPE, ESRCH, EXDEV, EWOULDBLOCK, EINPROGRESS, EALREADY,
  ENOTSOCK, EDESTADDRREQ, EMSGSIZE, EPROTOTYPE, ENOPROTOOPT,
  EPROTONOSUPPORT, ESOCKTNOSUPPORT, EOPNOTSUPP, EPFNOSUPPORT,
  EAFNOSUPPORT, EADDRINUSE, EADDRNOTAVAIL, ENETDOWN, ENETUNREACH,
  ENETRESET, ECONNABORTED, ECONNRESET, ENOBUFS, EISCONN, ENOTCONN,
  ESHUTDOWN, ETOOMANYREFS, ETIMEDOUT, ECONNREFUSED, EHOSTDOWN,
  EHOSTUNREACH, ELOOP, EOVERFLOW
};

CAMLexport value caml_unix_error_of_code(int errcode) {
#if defined(ENOTSUP) && (EOPNOTSUPP != ENOTSUP)
  if (errcode == ENOTSUP) errcode = EOPNOTSUPP;
#endif
  for (size_t i = 0; i < sizeof error_table / sizeof error_table[0]; i++) {
    if (error_table[i] == errcode) return Val_int(i);
  }
  value err = caml_alloc(1, 0);
  Field(err, 0) = Val_int(errcode);
  return err;
}

CAMLexport int caml_unix_code_of_unix_error(value error) {
  if (Is_block(error)) return Int_val(Field(error, 0));
  return error_table[Int_val(error)];
}

CAMLexport char **caml_unix_cstringvect(value arg, char *cmdname) {
  mlsize_t size = Wosize_val(arg);
  for (mlsize_t i = 0; i < size; i++) {
    if (!caml_string_is_c_safe(Field(arg, i))) caml_unix_error(EINVAL, cmdname, Field(arg, i));
  }
  char **res = caml_stat_alloc((size + 1) * sizeof(char *));
  for (mlsize_t i = 0; i < size; i++) res[i] = caml_stat_strdup(String_val(Field(arg, i)));
  res[size] = NULL;
  return res;
}

CAMLexport void caml_unix_cstringvect_free(char **v) {
  for (int i = 0; v[i] != NULL; i++) caml_stat_free(v[i]);
  caml_stat_free(v);
}

/* sockopt_unix.c: what Unix.getsockopt/setsockopt do for one option (used by core_unix, linux_ext) */
#include <sys/time.h>
enum capi_option_type { TYPE_BOOL = 0, TYPE_INT = 1, TYPE_LINGER = 2, TYPE_TIMEVAL = 3, TYPE_UNIX_ERROR = 4 };
union capi_option_value { int i; struct linger lg; struct timeval tv; };

CAMLexport value caml_unix_getsockopt_aux(char *name, int ty, int level, int option, value socket) {
  union capi_option_value optval;
  socklen_t optsize;
  value res;
  switch (ty) {
  case TYPE_BOOL: case TYPE_INT: case TYPE_UNIX_ERROR: optsize = sizeof(optval.i); break;
  case TYPE_LINGER: optsize = sizeof(optval.lg); break;
  case TYPE_TIMEVAL: optsize = sizeof(optval.tv); break;
  default: caml_unix_error(EINVAL, name, Val_int(0));
  }
  if (getsockopt(Int_val(socket), level, option, (void *)&optval, &optsize) == -1) caml_uerror(name, Val_int(0));
  switch (ty) {
  case TYPE_BOOL: res = Val_bool(optval.i); break;
  case TYPE_INT: res = Val_int(optval.i); break;
  case TYPE_LINGER: res = optval.lg.l_onoff == 0 ? Val_none : caml_alloc_some(Val_int(optval.lg.l_linger)); break;
  case TYPE_TIMEVAL: res = caml_copy_double((double)optval.tv.tv_sec + (double)optval.tv.tv_usec / 1e6); break;
  case TYPE_UNIX_ERROR: res = optval.i == 0 ? Val_none : caml_alloc_some(caml_unix_error_of_code(optval.i)); break;
  default: caml_unix_error(EINVAL, name, Val_int(0));
  }
  return res;
}

CAMLexport value caml_unix_setsockopt_aux(char *name, int ty, int level, int option, value socket, value val) {
  union capi_option_value optval;
  socklen_t optsize;
  double f;
  switch (ty) {
  case TYPE_BOOL: case TYPE_INT: optsize = sizeof(optval.i); optval.i = Int_val(val); break;
  case TYPE_LINGER:
    optsize = sizeof(optval.lg);
    optval.lg.l_onoff = Is_some(val);
    if (optval.lg.l_onoff) optval.lg.l_linger = Int_val(Some_val(val));
    break;
  case TYPE_TIMEVAL:
    f = Double_val(val);
    optsize = sizeof(optval.tv);
    optval.tv.tv_sec = (int)f;
    optval.tv.tv_usec = (int)(1e6 * (f - optval.tv.tv_sec));
    break;
  default: caml_unix_error(EINVAL, name, Val_int(0));
  }
  if (setsockopt(Int_val(socket), level, option, (void *)&optval, optsize) == -1) caml_uerror(name, Val_int(0));
  return Val_unit;
}
