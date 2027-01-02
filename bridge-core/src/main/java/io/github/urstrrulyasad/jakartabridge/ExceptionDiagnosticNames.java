package io.github.urstrrulyasad.jakartabridge;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.util.Set;

/** Recognizes a small, unaliased StringBuilder-to-standard-exception throw sequence. */
final class ExceptionDiagnosticNames {
    private static final String BUILDER = "java/lang/StringBuilder";
    private static final String APPEND_STRING = "(Ljava/lang/String;)Ljava/lang/StringBuilder;";
    private static final String APPEND_OBJECT = "(Ljava/lang/Object;)Ljava/lang/StringBuilder;";
    private static final Set<String> EXCEPTIONS = Set.of("java/lang/IllegalStateException",
            "java/lang/IllegalArgumentException", "java/lang/UnsupportedOperationException");
    private ExceptionDiagnosticNames() {}

    /**
     * The candidate must be the final append(String) of a fresh builder. The
     * builder's only preceding uses are a bounded chain of ordinary append
     * operations, and its result is passed immediately to a fresh standard
     * exception constructor and thrown. Labels, frames, alternate consumers,
     * local builder variables, custom exceptions and other instructions break
     * the pattern. No data flowing through a runtime API call is reclassified.
     */
    static boolean isDirectThrow(LdcInsnNode literal) {
        AbstractInsnNode append = literal.getNext();
        if (!append(append, APPEND_STRING)) return false;
        AbstractInsnNode toString = append.getNext();
        if (!call(toString, Opcodes.INVOKEVIRTUAL, BUILDER, "toString", "()Ljava/lang/String;"))
            return false;
        AbstractInsnNode constructor = toString.getNext();
        String descriptor = "(Ljava/lang/String;)V";
        if (constructor instanceof VarInsnNode load && load.getOpcode() == Opcodes.ALOAD) {
            constructor = constructor.getNext();
            descriptor = "(Ljava/lang/String;Ljava/lang/Throwable;)V";
        }
        if (!(constructor instanceof MethodInsnNode init) || !EXCEPTIONS.contains(init.owner)
                || !call(init, Opcodes.INVOKESPECIAL, init.owner, "<init>", descriptor)
                || !opcode(init.getNext(), Opcodes.ATHROW)) return false;

        AbstractInsnNode cursor = literal.getPrevious();
        int priorAppends = 0;
        while (append(cursor, APPEND_STRING) || append(cursor, APPEND_OBJECT)) {
            if (++priorAppends > 16) return false;
            boolean object = append(cursor, APPEND_OBJECT);
            AbstractInsnNode argument = cursor.getPrevious();
            if (argument instanceof LdcInsnNode ldc && ldc.cst instanceof String) {
                cursor = argument.getPrevious();
            } else if (object && argument instanceof VarInsnNode load && load.getOpcode() == Opcodes.ALOAD) {
                cursor = argument.getPrevious();
            } else if (object && argument instanceof FieldInsnNode field
                    && field.getOpcode() == Opcodes.GETFIELD
                    && (field.desc.startsWith("L") || field.desc.startsWith("["))
                    && field.getPrevious() instanceof VarInsnNode load && load.getOpcode() == Opcodes.ALOAD) {
                cursor = load.getPrevious();
            } else return false;
        }
        if (!call(cursor, Opcodes.INVOKESPECIAL, BUILDER, "<init>", "()V")) return false;
        cursor = cursor.getPrevious();
        if (!opcode(cursor, Opcodes.DUP)) return false;
        cursor = cursor.getPrevious();
        if (!allocation(cursor, BUILDER)) return false;
        cursor = cursor.getPrevious();
        if (!opcode(cursor, Opcodes.DUP)) return false;
        cursor = cursor.getPrevious();
        return allocation(cursor, init.owner);
    }

    private static boolean opcode(AbstractInsnNode node, int opcode) {
        return node != null && node.getOpcode() == opcode;
    }

    private static boolean allocation(AbstractInsnNode node, String owner) {
        return node instanceof TypeInsnNode allocation && allocation.getOpcode() == Opcodes.NEW
                && owner.equals(allocation.desc);
    }

    private static boolean append(AbstractInsnNode node, String descriptor) {
        return call(node, Opcodes.INVOKEVIRTUAL, BUILDER, "append", descriptor);
    }

    private static boolean call(AbstractInsnNode node, int opcode, String owner, String name, String descriptor) {
        return node instanceof MethodInsnNode call && call.getOpcode() == opcode && !call.itf
                && owner.equals(call.owner) && name.equals(call.name) && descriptor.equals(call.desc);
    }
}
