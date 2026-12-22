package org.ocaml4j.runtime;

/** A tail resumption, executed by the same trampoline as closure tail calls. */
record FiberResume(Object stack, Object function, Object argument) {}
