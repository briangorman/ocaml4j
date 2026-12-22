package org.renaissance.ocaml4j;

import java.util.List;

import org.renaissance.License;

import static org.renaissance.Benchmark.*;

/** Renaissance's scala-kmeans in Clojure (persistent vectors and maps). */
@Name("scala-kmeans-clojure")
@Group("ocaml4j")
@Summary("Runs the K-Means algorithm using Clojure collections.")
@Licenses(License.MIT)
@Repetitions(50)
@Parameter(name = "point_count", defaultValue = "500000", summary = "Number of data points to generate")
@Parameter(name = "cluster_count", defaultValue = "32", summary = "Number of clusters to create")
@Configuration(name = "test", settings = {"point_count = 5000", "cluster_count = 8"})
@Configuration(name = "jmh")
public final class KmeansClojure extends KmeansBase {
  private clojure.lang.IFn kmeans, coordinates;
  private Object points, means;

  @Override
  void setUp() {
    clojure.java.api.Clojure.var("clojure.core", "require").invoke(clojure.java.api.Clojure.read("ocaml4j.kmeans"));
    kmeans = clojure.java.api.Clojure.var("ocaml4j.kmeans", "kmeans");
    coordinates = clojure.java.api.Clojure.var("ocaml4j.kmeans", "coordinates");
    points = clojure.java.api.Clojure.var("ocaml4j.kmeans", "points").invoke(xs, ys, zs);
    means = clojure.java.api.Clojure.var("ocaml4j.kmeans", "means").invoke(points, initial);
  }

  @Override
  Object kmeans() {
    return kmeans.invoke(points, means, ETA);
  }

  @Override
  double[] coordinates(Object result) {
    return (double[]) coordinates.invoke(result);
  }
}
