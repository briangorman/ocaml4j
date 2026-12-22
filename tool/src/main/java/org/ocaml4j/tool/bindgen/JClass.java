package org.ocaml4j.tool.bindgen;

import java.lang.classfile.Annotation;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassSignature;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodSignature;
import java.lang.classfile.Signature;
import java.lang.classfile.TypeAnnotation;
import java.lang.classfile.attribute.InnerClassInfo;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.List;

/** A parsed class file: what bindgen needs from it. */
final class JClass {
    final String name;            // internal name, java/util/Map$Entry
    final ClassModel model;
    final ClassSignature signature;
    final boolean isPublic, isInterface, isAbstract, isFinal, isEnum, isStaticNested, isNested;
    final String outer;           // internal name of the enclosing class, or null
    final String simpleName;      // Entry
    final List<Method> methods = new ArrayList<>();
    final List<Field> fields = new ArrayList<>();

    record Method(String name, String descriptor, MethodSignature signature, boolean isPublic, boolean isProtected,
                  boolean isStatic, boolean isAbstract, boolean isFinal, boolean isVarargs, boolean isSynthetic,
                  boolean nullableResult, boolean[] nullableParams, String owner) {}

    record Field(String name, String descriptor, Signature signature, boolean isPublic, boolean isStatic,
                 boolean isFinal, boolean isEnumConstant, Object constant, boolean nullable) {}

    JClass(byte[] bytes) {
        model = ClassFile.of().parse(bytes);
        name = model.thisClass().asInternalName();
        var flags = model.flags();
        boolean pub = flags.has(AccessFlag.PUBLIC);
        boolean nested = false, staticNested = false;
        String outerName = null, simple = name.substring(name.lastIndexOf('/') + 1);
        var inner = model.findAttribute(Attributes.innerClasses());
        if (inner.isPresent()) {
            for (InnerClassInfo ic : inner.get().classes()) {
                if (ic.innerClass().asInternalName().equals(name)) {
                    nested = true;
                    pub = ic.flagsMask() != 0 && (ic.flagsMask() & ClassFile.ACC_PUBLIC) != 0;
                    staticNested = (ic.flagsMask() & ClassFile.ACC_STATIC) != 0;
                    outerName = ic.outerClass().map(c -> c.asInternalName()).orElse(null);
                    simple = ic.innerName().map(n -> n.stringValue()).orElse(null);
                }
            }
        }
        isNested = nested;
        isStaticNested = staticNested;
        outer = outerName;
        simpleName = simple;
        isPublic = pub && simple != null && (!nested || outerName != null);
        isInterface = flags.has(AccessFlag.INTERFACE);
        isAbstract = flags.has(AccessFlag.ABSTRACT);
        isFinal = flags.has(AccessFlag.FINAL);
        isEnum = flags.has(AccessFlag.ENUM);
        var sig = model.findAttribute(Attributes.signature());
        if (sig.isPresent()) {
            signature = sig.get().asClassSignature();
        } else {
            // java.lang.Object has no superclass; ClassSignature needs one, so it is recorded as itself (see superSig).
            Signature.ClassTypeSig sup = model.superclass().map(c -> Signature.ClassTypeSig.of(c.asSymbol()))
                    .orElse(Signature.ClassTypeSig.of(java.lang.constant.ClassDesc.of("java.lang.Object")));
            List<Signature.ClassTypeSig> ifs = model.interfaces().stream()
                    .map(c -> Signature.ClassTypeSig.of(c.asSymbol())).toList();
            signature = ClassSignature.of(sup, ifs.toArray(Signature.ClassTypeSig[]::new));
        }
        for (MethodModel m : model.methods()) {
            var mf = m.flags();
            String mname = m.methodName().stringValue();
            String desc = m.methodType().stringValue();
            MethodSignature ms = m.findAttribute(Attributes.signature()).map(s -> s.asMethodSignature())
                    .orElse(MethodSignature.parseFrom(desc));
            int nparams = java.lang.constant.MethodTypeDesc.ofDescriptor(desc).parameterCount();
            // A generic signature can omit synthetic parameters (inner class constructors): use the descriptor then.
            if (ms.arguments().size() != nparams) ms = MethodSignature.parseFrom(desc);
            boolean[] nullParams = new boolean[nparams];
            boolean nullResult = nullableAnnotated(m, nullParams);
            methods.add(new Method(mname, desc, ms, mf.has(AccessFlag.PUBLIC), mf.has(AccessFlag.PROTECTED),
                    mf.has(AccessFlag.STATIC), mf.has(AccessFlag.ABSTRACT), mf.has(AccessFlag.FINAL),
                    mf.has(AccessFlag.VARARGS), mf.has(AccessFlag.SYNTHETIC) || mf.has(AccessFlag.BRIDGE),
                    nullResult, nullParams, name));
        }
        for (FieldModel f : model.fields()) {
            var ff = f.flags();
            String desc = f.fieldType().stringValue();
            Signature s = f.findAttribute(Attributes.signature()).map(a -> a.asTypeSignature())
                    .orElse(Signature.parseFrom(desc));
            Object constant = f.findAttribute(Attributes.constantValue())
                    .map(c -> (Object) c.constant().constantValue()).orElse(null);
            fields.add(new Field(f.fieldName().stringValue(), desc, s, ff.has(AccessFlag.PUBLIC),
                    ff.has(AccessFlag.STATIC), ff.has(AccessFlag.FINAL), ff.has(AccessFlag.ENUM), constant,
                    false));
        }
    }

