/**
 * Architecture smoke test for the QEMU runs: verifies that the JVM really is running on the
 * expected OS/architecture and that the per-platform C API bridge shipped in the jar loads.
 * The rest of the suite (tests/ocaml, tests/jvm, ...) then exercises the platform through the
 * actual OCaml programs.
 */
public final class PlatformProbe {
    public static void main(String[] args) throws Exception {
        String os = System.getProperty("os.name", "").toLowerCase();
        String arch = System.getProperty("os.arch", "").toLowerCase();
        String expected;
        if (os.equals("linux") && (arch.equals("amd64") || arch.equals("x86_64"))) {
            expected = "linux-x86_64";
        } else if (os.equals("linux") && (arch.equals("aarch64") || arch.equals("arm64"))) {
            expected = "linux-aarch64";
        } else if ((os.startsWith("mac") || os.startsWith("darwin"))
                && (arch.equals("aarch64") || arch.equals("arm64"))) {
            expected = "macos-aarch64";
        } else {
            throw new AssertionError("unsupported platform for this probe: " + os + "/" + arch);
        }

        Class<?> platform = Class.forName("org.ocaml4j.core.Platform");
        Object id = platform.getMethod("id").invoke(null);
        Object supported = platform.getField("SUPPORTED").get(null);
        if (!expected.equals(id) || !Boolean.TRUE.equals(supported)) {
            throw new AssertionError("Platform.id() is " + id + ", expected " + expected + " (supported=" + supported + ")");
        }

        Class<?> capi = Class.forName("org.ocaml4j.core.capi.CApi");
        Object bridge = capi.getMethod("get").invoke(null);
        if (bridge == null) throw new AssertionError("C API bridge did not load");

        System.out.println("qemu-probe: " + id + " (" + arch + "), C API bridge loaded");
    }
}
