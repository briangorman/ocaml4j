package org.ocaml4j.core;

/** A pointer into the bytecode, stored in the first field of each closure. */
public record CodePointer(int pc) {
}
