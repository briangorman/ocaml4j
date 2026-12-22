/*
 * The mnemonics workloads in Scala: a port of Renaissance v0.16.2's MnemonicsCoderWithStream
 * (benchmarks/jdk-streams; Copyright 2019, Charles University in Prague, Johannes Kepler
 * University Linz, Università della Svizzera italiana, Universidad Privada Boliviana; MIT
 * License, see LICENSE.MIT in backend/bench/renaissance) with Scala's immutable collections.
 * As the original, the map from digit strings to words is rebuilt on every call of encode.
 */
package org.renaissance.ocaml4j

import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.Duration

object ScalaMnemonics {
  private val mnemonics: Map[Char, String] =
    Map('2' -> "ABC", '3' -> "DEF", '4' -> "GHI", '5' -> "JKL", '6' -> "MNO", '7' -> "PQRS", '8' -> "TUV", '9' -> "WXYZ")

  /** 'A' ... 'Z' to '2' ... '9' */
  private val charCode: Map[Char, Char] =
    for ((digit, letters) <- mnemonics; letter <- letters) yield letter -> digit

  /** "Java" -> "5282" */
  private def wordCode(word: String): String = word.map(c => charCode(c.toUpper))

  /** Digit strings to the words that represent them. */
  private def wordsForNum(words: Seq[String]): Map[String, Seq[String]] = words.groupBy(wordCode)

  private def phrases(words: Seq[String], number: String, current: Set[String], x: String): Set[String] = {
    val intermediate = encode(words, number.substring(0, number.length - x.length), current.map(y => x + y))
    if (x.length == number.length) Set(x) else intermediate.map(y => y + " " + x)
  }

  def encode(words: Seq[String], number: String, current: Set[String]): Set[String] =
    wordsForNum(words).iterator
      .filter((code, _) => number.endsWith(code))
      .flatMap((_, ws) => ws)
      .flatMap(x => phrases(words, number, current, x))
      .toSet

  def translate(words: Seq[String], number: String): Set[String] = encode(words, number, Set.empty)

  /** par-mnemonics: the words ending the number are encoded in parallel (global fork/join pool). */
  def parallelTranslate(words: Seq[String], number: String): Set[String] = {
    given ExecutionContext = ExecutionContext.global
    val candidates = wordsForNum(words).toSeq.filter((code, _) => number.endsWith(code)).flatMap((_, ws) => ws)
    val parts = Future.traverse(candidates)(x => Future(phrases(words, number, Set.empty, x)))
    Await.result(parts, Duration.Inf).foldLeft(Set.empty[String])(_ ++ _)
  }
}
