package org.renaissance.ocaml4j;

import java.util.List;

import org.renaissance.License;

import static org.renaissance.Benchmark.*;

/** Renaissance's scala-kmeans in Java (immutable points, streams). */
@Name("scala-kmeans-java")
@Group("ocaml4j")
@Summary("Runs the K-Means algorithm using Java collections.")
@Licenses(License.MIT)
@Repetitions(50)
@Parameter(name = "point_count", defaultValue = "500000", summary = "Number of data points to generate")
@Parameter(name = "cluster_count", defaultValue = "32", summary = "Number of clusters to create")
@Configuration(name = "test", settings = {"point_count = 5000", "cluster_count = 8"})
@Configuration(name = "jmh")
public final class KmeansJava extends KmeansBase {
  private List<KmeansJavaImpl.Point> points, means;

  @Override
  void setUp() {
    points = KmeansJavaImpl.points(xs, ys, zs);
    means = java.util.Arrays.stream(initial).mapToObj(points::get).toList();
  }

  @Override
  Object kmeans() {
    return KmeansJavaImpl.kmeans(points, means, ETA);
  }

  @Override
  @SuppressWarnings("unchecked")
  double[] coordinates(Object result) {
    return ((List<KmeansJavaImpl.Point>) result).stream()
        .flatMapToDouble(p -> java.util.stream.DoubleStream.of(p.x, p.y, p.z)).toArray();
  }
}
