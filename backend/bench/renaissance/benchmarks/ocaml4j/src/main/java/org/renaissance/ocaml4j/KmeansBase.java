package org.renaissance.ocaml4j;

import java.util.Random;

import org.renaissance.Benchmark;
import org.renaissance.BenchmarkContext;
import org.renaissance.BenchmarkResult;
import org.renaissance.BenchmarkResult.Assert;

/**
 * The scala-kmeans workload of Renaissance (benchmarks/scala-stdlib, MIT License): k-means over
 * 3-D points with each language's immutable values and collections. The points and initial
 * means are generated here, as the original generates them (java.util.Random with the same
 * seeds), and handed to each implementation in its own representation before measurement; the
 * result is checked against the original's expected centres.
 */
abstract class KmeansBase implements Benchmark {
  static final double ETA = 0.01;

  private static final double[][] EXPECTED_FULL = {
    {0.69, 0.54, 0.76}, {0.97, 1.09, 0.37}, {0.89, 1.00, 0.75}, {1.13, 0.18, 0.19},
    {0.34, 0.36, 0.68}, {0.56, 0.88, 0.70}, {0.46, 0.47, 0.36}, {0.53, 0.72, 0.88},
    {0.38, 0.62, 0.77}, {0.78, 0.75, 0.66}, {0.26, 0.66, 0.57}, {0.92, 0.81, 0.89},
    {0.79, 0.89, 1.22}, {0.74, 0.71, 1.01}, {0.32, 0.38, 0.45}, {1.30, 0.41, 0.49},
    {0.16, 0.54, 0.36}, {0.83, 1.11, 1.00}, {0.73, 0.95, 0.88}, {0.53, 0.56, 0.56},
    {1.04, 0.87, 1.16}, {0.62, 0.98, 1.05}, {0.17, 0.26, 0.42}, {1.21, 0.15, 0.45},
    {1.01, 0.36, 0.41}, {1.01, 1.16, 1.31}, {1.09, 1.04, 0.99}, {1.16, 1.24, 1.22},
    {0.84, 1.10, 1.22}, {0.98, 1.26, 1.02}, {1.25, 0.43, 0.22}, {1.11, 1.23, 0.23}
  };

  private static final double[][] EXPECTED_TEST = {
    {0.91, 0.51, 0.66}, {0.78, 0.34, 0.41}, {1.18, 0.43, 0.71}, {0.99, 0.48, 0.94},
    {0.75, 0.19, 0.61}, {1.12, 0.74, 0.89}, {0.31, 0.82, 1.06}, {0.56, 1.05, 0.31}
  };

  /** The points' coordinates. */
  double[] xs, ys, zs;

  /** The initial means: the points at these indices (one may be drawn twice). */
  int[] initial;

  private double[][] expected;

  @Override
  public void setUpBeforeAll(BenchmarkContext c) {
    int pointCount = c.parameter("point_count").toPositiveInteger();
    int k = c.parameter("cluster_count").toPositiveInteger();
    if (k == EXPECTED_FULL.length) expected = EXPECTED_FULL;
    else if (k == EXPECTED_TEST.length) expected = EXPECTED_TEST;
    else throw new AssertionError("no expected result for " + k + " clusters");
    // KmeansUtilities.generatePoints and initializeMeans (scala.util.Random is java.util.Random)
    Random randX = new Random(1), randY = new Random(3), randZ = new Random(5);
    xs = new double[pointCount];
    ys = new double[pointCount];
    zs = new double[pointCount];
    for (int i = 0; i < pointCount; i++) {
      xs[i] = ((i + 1) % k) * 1.0 / k + randX.nextDouble() * 0.5;
      ys[i] = ((i + 5) % k) * 1.0 / k + randY.nextDouble() * 0.5;
      zs[i] = ((i + 7) % k) * 1.0 / k + randZ.nextDouble() * 0.5;
    }
    Random rand = new Random(7);
    initial = new int[k];
    for (int j = 0; j < k; j++) initial[j] = rand.nextInt(pointCount);
    setUp();
  }

  /** Builds the language's points (not measured). */
  abstract void setUp();

  /** The final means, in the language's own representation. */
  abstract Object kmeans();

  /** For validation: x, y, z of each mean, in the order of the initial means. */
  abstract double[] coordinates(Object result);

  @Override
  public BenchmarkResult run(BenchmarkContext c) {
    Object result = kmeans();
    return () -> {
      double[] actual = coordinates(result);
      Assert.assertEquals(expected.length, actual.length / 3, "centers count");
      for (int i = 0; i < expected.length; i++) {
        Assert.assertEquals(expected[i][0], actual[3 * i], 0.01, "center " + i + " position at x");
        Assert.assertEquals(expected[i][1], actual[3 * i + 1], 0.01, "center " + i + " position at y");
        Assert.assertEquals(expected[i][2], actual[3 * i + 2], 0.01, "center " + i + " position at z");
      }
    };
  }
}
