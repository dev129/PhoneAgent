import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

/**
 * Rewrites Java 8 lambdas (invokedynamic + LambdaMetafactory.metafactory) into plain classes, so
 * the old dx dexer never emits invoke-custom. Android's ART has no LambdaMetafactory.metafactory,
 * so an invoke-custom lambda crashes with NoSuchMethodError the first time that code runs.
 * D8 does this desugaring in a normal Gradle build; this build has no D8 (Google's Maven is
 * unreachable), so this tool does the same job for the classes that go into the APK.
 *
 * Usage: java -cp asm.jar:asm-tree.jar Desugar.java <classes dir>...   (rewrites in place)
 * Exits 1 if any invokedynamic it can't rewrite is left.
 */
public class Desugar {
    static final String LMF = "java/lang/invoke/LambdaMetafactory";
    static int rewritten = 0;
    static final List<String> left = new ArrayList<>();

    public static void main(String[] args) throws IOException {
        for (String dir : args) {
            List<Path> files;
            try (Stream<Path> s = Files.walk(Paths.get(dir))) {
                files = s.filter(p -> p.toString().endsWith(".class")).toList();
            }
            for (Path f : files) process(f);
        }
        System.out.println("desugar: rewrote " + rewritten + " lambdas");
        if (!left.isEmpty()) {
            System.err.println("desugar: invokedynamic left that Android can't run:");
            left.forEach(l -> System.err.println("  " + l));
            System.exit(1);
        }
    }

