package org.renaissance.ocaml4j;

import java.util.Collection;
import java.util.List;

import org.renaissance.License;

import static org.renaissance.Benchmark.*;

/** Renaissance's par-mnemonics in OCaml compiled to JVM bytecode by ocaml4j's ocamljc (Stdlib Set and Map). */
@Name("par-mnemonics-ocaml")
@Group("ocaml4j")
@Summary("Solves the phone mnemonics problem (parallel OCaml).")
@Licenses(License.MIT)
@Repetitions(16)
@Parameter(name = "coder_input", defaultValue = "72252762577225276257528249849874238824")
@Parameter(name = "expected_hash", defaultValue = "72b6f7d83bc807c0")
@Configuration(name = "test", settings = {"coder_input = 7225276257722527", "expected_hash = b789f159108bb450"})
@Configuration(name = "jmh")
public final class ParMnemonicsOCaml extends MnemonicsBase {
  @Override
  void setUp() {
    // initialises the OCaml runtime and the library's modules
    OCamlWorkloads.phrasesList(OCamlWorkloads.mnemonics(List.of("a"), "2"));
  }

  @Override
  Object translate(List<String> words, String number) {
    return OCamlWorkloads.parMnemonics(words, number);
  }

  @Override
  Collection<String> phrases(Object result) {
    return OCamlWorkloads.phrasesList((OCamlWorkloads.Phrases) result);
  }
}
