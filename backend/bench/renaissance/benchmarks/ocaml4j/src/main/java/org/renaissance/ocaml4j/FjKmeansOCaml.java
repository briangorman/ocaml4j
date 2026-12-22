package org.renaissance.ocaml4j;

import java.util.List;

import org.renaissance.License;

import static org.renaissance.Benchmark.*;

/** Renaissance's fj-kmeans in OCaml compiled by ocamljc (domainslib tasks on domains). */
@Name("fj-kmeans-ocaml")
@Group("ocaml4j")
@Summary("Runs the K-Means algorithm using domainslib tasks (OCaml, ocamljc).")
@Licenses(License.APACHE2)
@Repetitions(30)
@Parameter(name = "thread_count", defaultValue = "$cpu.count")
@Parameter(name = "vector_length", defaultValue = "500000")
@Parameter(
  name = "expected_points",
  defaultValue = "coordinate0, coordinate1, coordinate2, coordinate3, coordinate4;"
    + "0.25082639502459003, 0.6497486071544945, 1.0510364066500688, 0.4495645173146992, 0.8501539091801917;"
    + "0.4295733401344313, 0.7923331044052437, 0.33748651607683705, 0.616584488812924, 0.9940841920765144;"
    + "0.4699709750298814, 0.9068435238683682, 0.16329156616644577, 0.6836090279311271, 1.106207472898731;"
    + "0.6502903900584982, 1.0467507844172892, 0.45007025858919064, 0.8508674384544423, 0.2502136005169379;"
    + "0.9506910376732071, 0.3501229839992895, 0.7504274700852247, 0.6498870085787202, 0.5508637399619365;"
)
@Configuration(
  name = "test",
  settings = {
    "vector_length = 500",
    "expected_points = "
      + "coordinate0, coordinate1, coordinate2, coordinate3, coordinate4;"
      + "0.24747990375773235, 0.683753811312102, 1.059932089170533, 0.4412059965758913, 0.8323842734657464;"
      + "0.39754906356387437, 0.849757386902491, 0.2597990838016599, 0.7036740738069435, 1.12204910354274;"
      + "0.5387943186874504, 0.8549624519329776, 0.22868027524646195, 0.6115150748275184, 0.863010675587644;"
      + "0.7453633652450244, 0.6266833045600323, 0.5673388726440936, 0.9691716314403028, 0.3405964300261378;"
      + "1.0603556317665093, 0.458971035483256, 0.8731248243330151, 0.24674022819877325, 0.6908940170485317;"
  }
)
@Configuration(name = "jmh")
public final class FjKmeansOCaml extends FjKmeansBase {
  private OCamlWorkloads.Pool pool;
  private OCamlWorkloads.Data elements;
  private List<Long> initial;

  @Override
  void setUp() {
    pool = OCamlWorkloads.fjPool(threadCount);
    elements = OCamlWorkloads.fjData(java.util.Arrays.stream(flat).boxed().toList(), DIMENSION);
    initial = java.util.Arrays.stream(sample).mapToObj(i -> (long) i).toList();
  }

  @Override
  Object kmeans() {
    return OCamlWorkloads.fjKmeans(pool, elements, initial, ITERATION_COUNT);
  }

  @Override
  List<double[]> centroids(Object result) {
    double[] c = OCamlWorkloads.centroidsCoordinates((OCamlWorkloads.Centroids) result)
        .stream().mapToDouble(d -> d).toArray();
    java.util.List<double[]> out = new java.util.ArrayList<>();
    for (int i = 0; i < c.length; i += DIMENSION) out.add(java.util.Arrays.copyOfRange(c, i, i + DIMENSION));
    return out;
  }

  @Override
  public void tearDownAfterAll(org.renaissance.BenchmarkContext c) {
    OCamlWorkloads.fjTeardown(pool);
  }
}
