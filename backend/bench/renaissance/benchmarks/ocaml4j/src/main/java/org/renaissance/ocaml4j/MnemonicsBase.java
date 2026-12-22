package org.renaissance.ocaml4j;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.renaissance.Benchmark;
import org.renaissance.BenchmarkContext;
import org.renaissance.BenchmarkResult;
import org.renaissance.BenchmarkResult.Validators;

/**
 * The mnemonics and par-mnemonics workloads of Renaissance (benchmarks/jdk-streams, MIT License):
 * every phrase of dictionary words a phone number spells. Each language's benchmark class adds
 * Renaissance's annotations (the same parameters and expected hashes as the originals) and calls
 * its implementation; the result is converted to Java strings only for validation, after the
 * measured operation.
 */
abstract class MnemonicsBase implements Benchmark {
  /** The dictionary of the original benchmarks. */
  static final List<String> WORDS = Arrays.asList(
      "Scala", "rocks", "Pack", "brocks", "GWT", "implicit", "nice", "ScalaGWT", "cat", "EFPL",
      "Lausanne", "sCala", "ROcks", "pAck", "Java", "Apple", "Google", "Rochester", "Utah", "Rice",
      "wyr", "lxm", "q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "a", "s", "d", "f");

  private String number;
  private String expectedHash;

  @Override
  public void setUpBeforeAll(BenchmarkContext c) {
    number = c.parameter("coder_input").value();
    expectedHash = c.parameter("expected_hash").value();
    setUp();
  }

  /** Loads the implementation (Clojure: requires its namespace). */
  void setUp() {}

  /** The phrases of {@code number}, in the language's own representation. */
  abstract Object translate(List<String> words, String number);

  /** The phrases, for validation. */
  abstract Collection<String> phrases(Object result);

  @Override
  public BenchmarkResult run(BenchmarkContext c) {
    Object result = translate(WORDS, number);
    return () -> {
      Set<String> set = new HashSet<>(phrases(result));
      Validators.hashing(expectedHash, set).validate();
    };
  }
}
