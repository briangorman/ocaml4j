package org.renaissance.ocaml4j;

import java.util.Collection;
import java.util.List;

import org.renaissance.License;

import static org.renaissance.Benchmark.*;

/** Renaissance's par-mnemonics in Scala 3 (immutable collections). */
@Name("par-mnemonics-scala")
@Group("ocaml4j")
@Summary("Solves the phone mnemonics problem (parallel Scala).")
@Licenses(License.MIT)
@Repetitions(16)
@Parameter(name = "coder_input", defaultValue = "72252762577225276257528249849874238824")
@Parameter(name = "expected_hash", defaultValue = "72b6f7d83bc807c0")
@Configuration(name = "test", settings = {"coder_input = 7225276257722527", "expected_hash = b789f159108bb450"})
@Configuration(name = "jmh")
public final class ParMnemonicsScala extends MnemonicsBase {
  @Override
  Object translate(List<String> words, String number) {
    return ScalaMnemonics.parallelTranslate(scala.jdk.javaapi.CollectionConverters.asScala(words).toSeq(), number);
  }

  @Override
  @SuppressWarnings("unchecked")
  Collection<String> phrases(Object result) {
    return scala.jdk.javaapi.CollectionConverters.asJava((scala.collection.immutable.Set<String>) result);
  }
}