    static void process(Path file) throws IOException {
        ClassNode cn = new ClassNode();
        new ClassReader(Files.readAllBytes(file)).accept(cn, 0);
        boolean changed = false;
        boolean hostIsInterface = (cn.access & Opcodes.ACC_INTERFACE) != 0;
        int n = 0;
        Set<String> opened = new HashSet<>();
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode insn : m.instructions.toArray()) {
                if (!(insn instanceof InvokeDynamicInsnNode indy)) continue;
                Handle bsm = indy.bsm;
                if (!LMF.equals(bsm.getOwner()) || !"metafactory".equals(bsm.getName())) {
                    left.add(cn.name + "." + m.name + " uses " + bsm.getOwner() + "." + bsm.getName());
                    continue;
                }
                Type samType = (Type) indy.bsmArgs[0];
                Handle impl = (Handle) indy.bsmArgs[1];
                Type instType = (Type) indy.bsmArgs[2];
                String genName = cn.name + "$$Lambda$" + (n++);
                byte[] gen = generate(genName, indy, samType, impl, instType);
                Files.write(file.resolveSibling(genName.substring(genName.lastIndexOf('/') + 1) + ".class"), gen);
                String factoryDesc = indy.desc;
                m.instructions.set(insn, new MethodInsnNode(Opcodes.INVOKESTATIC, genName, "create", factoryDesc, false));
                if (impl.getOwner().equals(cn.name)) opened.add(impl.getName() + impl.getDesc());
                changed = true;
                rewritten++;
            }
        }
        if (!changed) return;
        // The generated class calls the lambda body directly, so it can't stay private.
        for (MethodNode m : cn.methods) {
            if (opened.contains(m.name + m.desc) && (m.access & Opcodes.ACC_PRIVATE) != 0) {
                m.access &= ~Opcodes.ACC_PRIVATE;
                if (hostIsInterface) m.access |= Opcodes.ACC_PUBLIC; // interface methods must be public or private
            }
        }
        ClassWriter cw = new ClassWriter(0);
        cn.accept(cw);
        Files.write(file, cw.toByteArray());
    }

    static byte[] generate(String name, InvokeDynamicInsnNode indy, Type samType, Handle impl, Type instType) {
        Type factory = Type.getMethodType(indy.desc);
        Type[] captured = factory.getArgumentTypes();
        String iface = factory.getReturnType().getInternalName();
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V1_8, Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC | Opcodes.ACC_SUPER, name, null, "java/lang/Object", new String[]{iface});
        for (int i = 0; i < captured.length; i++)
            cw.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "f" + i, captured[i].getDescriptor(), null, null).visitEnd();

        // constructor
        String ctorDesc = Type.getMethodDescriptor(Type.VOID_TYPE, captured);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PRIVATE, "<init>", ctorDesc, null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        int slot = 1;
        for (int i = 0; i < captured.length; i++) {
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitVarInsn(captured[i].getOpcode(Opcodes.ILOAD), slot);
            mv.visitFieldInsn(Opcodes.PUTFIELD, name, "f" + i, captured[i].getDescriptor());
            slot += captured[i].getSize();
        }
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();

        // static factory that replaces the invokedynamic
        mv = cw.visitMethod(Opcodes.ACC_STATIC, "create", indy.desc, null, null);
        mv.visitCode();
        mv.visitTypeInsn(Opcodes.NEW, name);
        mv.visitInsn(Opcodes.DUP);
        slot = 0;
        for (Type t : captured) { mv.visitVarInsn(t.getOpcode(Opcodes.ILOAD), slot); slot += t.getSize(); }
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, name, "<init>", ctorDesc, false);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();

        // the interface method
        mv = cw.visitMethod(Opcodes.ACC_PUBLIC, indy.name, samType.getDescriptor(), null, null);
        mv.visitCode();
        Type implType = Type.getMethodType(impl.getDesc());
        List<Type> implParams = new ArrayList<>();
        boolean isNew = impl.getTag() == Opcodes.H_NEWINVOKESPECIAL;
        if (isNew) {
            mv.visitTypeInsn(Opcodes.NEW, impl.getOwner());
            mv.visitInsn(Opcodes.DUP);
        }
        if (impl.getTag() == Opcodes.H_INVOKEVIRTUAL || impl.getTag() == Opcodes.H_INVOKEINTERFACE || impl.getTag() == Opcodes.H_INVOKESPECIAL)
            implParams.add(Type.getObjectType(impl.getOwner())); // receiver
        implParams.addAll(Arrays.asList(implType.getArgumentTypes()));

        int p = 0;
        for (int i = 0; i < captured.length; i++, p++) {
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitFieldInsn(Opcodes.GETFIELD, name, "f" + i, captured[i].getDescriptor());
            convert(mv, captured[i], implParams.get(p));
        }
        Type[] samArgs = samType.getArgumentTypes();
        Type[] instArgs = instType.getArgumentTypes();
        slot = 1;
        for (int i = 0; i < samArgs.length; i++, p++) {
            mv.visitVarInsn(samArgs[i].getOpcode(Opcodes.ILOAD), slot);
            slot += samArgs[i].getSize();
            Type from = samArgs[i];
            if (from.getSort() >= Type.ARRAY && !instArgs[i].equals(from)) { mv.visitTypeInsn(Opcodes.CHECKCAST, instArgs[i].getInternalName()); from = instArgs[i]; }
            convert(mv, from, implParams.get(p));
        }
        switch (impl.getTag()) {
            case Opcodes.H_INVOKESTATIC -> mv.visitMethodInsn(Opcodes.INVOKESTATIC, impl.getOwner(), impl.getName(), impl.getDesc(), impl.isInterface());
            case Opcodes.H_INVOKEINTERFACE -> mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, impl.getOwner(), impl.getName(), impl.getDesc(), true);
            case Opcodes.H_NEWINVOKESPECIAL -> mv.visitMethodInsn(Opcodes.INVOKESPECIAL, impl.getOwner(), "<init>", impl.getDesc(), false);
            // private instance methods are opened up to package access above, so a virtual call works
            default -> mv.visitMethodInsn(impl.isInterface() ? Opcodes.INVOKEINTERFACE : Opcodes.INVOKEVIRTUAL, impl.getOwner(), impl.getName(), impl.getDesc(), impl.isInterface());
        }
        Type implRet = isNew ? Type.getObjectType(impl.getOwner()) : implType.getReturnType();
        Type samRet = samType.getReturnType();
        if (samRet.getSort() == Type.VOID) {
            if (implRet.getSize() == 1) mv.visitInsn(Opcodes.POP); else if (implRet.getSize() == 2) mv.visitInsn(Opcodes.POP2);
            mv.visitInsn(Opcodes.RETURN);
        } else {
            if (implRet.getSort() == Type.VOID) mv.visitInsn(Opcodes.ACONST_NULL);
            else convert(mv, implRet, samRet);
            mv.visitInsn(samRet.getOpcode(Opcodes.IRETURN));
        }
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    /** Boxing, unboxing and casts between the lambda's interface types and its body's types. */
    static void convert(MethodVisitor mv, Type from, Type to) {
        if (from.equals(to)) return;
        boolean fromPrim = from.getSort() < Type.ARRAY, toPrim = to.getSort() < Type.ARRAY;
        if (fromPrim && !toPrim) {
            Type box = boxed(from);
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, box.getInternalName(), "valueOf", Type.getMethodDescriptor(box, from), false);
            if (!to.equals(box) && !"java/lang/Object".equals(to.getInternalName())) mv.visitTypeInsn(Opcodes.CHECKCAST, to.getInternalName());
        } else if (!fromPrim && toPrim) {
            Type box = boxed(to);
            String owner = (to.getSort() == Type.BOOLEAN || to.getSort() == Type.CHAR) ? box.getInternalName() : "java/lang/Number";
            mv.visitTypeInsn(Opcodes.CHECKCAST, owner);
            mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, owner, to.getClassName() + "Value", "()" + to.getDescriptor(), false);
        } else if (!fromPrim) {
            if (!"java/lang/Object".equals(to.getInternalName())) mv.visitTypeInsn(Opcodes.CHECKCAST, to.getInternalName());
        } else {
            throw new IllegalStateException("primitive widening " + from + " -> " + to + " not supported");
        }
    }

    static Type boxed(Type t) {
        return Type.getObjectType(switch (t.getSort()) {
            case Type.BOOLEAN -> "java/lang/Boolean";
            case Type.CHAR -> "java/lang/Character";
            case Type.BYTE -> "java/lang/Byte";
            case Type.SHORT -> "java/lang/Short";
            case Type.INT -> "java/lang/Integer";
            case Type.FLOAT -> "java/lang/Float";
            case Type.LONG -> "java/lang/Long";
            case Type.DOUBLE -> "java/lang/Double";
            default -> throw new IllegalArgumentException(t.toString());
        });
    }
}
