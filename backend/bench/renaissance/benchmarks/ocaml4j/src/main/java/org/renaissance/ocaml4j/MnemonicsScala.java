package org.renaissance.ocaml4j;

import java.util.Collection;
import java.util.List;

import org.renaissance.License;

import static org.renaissance.Benchmark.*;

/** Renaissance's mnemonics in Scala 3 (immutable collections). */
@Name("mnemonics-scala")
@Group("ocaml4j")
@Summary("Solves the phone mnemonics problem (Scala).")
@Licenses(License.MIT)
@Repetitions(16)
@Parameter(name = "coder_input", defaultValue = "72252762577225276257528249849874238824")
@Parameter(name = "expected_hash", defaultValue = "72b6f7d83bc807c0")
@Configuration(name = "test", settings = {"coder_input = 7225276257722527", "expected_hash = b789f159108bb450"})
@Configuration(name = "jmh")
public final class MnemonicsScala extends MnemonicsBase {
  @Override
  Object translate(List<String> words, String number) {
    return ScalaMnemonics.translate(scala.jdk.javaapi.CollectionConverters.asScala(words).toSeq(), number);
  }

  @Override
  @SuppressWarnings("unchecked")
  Collection<String> phrases(Object result) {
    return scala.jdk.javaapi.CollectionConverters.asJava((scala.collection.immutable.Set<String>) result);
  }
}
