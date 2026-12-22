package org.renaissance.ocaml4j;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import org.renaissance.Benchmark;
import org.renaissance.BenchmarkContext;
import org.renaissance.BenchmarkResult;
import org.renaissance.BenchmarkResult.Assert;
import org.renaissance.BenchmarkResult.ValidationException;

/**
 * The fj-kmeans workload of Renaissance (benchmarks/jdk-concurrent, Apache License 2.0):
 * k-means with fork/join parallelism, run LOOP_COUNT times per operation as the original. The
 * data is the original's (JavaKMeans.generateData), handed to each implementation in its own
 * representation before measurement, with the initial centroids' indices (the original draws
 * them from new Random(100) at the start of each run, which gives the same indices every time).
 */
abstract class FjKmeansBase implements Benchmark {
  static final int DIMENSION = 5;
  static final int CLUSTER_COUNT = 5;
  static final int ITERATION_COUNT = 50;
  static final int LOOP_COUNT = 4;

  int threadCount;
  List<Double[]> data;
  /** The data's coordinates, one element after another. */
  double[] flat;
  /** The initial centroids: the elements at these indices. */
  int[] sample;

  private List<double[]> expected;

  @Override
  public void setUpBeforeAll(BenchmarkContext c) {
    threadCount = c.parameter("thread_count").toInteger();
    int vectorLength = c.parameter("vector_length").toInteger();
    expected = c.parameter("expected_points").toCsvRows(row -> {
      double[] r = new double[row.size()];
      for (int i = 0; i < r.length; i++) r[i] = Double.parseDouble(row.get("coordinate" + i));
      return r;
    });
    data = JavaKMeans.generateData(vectorLength, DIMENSION, CLUSTER_COUNT);
    flat = new double[data.size() * DIMENSION];
    for (int i = 0; i < data.size(); i++) {
      for (int d = 0; d < DIMENSION; d++) flat[i * DIMENSION + d] = data.get(i)[d];
    }
    sample = new Random(100).ints(CLUSTER_COUNT, 0, data.size()).toArray();
    setUp();
  }

  /** Builds the language's data and fork/join pool (not measured). */
  abstract void setUp();

  /** One k-means run: the final centroids, in the language's own representation. */
  abstract Object kmeans() throws Exception;

  /** For validation: the centroids, in any order. */
  abstract List<double[]> centroids(Object result);

  @Override
  public BenchmarkResult run(BenchmarkContext c) {
    Object[] results = new Object[LOOP_COUNT];
    try {
      for (int i = 0; i < LOOP_COUNT; i++) results[i] = kmeans();
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
    return () -> {
      for (int loop = 0; loop < LOOP_COUNT; loop++) {
        List<double[]> actual = new ArrayList<>(centroids(results[loop]));
        actual.sort(Comparator.comparingDouble(p -> p[0]));
        Assert.assertEquals(expected.size(), actual.size(), "loop " + loop + " center count");
        for (int i = 0; i < expected.size(); i++) {
          double[] e = expected.get(i), a = actual.get(i);
          Assert.assertEquals(e.length, a.length, "loop " + loop + ", center " + i + " dimension count");
          for (int d = 0; d < e.length; d++) {
            if (Math.abs(e[d] - a[d]) > 0.000001) {
              throw new ValidationException("loop %d, center %d, dimension %d: expected %s but got %s",
                  loop, i, d, e[d], a[d]);
            }
          }
        }
      }
    };
  }
}
