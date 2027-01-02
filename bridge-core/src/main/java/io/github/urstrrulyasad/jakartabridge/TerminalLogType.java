package io.github.urstrrulyasad.jakartabridge;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;

import java.util.Set;

/** Terminal unquoted type name in a fresh unaliased logging string construction. */
final class TerminalLogType {
    private static final Set<String> BUILDERS = Set.of("java/lang/StringBuilder", "java/lang/StringBuffer");
    private static final Set<String> LEVELS = Set.of("trace", "debug", "info", "warn", "error", "fatal");
    private TerminalLogType() {}

    static String type(String value) {
        if (value.length() > 1024) return null;
        int offset = Math.max(value.lastIndexOf(' '), value.lastIndexOf('\t')) + 1;
        if (offset == 0 || offset == value.length()) return null;
        String token = value.substring(offset);
        if (!token.startsWith("javax.") || !NamespaceRules.validBinaryName(token)) return null;
        String name = token.replace('.', '/');
        return NamespaceRules.internalName(name).equals(name) ? null : name;
    }

    private static boolean call(AbstractInsnNode node, int opcode, String owner, String name, String descriptor) {
        return node instanceof MethodInsnNode call && call.getOpcode() == opcode && !call.itf
                && call.owner.equals(owner) && call.name.equals(name) && call.desc.equals(descriptor);
    }

    static boolean directLog(LdcInsnNode literal) {
        AbstractInsnNode next = literal.getNext();
        if (!(next instanceof MethodInsnNode append) || !BUILDERS.contains(append.owner)) return false;
        String builder = append.owner, appendDescriptor = "(Ljava/lang/String;)L" + builder + ";";
        if (!call(append, Opcodes.INVOKEVIRTUAL, builder, "append", appendDescriptor)) return false;
        AbstractInsnNode toString = append.getNext();
        if (!call(toString, Opcodes.INVOKEVIRTUAL, builder, "toString", "()Ljava/lang/String;")) return false;
        if (!(toString.getNext() instanceof MethodInsnNode log) || log.getOpcode() != Opcodes.INVOKEINTERFACE
                || !log.itf || !log.owner.equals("org/apache/commons/logging/Log")
                || !LEVELS.contains(log.name) || !log.desc.equals("(Ljava/lang/Object;)V")) return false;

        // Only an uninterrupted fresh builder with bounded plain String appends.
        // No aliases, fields, local builder values, calls computing arguments,
        // alternate result consumers, labels, jumps or exception constructors.
        AbstractInsnNode cursor = literal.getPrevious();
        int count = 0;
        while (call(cursor, Opcodes.INVOKEVIRTUAL, builder, "append", appendDescriptor)) {
            if (++count > 16) return false;
            AbstractInsnNode arg = cursor.getPrevious();
            if (!(arg instanceof LdcInsnNode ldc && ldc.cst instanceof String)
                    && !(arg instanceof VarInsnNode load && load.getOpcode() == Opcodes.ALOAD)) return false;
            cursor = arg.getPrevious();
        }
        if (!call(cursor, Opcodes.INVOKESPECIAL, builder, "<init>", "()V")) return false;
        cursor = cursor.getPrevious();
        if (cursor == null || cursor.getOpcode() != Opcodes.DUP) return false;
        return cursor.getPrevious() instanceof TypeInsnNode allocation
                && allocation.getOpcode() == Opcodes.NEW && allocation.desc.equals(builder);
    }
}
