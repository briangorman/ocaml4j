import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;

public class higherorder {
    static final int ITERATIONS = 1_000_000;
    static final IntUnaryOperator FIRST = higherorder::first;
    static final IntUnaryOperator SECOND = higherorder::second;

    static int step(int x, int bias) { return (x * 33 + bias) & 0xFFFFFF; }
    static int first(int x) { return step(x, 17); }
    static int second(int x) { return step(x, 29); }

    static int known() {
        int state = 1;
        for (int i = 0; i < ITERATIONS; i++) state = first(state);
        return state;
    }

    static int dynamic() {
        int state = 1;
        for (int i = 0; i < ITERATIONS; i++) {
            var call = (state & 128) == 0 ? FIRST : SECOND;
            state = call.applyAsInt(state);
        }
        return state;
    }

    static int escaping() {
        var calls = new IntUnaryOperator[256];
        for (int i = 0; i < calls.length; i++) {
            int bias = 2 * i + 17;
            calls[i] = x -> step(x, bias);
        }
        int state = 1;
        for (int i = 0; i < ITERATIONS; i++) {
            var call = calls[(state >>> 8) & 255];
            state = call.applyAsInt(state);
        }
        return state;
    }

    public static void main(String[] args) {
        String mode = System.getenv().getOrDefault("BENCH_CALL_MODE", "known");
        IntSupplier work = switch (mode) {
            case "known" -> higherorder::known;
            case "dynamic" -> higherorder::dynamic;
            case "escaping" -> higherorder::escaping;
            default -> throw new IllegalArgumentException("BENCH_CALL_MODE");
        };
        int iters = Integer.parseInt(System.getenv().getOrDefault("BENCH_ITERS", "10"));
        String result = "";
        for (int i = 1; i <= iters; i++) {
            long start = System.nanoTime();
            result = mode + " " + work.getAsInt() + "\n";
            System.err.printf("iter %d %.3f%n", i, (System.nanoTime() - start) / 1e6);
        }
        System.out.print(result);
    }
}