    /** The generic superclass, or null for java.lang.Object. */
    Signature.ClassTypeSig superSig() {
        return name.equals("java/lang/Object") ? null : signature.superclassSignature();
    }

    int typeParamCount() {
        return signature.typeParameters().size();
    }

    String binaryName() {
        return name.replace('/', '.');
    }

    private static boolean isNullableName(String descriptor) {
        String simple = descriptor.substring(descriptor.lastIndexOf('/') + 1).replace(";", "");
        return simple.equals("Nullable") || simple.equals("CheckForNull") || simple.equals("NullableDecl")
                || simple.equals("NullableType");
    }

    private static boolean anyNullable(List<Annotation> as) {
        for (Annotation a : as) if (isNullableName(a.className().stringValue())) return true;
        return false;
    }

    /** Declaration and type-use @Nullable annotations (JSpecify, JSR-305, JetBrains, Checker Framework). */
    private static boolean nullableAnnotated(MethodModel m, boolean[] params) {
        boolean result = false;
        var va = m.findAttribute(Attributes.runtimeVisibleAnnotations());
        if (va.isPresent()) result |= anyNullable(va.get().annotations());
        var ia = m.findAttribute(Attributes.runtimeInvisibleAnnotations());
        if (ia.isPresent()) result |= anyNullable(ia.get().annotations());
        var pv = m.findAttribute(Attributes.runtimeVisibleParameterAnnotations());
        if (pv.isPresent()) markParams(pv.get().parameterAnnotations(), params);
        var pi = m.findAttribute(Attributes.runtimeInvisibleParameterAnnotations());
        if (pi.isPresent()) markParams(pi.get().parameterAnnotations(), params);
        List<TypeAnnotation> tas = new ArrayList<>();
        m.findAttribute(Attributes.runtimeVisibleTypeAnnotations()).ifPresent(t -> tas.addAll(t.annotations()));
        m.findAttribute(Attributes.runtimeInvisibleTypeAnnotations()).ifPresent(t -> tas.addAll(t.annotations()));
        for (TypeAnnotation ta : tas) {
            if (!ta.targetPath().isEmpty()) continue; // annotation on a nested type, not the type itself
            if (!isNullableName(ta.annotation().className().stringValue())) continue;
            if (ta.targetInfo() instanceof TypeAnnotation.EmptyTarget e
                    && e.targetType() == TypeAnnotation.TargetType.METHOD_RETURN) {
                result = true;
            } else if (ta.targetInfo() instanceof TypeAnnotation.FormalParameterTarget fp
                    && fp.formalParameterIndex() < params.length) {
                params[fp.formalParameterIndex()] = true;
            }
        }
        return result;
    }

    private static void markParams(List<List<Annotation>> anns, boolean[] params) {
        // The list can be shorter than the descriptor (synthetic leading parameters): align to the end.
        int offset = params.length - anns.size();
        for (int i = 0; i < anns.size(); i++) {
            if (i + offset >= 0 && anyNullable(anns.get(i))) params[i + offset] = true;
        }
    }
}
