package org.ocaml4j.core.prims;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.Int64Box;
import org.ocaml4j.core.Io;
import org.ocaml4j.core.Io.Channel;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.OCamlRuntime;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;

/** Channel primitives (runtime/io.c). */
public final class IoPrims {
    private IoPrims() {}

    static Channel ch(Object v) {
        return (Channel) v;
    }

    static int i(Object v) {
        return (int) (long) (Long) v;
    }

    @Primitive("caml_ml_open_descriptor_in")
    public static Object openIn(OCamlRuntime rt, Object fd) {
        return rt.io.openChannel(i(fd), false);
    }

    @Primitive("caml_ml_open_descriptor_out")
    public static Object openOut(OCamlRuntime rt, Object fd) {
        return rt.io.openChannel(i(fd), true);
    }

    @Primitive("caml_ml_open_descriptor_out_with_flags")
    public static Object openOutFlags(OCamlRuntime rt, Object fd, Object flags) {
        return rt.io.openChannel(i(fd), true);
    }

    @Primitive("caml_ml_open_descriptor_in_with_flags")
    public static Object openInFlags(OCamlRuntime rt, Object fd, Object flags) {
        return rt.io.openChannel(i(fd), false);
    }

    @Primitive("caml_ml_set_channel_name")
    public static Object setChannelName(Object c, Object name) {
        ch(c).name = (MlString) name;
        return Values.UNIT;
    }

    @Primitive("caml_ml_out_channels_list")
    public static Object outChannelsList(OCamlRuntime rt, Object unit) {
        Object list = Values.UNIT;
        for (Channel c : rt.io.outputChannels()) {
            list = Block.of(0, c, list);
        }
        return list;
    }

    @Primitive("caml_channel_descriptor")
    public static Object descriptor(Object c) {
        return (long) ch(c).fd.number;
    }

    @Primitive("caml_ml_close_channel")
    public static Object close(OCamlRuntime rt, Object c) {
        rt.io.closeChannel(ch(c));
        return Values.UNIT;
    }

    @Primitive("caml_ml_channel_size")
    public static Object size(Object c) {
        return Values.wrap(ch(c).size());
    }

    @Primitive("caml_ml_channel_size_64")
    public static Object size64(Object c) {
        return new Int64Box((Long) size(c));
    }

    @Primitive("caml_ml_set_binary_mode")
    public static Object setBinaryMode(Object c, Object mode) {
        return Values.UNIT;
    }

    @Primitive("caml_ml_is_binary_mode")
    public static Object isBinaryMode(Object c) {
        return Values.TRUE;
    }

    @Primitive("caml_ml_flush")
    public static Object flush(Object c) {
        Channel chan = ch(c);
        if (chan.closed) return Values.UNIT;
        chan.flush();
        return Values.UNIT;
    }

    @Primitive("caml_ml_set_buffered")
    public static Object setBuffered(Object c, Object flag) {
        Channel chan = ch(c);
        chan.unbufferedSet(!Values.isTrue(flag));
        return Values.UNIT;
    }

    @Primitive("caml_ml_is_buffered")
    public static Object isBuffered(Object c) {
        return Values.bool(!ch(c).isUnbuffered());
    }

    private static void checkOpen(Channel c) {
        if (c.closed) throw MlError.sysError("Cannot flush a closed channel");
    }

    @Primitive("caml_ml_output_char")
    public static Object outputChar(Object c, Object v) {
        Channel chan = ch(c);
        checkOpen(chan);
        chan.putByte((int) (long) (Long) v);
        return Values.UNIT;
    }

    @Primitive("caml_ml_output_int")
    public static Object outputInt(Object c, Object v) {
        Channel chan = ch(c);
        int x = (int) (long) (Long) v;
        chan.putByte(x >>> 24);
        chan.putByte(x >>> 16);
        chan.putByte(x >>> 8);
        chan.putByte(x);
        return Values.UNIT;
    }

    @Primitive({"caml_ml_output_bytes", "caml_ml_output"})
    public static Object output(Object c, Object s, Object ofs, Object len) {
        Channel chan = ch(c);
        checkOpen(chan);
        chan.putBytes(((MlString) s).bytes, i(ofs), i(len));
        return Values.UNIT;
    }

    @Primitive("caml_ml_seek_out")
    public static Object seekOut(Object c, Object pos) {
        ch(c).seekOut((Long) pos);
        return Values.UNIT;
    }

    @Primitive("caml_ml_seek_out_64")
    public static Object seekOut64(Object c, Object pos) {
        ch(c).seekOut(((Int64Box) pos).value);
        return Values.UNIT;
    }

    @Primitive("caml_ml_pos_out")
    public static Object posOut(Object c) {
        return ch(c).posOut();
    }

    @Primitive("caml_ml_pos_out_64")
    public static Object posOut64(Object c) {
        return new Int64Box(ch(c).posOut());
    }

    @Primitive("caml_ml_input_char")
    public static Object inputChar(Object c) {
        int b = ch(c).getByte();
        if (b < 0) throw MlError.endOfFile();
        return (long) b;
    }

