/*
 * The scala-kmeans workload in Scala: KmeansUtilities from Renaissance v0.16.2's
 * benchmarks/scala-stdlib/.../ScalaKmeans.scala, unchanged (Copyright 2019, Charles University
 * in Prague, Johannes Kepler University Linz, Università della Svizzera italiana, Universidad
 * Privada Boliviana; MIT License, see LICENSE.MIT in backend/bench/renaissance), and a way to
 * build its points from the coordinates KmeansBase generates.
 */
package org.renaissance.ocaml4j

import scala.collection._
import scala.util.Random

trait KmeansUtilities {

  class Point(val x: Double, val y: Double, val z: Double) {
    private def square(v: Double): Double = v * v
    private def round(v: Double): Double = (v * 100).toInt / 100.0

    def squareDistance(that: Point): Double = {
      square(that.x - x) + square(that.y - y) + square(that.z - z)
    }
    override def toString = s"(${round(x)}, ${round(y)}, ${round(z)})"
  }

  def generatePoints(k: Int, pointsCount: Int): Seq[Point] = {
    val randX = new Random(1)
    val randY = new Random(3)
    val randZ = new Random(5)
    (0 until pointsCount).map({ i =>
      val x = ((i + 1) % k) * 1.0 / k + randX.nextDouble() * 0.5
      val y = ((i + 5) % k) * 1.0 / k + randY.nextDouble() * 0.5
      val z = ((i + 7) % k) * 1.0 / k + randZ.nextDouble() * 0.5
      new Point(x, y, z)
    })
  }

  def initializeMeans(k: Int, points: Seq[Point]): Seq[Point] = {
    val rand = new Random(7)
    (0 until k)
      .map(_ => points(rand.nextInt(points.length)))
  }

  def findClosest(p: Point, means: Seq[Point]): Point = {
    assert(means.nonEmpty)
    var minDistance = p.squareDistance(means(0))
    var closest = means(0)
    for (mean <- means) {
      val distance = p.squareDistance(mean)
      if (distance < minDistance) {
        minDistance = distance
        closest = mean
      }
    }
    closest
  }

  def classify(
    points: Seq[Point],
    means: Seq[Point]
  ): Map[Point, Seq[Point]] = {
    val grouped = points.groupBy(p => findClosest(p, means))

    // Add "unused" means to the result.
    means.foldLeft(grouped) { (map, mean) =>
      if (map.contains(mean)) map else map.updated(mean, Seq())
    }
  }

  def findAverage(oldMean: Point, points: Seq[Point]): Point =
    if (points.isEmpty) oldMean
    else {
      var x = 0.0
      var y = 0.0
      var z = 0.0
      points.foreach { p =>
        x += p.x
        y += p.y
        z += p.z
      }
      new Point(x / points.length, y / points.length, z / points.length)
    }

  def updateMeans(
    classified: Map[Point, Seq[Point]],
    oldMeans: Seq[Point]
  ): Seq[Point] = {
    oldMeans.map(mean => findAverage(mean, classified(mean)))
  }

  def converged(eta: Double)(
    oldMeans: Seq[Point],
    newMeans: Seq[Point]
  ): Boolean = {
    (oldMeans zip newMeans)
      .map({
        case (oldMean, newMean) =>
          oldMean squareDistance newMean
      })
      .forall(_ <= eta)
  }

  @annotation.tailrec
  final def kMeans(
    points: Seq[Point],
    means: Seq[Point],
    eta: Double
  ): Seq[Point] = {
    val classifiedPoints = classify(points, means)

    val newMeans = updateMeans(classifiedPoints, means)

    if (!converged(eta)(means, newMeans)) {
      kMeans(points, newMeans, eta)
    } else {
      newMeans
    }
  }
}

object ScalaKmeansImpl extends KmeansUtilities {
  /** As generatePoints: an IndexedSeq of points (the coordinates are generated the same way). */
  def points(xs: Array[Double], ys: Array[Double], zs: Array[Double]): Seq[Point] =
    xs.indices.map(i => new Point(xs(i), ys(i), zs(i)))

  /** As initializeMeans: the points at the drawn indices. */
  def means(points: Seq[Point], initial: Array[Int]): Seq[Point] = initial.toIndexedSeq.map(points(_))

  def coordinates(means: Seq[Point]): Array[Double] = means.flatMap(p => Seq(p.x, p.y, p.z)).toArray
}
