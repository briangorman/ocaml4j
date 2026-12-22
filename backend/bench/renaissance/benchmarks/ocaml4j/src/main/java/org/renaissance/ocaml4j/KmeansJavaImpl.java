package org.renaissance.ocaml4j;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The scala-kmeans workload in Java: KmeansUtilities of Renaissance's ScalaKmeans.scala
 * (v0.16.2, MIT License, see LICENSE.MIT in backend/bench/renaissance) with immutable points,
 * unmodifiable lists and a stream's groupingBy. As the original, points are grouped by their
 * closest mean, a Point being its own identity (no equals).
 */
final class KmeansJavaImpl {
  static final class Point {
    final double x, y, z;

    Point(double x, double y, double z) {
      this.x = x;
      this.y = y;
      this.z = z;
    }

    double squareDistance(Point that) {
      double dx = that.x - x, dy = that.y - y, dz = that.z - z;
      return dx * dx + dy * dy + dz * dz;
    }
  }

  private KmeansJavaImpl() {}

  static Point findClosest(Point p, List<Point> means) {
    double minDistance = p.squareDistance(means.get(0));
    Point closest = means.get(0);
    for (Point mean : means) {
      double distance = p.squareDistance(mean);
      if (distance < minDistance) {
        minDistance = distance;
        closest = mean;
      }
    }
    return closest;
  }

  static Map<Point, List<Point>> classify(List<Point> points, List<Point> means) {
    return points.stream().collect(Collectors.groupingBy(p -> findClosest(p, means)));
  }

  static Point findAverage(Point oldMean, List<Point> points) {
    if (points == null || points.isEmpty()) return oldMean;
    double x = 0, y = 0, z = 0;
    for (Point p : points) {
      x += p.x;
      y += p.y;
      z += p.z;
    }
    return new Point(x / points.size(), y / points.size(), z / points.size());
  }

  static List<Point> updateMeans(Map<Point, List<Point>> classified, List<Point> oldMeans) {
    return oldMeans.stream().map(mean -> findAverage(mean, classified.get(mean))).toList();
  }

  static boolean converged(double eta, List<Point> oldMeans, List<Point> newMeans) {
    for (int i = 0; i < oldMeans.size(); i++) {
      if (oldMeans.get(i).squareDistance(newMeans.get(i)) > eta) return false;
    }
    return true;
  }

  static List<Point> kmeans(List<Point> points, List<Point> means, double eta) {
    while (true) {
      List<Point> newMeans = updateMeans(classify(points, means), means);
      if (converged(eta, means, newMeans)) return newMeans;
      means = newMeans;
    }
  }

  static List<Point> points(double[] xs, double[] ys, double[] zs) {
    List<Point> points = new ArrayList<>(xs.length);
    for (int i = 0; i < xs.length; i++) points.add(new Point(xs[i], ys[i], zs[i]));
    return Collections.unmodifiableList(points);
  }
}
