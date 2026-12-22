package org.renaissance.ocaml4j;

import java.util.List;

import org.renaissance.License;

import static org.renaissance.Benchmark.*;

/** Renaissance's scala-kmeans in Scala 3 (the original's KmeansUtilities). */
@Name("scala-kmeans-scala")
@Group("ocaml4j")
@Summary("Runs the K-Means algorithm using Scala collections.")
@Licenses(License.MIT)
@Repetitions(50)
@Parameter(name = "point_count", defaultValue = "500000", summary = "Number of data points to generate")
@Parameter(name = "cluster_count", defaultValue = "32", summary = "Number of clusters to create")
@Configuration(name = "test", settings = {"point_count = 5000", "cluster_count = 8"})
@Configuration(name = "jmh")
public final class KmeansScala extends KmeansBase {
  // raw: Point is an inner class of the Scala trait KmeansUtilities, which Java cannot name
  @SuppressWarnings("rawtypes")
  private scala.collection.Seq points, means;

  @Override
  @SuppressWarnings("unchecked")
  void setUp() {
    points = ScalaKmeansImpl.points(xs, ys, zs);
    means = ScalaKmeansImpl.means(points, initial);
  }

  @Override
  @SuppressWarnings("unchecked")
  Object kmeans() {
    return ScalaKmeansImpl.kMeans(points, means, ETA);
  }

  @Override
  @SuppressWarnings({"rawtypes", "unchecked"})
  double[] coordinates(Object result) {
    return ScalaKmeansImpl.coordinates((scala.collection.Seq) result);
  }
}
