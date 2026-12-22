package org.ocaml4j.core.prims;

import org.ocaml4j.core.Extern;
import org.ocaml4j.core.Intern;
import org.ocaml4j.core.Io;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.OCamlRuntime;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;

/** Marshal primitives (runtime/extern.c, intern.c). */
public final class MarshalPrims {
    private MarshalPrims() {}

    @Primitive("caml_output_value")
    public static Object outputValue(OCamlRuntime rt, Object chan, Object v, Object flags) {
        byte[] b = Extern.marshal(v, Extern.flagsOf(flags), rt);
        ((Io.Channel) chan).putBytes(b, 0, b.length);
        return Values.UNIT;
    }

    @Primitive({"caml_output_value_to_string", "caml_output_value_to_bytes"})
    public static Object toBytes(OCamlRuntime rt, Object v, Object flags) {
        return new MlString(Extern.marshal(v, Extern.flagsOf(flags), rt));
    }

    @Primitive("caml_output_value_to_buffer")
    public static Object toBuffer(OCamlRuntime rt, Object buf, Object ofs, Object len, Object v, Object flags) {
        // as extern.c: no compression into a caller-provided buffer
        byte[] b = Extern.marshal(v, Extern.flagsOf(flags) & ~Extern.COMPRESSED, rt);
        int l = (int) (long) (Long) len;
        if (b.length > l) throw MlError.failure("Marshal.to_buffer: buffer overflow");
        System.arraycopy(b, 0, ((MlString) buf).bytes, (int) (long) (Long) ofs, b.length);
        return (long) b.length;
    }

    @Primitive({"caml_input_value_from_string", "caml_input_value_from_bytes"})
    public static Object fromBytes(OCamlRuntime rt, Object s, Object ofs) {
        byte[] b = ((MlString) s).bytes;
        int o = (int) (long) (Long) ofs;
        if (o < 0 || o + 20 > b.length) throw MlError.failure("input_value: truncated object");
        return Intern.read(b, o, rt).value();
    }

    /** Size of the data part of a marshalled value, given its header (Marshal.data_size). */
    @Primitive("caml_marshal_data_size")
    public static Object dataSize(Object s, Object ofs) {
        byte[] b = ((MlString) s).bytes;
        int o = (int) (long) (Long) ofs;
        int magic = ((b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16) | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
        long headerLen;
        long dataLen;
        if (magic == 0x8495A6BE) {
            headerLen = 20;
            dataLen = ((b[o + 4] & 0xFFL) << 24) | ((b[o + 5] & 0xFF) << 16) | ((b[o + 6] & 0xFF) << 8) | (b[o + 7] & 0xFF);
        } else if (magic == 0x8495A6BF) {
            headerLen = 32;
            dataLen = 0;
            for (int i = 8; i < 16; i++) dataLen = (dataLen << 8) | (b[o + i] & 0xFF);
        } else if (magic == 0x8495A6BD) {
            // header length in byte 4, then the compressed data length as a base-128 number
            headerLen = b[o + 4] & 0x3F;
            dataLen = 0;
            int i = o + 5, c;
            do {
                c = b[i++] & 0xFF;
                dataLen = (dataLen << 7) | (c & 0x7F);
            } while ((c & 0x80) != 0);
        } else {
            throw MlError.failure("Marshal.data_size: bad object");
        }
        return (headerLen - 16) + dataLen; // relative to Marshal.header_size = 16
    }
}
