package org.renaissance.ocaml4j;

import java.util.List;

import org.renaissance.License;

import static org.renaissance.Benchmark.*;

/** Renaissance's scala-kmeans in OCaml compiled by ocamljc (immutable records, arrays of lists). */
@Name("scala-kmeans-ocaml")
@Group("ocaml4j")
@Summary("Runs the K-Means algorithm using OCaml (ocamljc).")
@Licenses(License.MIT)
@Repetitions(50)
@Parameter(name = "point_count", defaultValue = "500000", summary = "Number of data points to generate")
@Parameter(name = "cluster_count", defaultValue = "32", summary = "Number of clusters to create")
@Configuration(name = "test", settings = {"point_count = 5000", "cluster_count = 8"})
@Configuration(name = "jmh")
public final class KmeansOCaml extends KmeansBase {
  private OCamlWorkloads.Points points;
  private List<Long> initialMeans;

  @Override
  void setUp() {
    points = OCamlWorkloads.kmeansPoints(boxed(xs), boxed(ys), boxed(zs));
    initialMeans = java.util.Arrays.stream(initial).mapToObj(i -> (long) i).toList();
  }

  private static List<Double> boxed(double[] a) {
    return java.util.Arrays.stream(a).boxed().toList();
  }

  @Override
  Object kmeans() {
    return OCamlWorkloads.kmeans(points, initialMeans, ETA);
  }

  @Override
  double[] coordinates(Object result) {
    return OCamlWorkloads.meansCoordinates((OCamlWorkloads.Means) result).stream().mapToDouble(d -> d).toArray();
  }
}
