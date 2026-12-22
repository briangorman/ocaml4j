package org.renaissance.ocaml4j;

import java.util.Collection;
import java.util.List;

import org.renaissance.License;

import static org.renaissance.Benchmark.*;

/** Renaissance's par-mnemonics in Clojure (persistent collections). */
@Name("par-mnemonics-clojure")
@Group("ocaml4j")
@Summary("Solves the phone mnemonics problem (parallel Clojure).")
@Licenses(License.MIT)
@Repetitions(16)
@Parameter(name = "coder_input", defaultValue = "72252762577225276257528249849874238824")
@Parameter(name = "expected_hash", defaultValue = "72b6f7d83bc807c0")
@Configuration(name = "test", settings = {"coder_input = 7225276257722527", "expected_hash = b789f159108bb450"})
@Configuration(name = "jmh")
public final class ParMnemonicsClojure extends MnemonicsBase {
  private clojure.lang.IFn fn;

  @Override
  void setUp() {
    clojure.lang.IFn require = clojure.java.api.Clojure.var("clojure.core", "require");
    require.invoke(clojure.java.api.Clojure.read("ocaml4j.mnemonics"));
    fn = clojure.java.api.Clojure.var("ocaml4j.mnemonics", "parallel-translate");
  }

  @Override
  Object translate(List<String> words, String number) {
    return fn.invoke(clojure.lang.PersistentVector.create(words), number);
  }

  @Override
  @SuppressWarnings("unchecked")
  Collection<String> phrases(Object result) {
    return (Collection<String>) result;
  }
}
