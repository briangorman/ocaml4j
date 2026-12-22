#include <string.h>
#include <stdio.h>
#include <caml/mlvalues.h>
#include <caml/alloc.h>
#include <caml/memory.h>
#include <caml/fail.h>
#include <caml/callback.h>
#include <caml/custom.h>

value t_upper(value s) {
  CAMLparam1(s);
  CAMLlocal1(r);
  mlsize_t n = caml_string_length(s);
  r = caml_alloc_string(n);
  for (mlsize_t i = 0; i < n; i++) { char c = Byte(s, i); Bytes_val(r)[i] = (c >= 'a' && c <= 'z') ? c - 32 : c; }
  CAMLreturn(r);
}
value t_fail(value msg) { CAMLparam1(msg); CAMLlocal1(x); x = caml_copy_string("tmp"); caml_failwith(String_val(msg)); CAMLreturn(Val_unit); }
value t_raise_nf(value u) { caml_raise_not_found(); }
value t_apply_twice(value f, value x) {
  CAMLparam2(f, x);
  CAMLlocal1(y);
  y = caml_callback(f, x);
  CAMLreturn(caml_callback(f, y));
}
value t_pair(value a, value b) {
  CAMLparam2(a, b);
  CAMLlocal1(r);
  r = caml_alloc_tuple(2);
  Store_field(r, 0, b); Store_field(r, 1, a);
  CAMLreturn(r);
}
value t_int64_add(value a, value b) { return caml_copy_int64(Int64_val(a) + Int64_val(b)); }
value t_float_mul(value a, value b) { return caml_copy_double(Double_val(a) * Double_val(b)); }
static int finalized = 0;
static void cnt_finalize(value v) { finalized++; }
static int cnt_compare(value a, value b) { int x = *(int *)Data_custom_val(a), y = *(int *)Data_custom_val(b); return (x > y) - (x < y); }
static intnat cnt_hash(value v) { return *(int *)Data_custom_val(v); }
static struct custom_operations cnt_ops = { "t.counter", cnt_finalize, cnt_compare, cnt_hash,
  custom_serialize_default, custom_deserialize_default, custom_compare_ext_default, custom_fixed_length_default };
value t_counter(value n) { value v = caml_alloc_custom(&cnt_ops, sizeof(int), 0, 1); *(int *)Data_custom_val(v) = Int_val(n); return v; }
value t_counter_get(value v) { return Val_int(*(int *)Data_custom_val(v)); }
value t_finalized(value u) { return Val_int(finalized); }
value t_named(value u) {
  const value *f = caml_named_value("t.callback");
  if (f == NULL) caml_failwith("no callback");
  return caml_callback(*f, Val_int(20));
}
value t_sum6(value a, value b, value c, value d, value e, value f) { return Val_long(Long_val(a)+Long_val(b)+Long_val(c)+Long_val(d)+Long_val(e)+Long_val(f)); }
value t_sum6_bc(value *argv, int argc) { return t_sum6(argv[0], argv[1], argv[2], argv[3], argv[4], argv[5]); }
value t_exn_cb(value f) { CAMLparam1(f); CAMLlocal1(r); r = caml_callback_exn(f, Val_unit); CAMLreturn(Val_bool(Is_exception_result(r))); }
/* more of the C API: argument mutation, float arrays, int32/nativeint, exceptions with arguments */
value t_fill(value b, value c) { memset(Bytes_val(b), Int_val(c), caml_string_length(b)); return Val_unit; }
value t_swap(value r) { value t = Field(r, 0); Store_field(r, 0, Field(r, 1)); Store_field(r, 1, t); return Val_unit; }
value t_fsum(value a) { double s = 0; for (mlsize_t i = 0; i < Wosize_val(a) / Double_wosize; i++) s += Double_flat_field(a, i); return caml_copy_double(s); }
value t_int32_neg(value a) { return caml_copy_int32(-Int32_val(a)); }
value t_nativeint_twice(value a) { return caml_copy_nativeint(2 * Nativeint_val(a)); }
value t_raise_arg(value s) {
  const value *e = caml_named_value("t.exn");
  if (e == NULL) caml_failwith("no exception");
  caml_raise_with_arg(*e, s);
}
value t_list_len(value l) { intnat n = 0; while (Is_block(l)) { n++; l = Field(l, 1); } return Val_long(n); }
value t_make_list(value n) {
  CAMLparam1(n);
  CAMLlocal2(l, cell);
  l = Val_emptylist;
  for (intnat i = Long_val(n); i > 0; i--) { cell = caml_alloc(2, 0); Store_field(cell, 0, Val_long(i)); Store_field(cell, 1, l); l = cell; }
  CAMLreturn(l);
}

/* ------------------------------------------------------------------ more of the public C API */
#include <stdlib.h>
#include <math.h>
#include <caml/printexc.h>
#include <caml/backtrace.h>
#include <caml/intext.h>
#include <caml/hash.h>
#include <caml/weak.h>
#include <caml/signals.h>

