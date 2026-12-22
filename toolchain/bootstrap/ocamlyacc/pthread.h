/* A single-threaded pthread.h for wasm32-wasi (wasi-libc built without threads), enough for
   OCaml's internal headers (caml/platform.h) that ocamlyacc includes. */
#ifndef OCAMLJ_WASM_PTHREAD_H
#define OCAMLJ_WASM_PTHREAD_H
#include <time.h>
#include <sys/types.h> /* wasi-libc declares the pthread types */
typedef int pthread_once_t;
typedef unsigned pthread_key_t;
#define PTHREAD_MUTEX_INITIALIZER {{{0}}}
#define PTHREAD_COND_INITIALIZER {{{0}}}
#define PTHREAD_ONCE_INIT 0
#define PTHREAD_MUTEX_ERRORCHECK 2
static inline int pthread_mutex_init(pthread_mutex_t *m, const pthread_mutexattr_t *a) { (void)a; (void)m; return 0; }
static inline int pthread_mutex_destroy(pthread_mutex_t *m) { (void)m; return 0; }
static inline int pthread_mutex_lock(pthread_mutex_t *m) { (void)m; return 0; }
static inline int pthread_mutex_trylock(pthread_mutex_t *m) { (void)m; return 0; }
static inline int pthread_mutex_unlock(pthread_mutex_t *m) { (void)m; return 0; }
static inline int pthread_mutexattr_init(pthread_mutexattr_t *a) { (void)a; return 0; }
static inline int pthread_mutexattr_settype(pthread_mutexattr_t *a, int t) { (void)a; (void)t; return 0; }
static inline int pthread_mutexattr_destroy(pthread_mutexattr_t *a) { (void)a; return 0; }
static inline int pthread_cond_init(pthread_cond_t *c, const pthread_condattr_t *a) { (void)a; (void)c; return 0; }
static inline int pthread_cond_destroy(pthread_cond_t *c) { (void)c; return 0; }
static inline int pthread_cond_signal(pthread_cond_t *c) { (void)c; return 0; }
static inline int pthread_cond_broadcast(pthread_cond_t *c) { (void)c; return 0; }
static inline int pthread_cond_wait(pthread_cond_t *c, pthread_mutex_t *m) { (void)c; (void)m; return 0; }
static inline pthread_t pthread_self(void) { return (pthread_t)1; }
static inline int pthread_equal(pthread_t a, pthread_t b) { return a == b; }
static inline int pthread_once(pthread_once_t *o, void (*f)(void)) { if (!*o) { *o = 1; f(); } return 0; }
/* OCaml 5.5's caml/platform.h wraps thread creation (caml_plat_thread_*): an instance has no other
   threads, so creating one fails as when a system is out of threads, and there is none to join */
#include <errno.h>
#include <stdlib.h>
static inline int pthread_create(pthread_t *t, const pthread_attr_t *a, void *(*f)(void *), void *arg) {
  (void)t; (void)a; (void)f; (void)arg; return EAGAIN;
}
static inline int pthread_detach(pthread_t t) { (void)t; return ESRCH; }
static inline int pthread_join(pthread_t t, void **r) { (void)t; (void)r; return ESRCH; }
static inline void pthread_exit(void *r) { (void)r; abort(); } /* only the main thread exists */
static inline int pthread_cancel(pthread_t t) { (void)t; return ESRCH; }
#endif
