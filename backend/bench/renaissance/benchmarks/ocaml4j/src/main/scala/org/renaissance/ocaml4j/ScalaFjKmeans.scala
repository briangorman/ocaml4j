/*
 * The fj-kmeans workload in Scala: a port of Renaissance v0.16.2's JavaKMeans (benchmarks/
 * jdk-concurrent, Apache License 2.0, see LICENSE.APACHE2 in backend/bench/renaissance) with
 * immutable Vectors, on the same fork/join framework: a RecursiveTask splits a range in halves
 * until it is below the threshold. Groups are a Vector indexed by centroid, merged left then
 * right; empty groups are dropped, as a centroid with no elements is no key of the original's map.
 */
package org.renaissance.ocaml4j

import java.util.concurrent.ForkJoinPool
import java.util.concurrent.RecursiveTask

object ScalaFjKmeans {
  type Element = Array[Double]

  private final class Ranged[V](lo: Int, hi: Int, threshold: Int, leaf: (Int, Int) => V, combine: (V, V) => V)
      extends RecursiveTask[V] {
    override def compute(): V =
      if (hi - lo < threshold) leaf(lo, hi)
      else {
        val mid = lo + (hi - lo) / 2
        val l = new Ranged(lo, mid, threshold, leaf, combine).fork()
        val r = new Ranged(mid, hi, threshold, leaf, combine).fork()
        combine(l.join(), r.join())
      }
  }

  private def ranged[V](lo: Int, hi: Int, threshold: Int)(leaf: (Int, Int) => V)(combine: (V, V) => V): V =
    new Ranged(lo, hi, threshold, leaf, combine).invoke()

  /** JavaKMeans.forkThreshold */
  def forkThreshold(dimension: Int): Int = {
    val doubleSize = 8 + 8
    val pointerSize = 8
    val arraySize = 8 + 4 + dimension * pointerSize
    val elementSize = arraySize + dimension * doubleSize
    (256 / 2) * 1024 / (elementSize + pointerSize)
  }

  private def distance(x: Element, y: Element): Double = {
    var r = 0.0
    var i = 0
    while (i < x.length) {
      val d = x(i) - y(i)
      r += d * d
      i += 1
    }
    r
  }

  private def nearest(centroids: Vector[Element], e: Element): Int = {
    var best = 0
    var min = Double.MaxValue
    for (i <- centroids.indices) {
      val d = distance(e, centroids(i))
      if (d < min) {
        best = i
        min = d
      }
    }
    best
  }

  private def assign(data: Vector[Element], centroids: Vector[Element], threshold: Int): Vector[Vector[Element]] =
    ranged(0, data.length, threshold) { (lo, hi) =>
      val groups = Vector.fill(centroids.length)(Vector.newBuilder[Element])
      for (i <- lo until hi) groups(nearest(centroids, data(i))) += data(i)
      groups.map(_.result())
    } { (l, r) => l.lazyZip(r).map(_ ++ _) }

  private def vectorSum(elements: Vector[Element], threshold: Int, dimension: Int): Array[Double] =
    ranged(0, elements.length, threshold) { (lo, hi) =>
      val acc = new Array[Double](dimension)
      for (j <- lo until hi; i <- 0 until dimension) acc(i) += elements(j)(i)
      acc
    } { (x, y) => Array.tabulate(dimension)(i => x(i) + y(i)) }

  private def update(groups: Vector[Vector[Element]], threshold: Int, dimension: Int): Vector[Element] =
    ranged(0, groups.length, 2) { (lo, hi) =>
      (lo until hi).toVector.map { k =>
        val g = groups(k)
        vectorSum(g, threshold, dimension).map(_ / g.length)
      }
    }(_ ++ _)

  def kmeans(pool: ForkJoinPool, data: Vector[Element], sample: Array[Int], iterations: Int, dimension: Int)
      : Vector[Element] = {
    val threshold = forkThreshold(dimension)
    // submitted to the pool, so that the forked tasks run on its workers (as the original)
    val task = new java.util.concurrent.Callable[Vector[Element]] {
      override def call(): Vector[Element] = {
        var centroids = sample.toVector.map(data(_))
        for (_ <- 0 until iterations) {
          val groups = assign(data, centroids, threshold).filter(_.nonEmpty)
          centroids = update(groups, threshold, dimension)
        }
        centroids
      }
    }
    pool.submit(task).get()
  }

  def data(flat: Array[Double], dimension: Int): Vector[Element] =
    Vector.tabulate(flat.length / dimension)(i => flat.slice(i * dimension, (i + 1) * dimension))

  def centroids(result: Vector[Element]): java.util.List[Array[Double]] =
    scala.jdk.javaapi.CollectionConverters.asJava(result)
}
