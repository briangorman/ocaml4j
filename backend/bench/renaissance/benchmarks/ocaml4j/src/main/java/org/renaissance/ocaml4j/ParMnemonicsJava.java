package org.renaissance.ocaml4j;

import java.util.Collection;
import java.util.List;

import org.renaissance.License;

import static org.renaissance.Benchmark.*;

/** Renaissance's par-mnemonics in Java (the original benchmark's MnemonicsCoderWithStream, JDK streams). */
@Name("par-mnemonics-java")
@Group("ocaml4j")
@Summary("Solves the phone mnemonics problem (parallel Java).")
@Licenses(License.MIT)
@Repetitions(16)
@Parameter(name = "coder_input", defaultValue = "72252762577225276257528249849874238824")
@Parameter(name = "expected_hash", defaultValue = "72b6f7d83bc807c0")
@Configuration(name = "test", settings = {"coder_input = 7225276257722527", "expected_hash = b789f159108bb450"})
@Configuration(name = "jmh")
public final class ParMnemonicsJava extends MnemonicsBase {
  @Override
  Object translate(List<String> words, String number) {
    return new MnemonicsCoderWithStream(words).parallelTranslate(number);
  }

  @Override
  @SuppressWarnings("unchecked")
  Collection<String> phrases(Object result) {
    return (Collection<String>) result;
  }
}