    @Primitive("caml_ml_input_int")
    public static Object inputInt(Object c) {
        Channel chan = ch(c);
        int r = 0;
        for (int k = 0; k < 4; k++) {
            int b = chan.getByte();
            if (b < 0) throw MlError.endOfFile();
            r = (r << 8) | b;
        }
        return (long) r;
    }

    @Primitive("caml_ml_input")
    public static Object input(Object c, Object buf, Object ofs, Object len) {
        return (long) ch(c).getBlock(((MlString) buf).bytes, i(ofs), i(len));
    }

    @Primitive("caml_ml_seek_in")
    public static Object seekIn(Object c, Object pos) {
        ch(c).seekIn((Long) pos);
        return Values.UNIT;
    }

    @Primitive("caml_ml_seek_in_64")
    public static Object seekIn64(Object c, Object pos) {
        ch(c).seekIn(((Int64Box) pos).value);
        return Values.UNIT;
    }

    @Primitive("caml_ml_pos_in")
    public static Object posIn(Object c) {
        return ch(c).posIn();
    }

    @Primitive("caml_ml_pos_in_64")
    public static Object posIn64(Object c) {
        return new Int64Box(ch(c).posIn());
    }

    @Primitive("caml_ml_input_scan_line")
    public static Object scanLine(Object c) {
        return ch(c).scanLine();
    }

    @Primitive("caml_input_value")
    public static Object inputValue(org.ocaml4j.core.OCamlRuntime rt, Object c) {
        Channel chan = ch(c);
        byte[] header = new byte[20];
        readFully(chan, header, 0, 5);
        int magic = ((header[0] & 0xFF) << 24) | ((header[1] & 0xFF) << 16) | ((header[2] & 0xFF) << 8) | (header[3] & 0xFF);
        if (magic == 0x8495A6BD) {
            // compressed: the header length is in byte 4, the data length is the first number after it
            int hlen = header[4] & 0x3F;
            if (hlen <= 5) throw org.ocaml4j.core.MlError.failure("input_value: bad object");
            byte[] h = new byte[hlen];
            System.arraycopy(header, 0, h, 0, 5);
            readFully(chan, h, 5, hlen - 5);
            long len = 0;
            int i = 5, d;
            do {
                d = h[i++] & 0xFF;
                len = (len << 7) | (d & 0x7F);
            } while ((d & 0x80) != 0 && i < hlen);
            byte[] all = new byte[hlen + (int) len];
            System.arraycopy(h, 0, all, 0, hlen);
            readFully(chan, all, hlen, (int) len);
            return org.ocaml4j.core.Intern.read(all, 0, rt).value();
        }
        readFully(chan, header, 5, 15);
        byte[] all;
        if (magic == 0x8495A6BF) {
            byte[] h2 = new byte[32];
            System.arraycopy(header, 0, h2, 0, 20);
            readFully(chan, h2, 20, 12);
            long len = 0;
            for (int k = 8; k < 16; k++) len = (len << 8) | (h2[k] & 0xFF);
            all = new byte[32 + (int) len];
            System.arraycopy(h2, 0, all, 0, 32);
            readFully(chan, all, 32, (int) len);
        } else {
            long len = ((header[4] & 0xFFL) << 24) | ((header[5] & 0xFF) << 16) | ((header[6] & 0xFF) << 8) | (header[7] & 0xFF);
            all = new byte[20 + (int) len];
            System.arraycopy(header, 0, all, 0, 20);
            readFully(chan, all, 20, (int) len);
        }
        return org.ocaml4j.core.Intern.read(all, 0, rt).value();
    }

    private static void readFully(Channel c, byte[] b, int off, int len) {
        while (len > 0) {
            int n = c.getBlock(b, off, len);
            if (n == 0) {
                if (off == 0) throw MlError.endOfFile();
                throw MlError.failure("input_value: truncated object");
            }
            off += n;
            len -= n;
        }
    }

    @Primitive("caml_terminfo_rows")
    public static Object terminfoRows(Object c) {
        return 24L;
    }

    static Io io(OCamlRuntime rt) {
        return rt.io;
    }

    @Primitive("caml_ml_output_bigarray")
    public static Object outputBigarray(Object c, Object ba, Object ofs, Object len) {
        org.ocaml4j.core.BigArray b = (org.ocaml4j.core.BigArray) ba;
        byte[] tmp = new byte[i(len)];
        b.data.get(i(ofs), tmp);
        ch(c).putBytes(tmp, 0, tmp.length);
        return Values.UNIT;
    }

    @Primitive("caml_ml_input_bigarray")
    public static Object inputBigarray(Object c, Object ba, Object ofs, Object len) {
        org.ocaml4j.core.BigArray b = (org.ocaml4j.core.BigArray) ba;
        byte[] tmp = new byte[i(len)];
        int n = ch(c).getBlock(tmp, 0, tmp.length);
        b.data.put(i(ofs), tmp, 0, n);
        return (long) n;
    }
}
