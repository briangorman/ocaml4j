package org.ocaml4j.runtime;

import org.ocaml4j.core.Block;

/** Forwards an effect after dropping the frame of the handler that declined it. */
record FiberReperform(Object effect, Block continuation, Object[] extras) {}
