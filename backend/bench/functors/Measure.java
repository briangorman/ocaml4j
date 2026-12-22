import java.lang.management.ManagementFactory;

class Measure {
    public static void main(String[] args) {
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        var collectors = ManagementFactory.getGarbageCollectorMXBeans();
        long before = bean.getTotalThreadAllocatedBytes();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.err.println("bytes " + (bean.getTotalThreadAllocatedBytes() - before));
            long count = 0, ms = 0;
            for (var gc : collectors) {
                count += gc.getCollectionCount();
                ms += gc.getCollectionTime();
            }
            System.err.println("gc " + count + " " + ms);
        }));
        if (args.length != 1 || !args[0].equals("persistent")) Main.main(args);
        else PersistentMap.main(args);
    }
}
