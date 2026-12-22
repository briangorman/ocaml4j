import org.ocaml4j.core.*;
import org.ocaml4j.core.compiled.Rt;
import java.util.Arrays;

// Closed-world Havlak experiments only. None of these layouts implement the OCaml ABI.
final class Vec {
    Object[] data;
    int first, last;
    Vec(int capacity) { data = capacity == 0 ? null : new Object[capacity]; }
    static long gl1(Object v) { return ((Vec)v).first; }
    static long gl2(Object v) { return ((Vec)v).last; }
    static void sl1(Object v,long i) { ((Vec)v).first = (int)i; }
    static void sl2(Object v,long i) { ((Vec)v).last = (int)i; }
    static Object[] go0(Object v) { return ((Vec)v).data; }
    static Object read(Object a,long i) { return ((Object[])a)[(int)i]; }
    static Object at(Object v,Object i) { return go0(v)[((Long)i).intValue()]; }
    static Object put(Object v,Object i,Object x) {
        Vec a = (Vec)v;
        int idx = ((Long)i).intValue();
        a.grow(idx);
        a.data[idx] = x;
        a.last = Math.max(a.last, idx+1);
        return 0L;
    }
    void grow(int idx) {
        if (data == null) data = new Object[Math.max(10,idx+1)];
        else if (idx >= data.length) {
            int n = data.length;
            while (idx >= n) n *= 2;
            data = Arrays.copyOf(data,n);
        }
    }
    static Object append(Object v,Object x) {
        Vec a = (Vec)v;
        a.grow(a.last);
        a.data[a.last++] = x;
        return 0L;
    }
    static Object add(Object set,Object x) {
        // Only Int.equal and physical equality are used by these sets.
        Vec a = (Vec)Rt.f0(set);
        for (int i=a.first; i<a.last; i++)
            if (x == a.data[i] || (x instanceof Long && x.equals(a.data[i]))) return 0L;
        return append(a,x);
    }
}

final class Numbers {
    static final class Entry {
        final Object key;
        final int hash;
        long value;
        Entry next;
        Entry(Object k,int h,long v) { key=k; hash=h; value=v; }
    }
    Entry[] buckets = new Entry[16];
    int size;
    static int hash(Object k) {
        int x=(int)Rt.fi2(k);
        return x ^ (x >>> 16);
    }
    static Object clear(Object d) {
        Numbers n=(Numbers)d;
        n.buckets=new Entry[n.buckets.length];
        n.size=0;
        return 0L;
    }
    static long get(Object d,Object k) {
        Numbers n=(Numbers)d;
        int h=hash(k);
        for (Entry e=n.buckets[h & (n.buckets.length-1)]; e!=null; e=e.next)
            if (h==e.hash && k==e.key) return e.value;
        throw new AssertionError("uninitialized DFS key");
    }
    static Object put(Object d,Object k,Object value,Object ignored) {
        Numbers n=(Numbers)d;
        int h=hash(k), i=h & (n.buckets.length-1);
        Entry last=null;
        for (Entry e=n.buckets[i]; e!=null; e=e.next) {
            if (h==e.hash && k==e.key) { e.value=(Long)value; return 0L; }
            last=e;
        }
        Entry fresh=new Entry(k,h,(Long)value);
        if(last==null) n.buckets[i]=fresh; else last.next=fresh;
        if(++n.size>n.buckets.length) n.resize();
        return 0L;
    }
    void resize() {
        int n=buckets.length;
        Entry[] a=new Entry[n*2];
        for(int i=0;i<n;i++) {
            Entry lo=null,hi=null;
            for(Entry e=buckets[i]; e!=null; e=e.next) {
                if((e.hash & n)==0) {
                    if(lo==null) a[i]=e; else lo.next=e;
                    lo=e;
                } else {
                    if(hi==null) a[i+n]=e; else hi.next=e;
                    hi=e;
                }
            }
            if(lo!=null) lo.next=null;
            if(hi!=null) hi.next=null;
        }
        buckets=a;
    }
}

final class Node {
    Node parent;
    Object bb,loop;
    int dfs;
    static Node go0(Object n) { return ((Node)n).parent; }
    static Object go1(Object n) { return ((Node)n).bb; }
    static Object go2(Object n) { return ((Node)n).loop; }
    static long gl3(Object n) { return ((Node)n).dfs; }
    static void so0(Object n,Object v) { ((Node)n).parent=(Node)v; }
    static void so1(Object n,Object v) { ((Node)n).bb=v; }
    static void so2(Object n,Object v) { ((Node)n).loop=v; }
    static void sl3(Object n,long v) { ((Node)n).dfs=(int)v; }
}

final class Finder {
    final Object cfg,lsg,nonback,back,numbers;
    long max;
    int[] header,last;
    byte[] types;
    Node[] nodes;
    Finder(Object a,Object b,Object c,Object d,Object e) {
        cfg=a; lsg=b; nonback=c; back=d; numbers=e;
    }
    static Object get(Object a,int i) { return ((Node[])a)[i]; }
    static void set(Object a,int i,Object x) { ((Node[])a)[i]=(Node)x; }
    static long getInt(Object a,int i) { return ((int[])a)[i]; }
    static void setInt(Object a,int i,long v) { ((int[])a)[i]=(int)v; }
    static long getByte(Object a,int i) { return ((byte[])a)[i] & 255L; }
    static void setByte(Object a,int i,long v) { ((byte[])a)[i]=(byte)v; }
}

final class Loop {
    final Vec blocks, children;
    final boolean reducible;
    final Object header;
    Loop parent;
    int nesting, count, depth, root;
    Loop(Object b,Object c,Object h,long r) {
        blocks=(Vec)b; children=(Vec)c; header=h; reducible=r!=0;
    }
    static Object blocks(Object l) { return ((Loop)l).blocks; }
    static void root(Object l,long x) { ((Loop)l).root=(int)x; }
    static void nesting(Object l,long x) { ((Loop)l).nesting=(int)x; }
    static void count(Object l,long x) { ((Loop)l).count=(int)x; }
}
