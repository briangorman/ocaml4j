// nbody (tests/bench/suite/programs/nbody.ml) in Java, for the M15 comparison.
public class nbody {
    static final double PI = 3.141592653589793, SOLAR_MASS = 4 * PI * PI, DAYS = 365.24;

    static final class Planet {
        double x, y, z, vx, vy, vz;
        final double mass;
        Planet(double x, double y, double z, double vx, double vy, double vz, double mass) {
            this.x = x; this.y = y; this.z = z; this.vx = vx; this.vy = vy; this.vz = vz; this.mass = mass;
        }
    }

    static void advance(Planet[] bodies, double dt) {
        int n = bodies.length - 1;
        for (int i = 0; i <= n; i++) {
            Planet b = bodies[i];
            for (int j = i + 1; j <= n; j++) {
                Planet c = bodies[j];
                double dx = b.x - c.x, dy = b.y - c.y, dz = b.z - c.z;
                double dist2 = dx * dx + dy * dy + dz * dz;
                double mag = dt / (dist2 * Math.sqrt(dist2));
                b.vx = b.vx - dx * c.mass * mag; b.vy = b.vy - dy * c.mass * mag; b.vz = b.vz - dz * c.mass * mag;
                c.vx = c.vx + dx * b.mass * mag; c.vy = c.vy + dy * b.mass * mag; c.vz = c.vz + dz * b.mass * mag;
            }
        }
        for (Planet b : bodies) { b.x += dt * b.vx; b.y += dt * b.vy; b.z += dt * b.vz; }
    }

    static double energy(Planet[] bodies) {
        double e = 0;
        for (int i = 0; i < bodies.length; i++) {
            Planet b = bodies[i];
            e += 0.5 * b.mass * (b.vx * b.vx + b.vy * b.vy + b.vz * b.vz);
            for (int j = i + 1; j < bodies.length; j++) {
                Planet c = bodies[j];
                double dx = b.x - c.x, dy = b.y - c.y, dz = b.z - c.z;
                e -= (b.mass * c.mass) / Math.sqrt(dx * dx + dy * dy + dz * dz);
            }
        }
        return e;
    }

    static Planet[] system() {
        return new Planet[] {
            new Planet(0, 0, 0, 0, 0, 0, SOLAR_MASS),
            new Planet(4.84143144246472090e+00, -1.16032004402742839e+00, -1.03622044471123109e-01,
                1.66007664274403694e-03 * DAYS, 7.69901118419740425e-03 * DAYS, -6.90460016972063023e-05 * DAYS,
                9.54791938424326609e-04 * SOLAR_MASS),
            new Planet(8.34336671824457987e+00, 4.12479856412430479e+00, -4.03523417114321381e-01,
                -2.76742510726862411e-03 * DAYS, 4.99852801234917238e-03 * DAYS, 2.30417297573763929e-05 * DAYS,
                2.85885980666130812e-04 * SOLAR_MASS),
            new Planet(1.28943695621391310e+01, -1.51111514016986312e+01, -2.23307578892655734e-01,
                2.96460137564761618e-03 * DAYS, 2.37847173959480950e-03 * DAYS, -2.96589568540237556e-05 * DAYS,
                4.36624404335156298e-05 * SOLAR_MASS),
            new Planet(1.53796971148509165e+01, -2.59193146099879641e+01, 1.79258772950371181e-01,
                2.68067772490389322e-03 * DAYS, 1.62824170038242295e-03 * DAYS, -9.51592254519715870e-05 * DAYS,
                5.15138902046611451e-05 * SOLAR_MASS)};
    }

    static String work() {
        Planet[] bodies = system();
        double px = 0, py = 0, pz = 0;
        for (Planet b : bodies) { px += b.vx * b.mass; py += b.vy * b.mass; pz += b.vz * b.mass; }
        bodies[0].vx = -px / SOLAR_MASS; bodies[0].vy = -py / SOLAR_MASS; bodies[0].vz = -pz / SOLAR_MASS;
        double e0 = energy(bodies);
        for (int i = 0; i < 200_000; i++) advance(bodies, 0.01);
        return String.format("%.9f%n%.9f%n", e0, energy(bodies));
    }

    public static void main(String[] a) {
        int iters = Integer.parseInt(System.getenv().getOrDefault("BENCH_ITERS", "10"));
        String r = "";
        for (int i = 1; i <= iters; i++) {
            long t0 = System.nanoTime();
            r = work();
            System.err.printf("iter %d %.3f%n", i, (System.nanoTime() - t0) / 1e6);
        }
        System.out.print(r);
    }
}