value t_alloc_many(value u) {
  CAMLparam1(u);
  CAMLlocal2(inner, r);
  inner = caml_alloc_4(0, Val_int(10), Val_int(20), Val_int(30), Val_int(40));
  r = caml_alloc_9(0, Val_int(1), Val_int(2), Val_int(3), Val_int(4), Val_int(5), Val_int(6), Val_int(7),
                   Val_int(8), inner);
  CAMLreturn(r);
}
value t_sprintf(value n, value s) { return caml_alloc_sprintf("%s=%ld (%s)", String_val(s), (long)Long_val(n), "sprintf"); }
value t_array_length(value a) { return Val_long(caml_array_length(a)); }
value t_format_exn(value e) {
  CAMLparam1(e);
  CAMLlocal1(r);
  char *s = caml_format_exception(e);
  r = caml_copy_string(s);
  caml_stat_free(s);
  CAMLreturn(r);
}
value t_marshal(value v) {
  CAMLparam1(v);
  CAMLlocal3(a, b, r);
  char *buf; intnat len;
  caml_output_value_to_malloc(v, Val_emptylist, &buf, &len);
  a = caml_input_value_from_malloc(buf, 0, len); /* frees buf */
  char block[4096];
  intnat n = caml_output_value_to_block(v, Val_emptylist, block, sizeof block);
  b = caml_input_value_from_block(block, n);
  r = caml_alloc_3(0, a, b, Val_bool(n == len));
  CAMLreturn(r);
}
value t_marshal_overflow(value v) {
  char block[8];
  caml_output_value_to_block(v, Val_emptylist, block, sizeof block);
  return Val_unit;
}
value t_call_method(value obj, value name) {
  CAMLparam2(obj, name);
  CAMLlocal1(m);
  m = caml_get_public_method(obj, caml_hash_variant(String_val(name)));
  if (m == (value)0) CAMLreturn(Val_int(-1));
  CAMLreturn(caml_callback(m, obj));
}
value t_new_oo_id(value obj) {
  value before = Field(obj, 1);
  caml_set_oo_id(obj);
  return Val_bool(Field(obj, 1) != before && Is_long(Field(obj, 1)));
}
value t_record_backtraces(value b) { caml_record_backtraces(Bool_val(b)); return Val_unit; }
static int named_count;
static void count_named(const value *v, char *name) { (void)v; if (strncmp(name, "t.", 2) == 0) named_count++; }
value t_named_count(value u) { named_count = 0; caml_iterate_named_values(count_named); return Val_int(named_count); }
static void fin(value v) { (void)v; }
value t_alloc_final(value u) { return caml_alloc_final(2, fin, 0, 1); }
value t_misc(value u) {
  CAMLparam1(u);
  CAMLlocal1(blk);
  char out[256];
  char *cat = caml_stat_strconcat(3, "con", "cat", "ed");
  char *dup = caml_stat_strdup_noexc("dup");
  blk = caml_alloc_tuple(1);
  Store_field(blk, 0, Val_int(1));
  int cas1 = caml_atomic_cas_field(blk, 0, Val_int(1), Val_int(2));
  int cas2 = caml_atomic_cas_field(blk, 0, Val_int(1), Val_int(3));
  struct ext_table t;
  caml_ext_table_init(&t, 1);
  void *keep = caml_stat_strdup("x");
  caml_ext_table_add(&t, keep);
  caml_ext_table_add(&t, caml_stat_strdup("y"));
  caml_ext_table_add(&t, caml_stat_strdup("z"));
  caml_ext_table_remove(&t, keep);
  int tsize = t.size;
  caml_ext_table_free(&t, 1);
  caml_adjust_gc_speed(10, 100);
  caml_adjust_minor_gc_speed(10, 100);
  caml_alloc_dependent_memory(1000);
  caml_free_dependent_memory(1000);
  snprintf(out, sizeof out, "%s %s cas=%d%d field=%ld ext=%d log1p=%g urgent=%d pending=%d max_major>0=%d none=%d",
           cat, dup, cas1, cas2, (long)Long_val(Field(blk, 0)), tsize, caml_log1p(0.0),
           caml_check_urgent_gc(blk) == blk, caml_check_pending_actions(), caml_custom_get_max_major() > 0,
           caml_ephe_none != Val_unit);
  caml_stat_free(cat);
  free(dup);
  CAMLreturn(caml_copy_string(out));
}

/* OCaml 5.3+'s result API (callback.h, fail.h) and 5.5's public caml_stat_calloc/memdup */
value t_results(value ok, value bad) {
  CAMLparam2(ok, bad);
  CAMLlocal2(res, tmp);
  caml_result a = caml_callback_res(ok, Val_unit);
  caml_result b = caml_callback_res(bad, Val_unit);
  asize_t n = 0;
  char *d = caml_stat_memdup("a\0bc", 4, &n);
  int *z = caml_stat_calloc(4, sizeof(int));
  /* memdup copies exactly n bytes (no terminator to check); calloc zeroes */
  int check = (int)n * 1000 + (d[1] == 0) * 100 + (d[3] == 'c') * 10 + z[0] + z[3];
  caml_stat_free(d);
  caml_stat_free(z);
  res = caml_alloc_tuple(7);
  Store_field(res, 0, Val_bool(caml_result_is_exception(a)));
  Store_field(res, 1, Val_bool(caml_result_is_exception(b)));
  tmp = caml_exception_failure("boom");
  Store_field(res, 2, tmp);
  tmp = caml_exception_invalid_argument("arg");
  Store_field(res, 3, tmp);
  tmp = caml_exception_not_found();
  Store_field(res, 4, tmp);
  tmp = caml_copy_string("sys");
  tmp = caml_exception_sys_error(tmp);
  Store_field(res, 5, tmp);
  Store_field(res, 6, Val_int(check));
  CAMLreturn(res);
}

value t_raise_res(value u) {
  (void)u;
  return caml_get_value_or_raise(Result_exception(caml_exception_failure("via result")));
}
