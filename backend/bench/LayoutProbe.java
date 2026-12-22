import java.lang.instrument.Instrumentation;
import org.ocaml4j.core.*;
import org.ocaml4j.core.compiled.Clo;

/** Shallow sizes and explicitly enumerated storage. Excludes transitive/shared referents. */
public class LayoutProbe {
    private static Instrumentation instrumentation;

    public static void premain(String args, Instrumentation agent) {
        instrumentation = agent;
    }

    static void measure(String label, Object value, Object... extra) {
        long shallow = instrumentation.getObjectSize(value);
        long storage = 0;
        for (Object o : extra) storage += instrumentation.getObjectSize(o);
        System.out.printf("%s,%d,%d,%d,%d%n", label, 1 + extra.length, shallow, storage, shallow + storage);
    }

    public static void main(String[] args) {
        System.out.println("layout,objects,shallow_bytes,extra_bytes,total_bytes");
        Long n = 100000L;
        measure("Long", n);
        measure("Double", 1.5);
        measure("Block1", new Block1(0, n));
        measure("Block2", new Block2(0, n, 0L));
        measure("Block2 + distinct Long", new Block2(0, n, 0L), n);
        measure("TRec.R2_1", new TRec.R2_1(0, n, 0L));
        measure("LongRef", new LongRef(0, n));
        measure("FRec3", new FRec3(1, 2, 3));
        double[] floats = new double[3];
        measure("FloatBlock + double[3]", new FloatBlock(floats), floats);
        byte[] bytes = new byte[16];
        measure("MlString + byte[16]", new MlString(bytes), bytes);
        Object[] fields = new Object[4];
        measure("ArrayBlock + Object[4]", new ArrayBlock(0, fields), (Object) fields);
        measure("Clo + Object[4]", new Clo(fields, 0), (Object) fields);
        for (int size : new int[]{4, 8, 5000}) {
            long[] longs = new long[size];
            measure("ArrayBlock + long[" + size + "]", new ArrayBlock(0, longs), longs);
            boolean[] flags = new boolean[size];
            measure("boolean[" + size + "]", flags);
            measure("ArrayBlock + boolean[" + size + "]", new ArrayBlock(0, flags), flags);
        }
    }
}
