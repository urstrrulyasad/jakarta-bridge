package io.github.urstrrulyasad.jakartabridge;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;

import java.util.*;

/** Narrow source-style array type evidence for TagExtraInfo's VariableInfo constructor. */
final class JspVariableNames {
    private JspVariableNames() {}

    static boolean candidate(String value) {
        return value.length() <= 1024 && value.endsWith("[]")
                && (value.startsWith("javax.") || value.startsWith("jakarta."));
    }

    private static String element(String value) {
        if (value.length() > 1024) return null;
        int end = value.length(), dimensions = 0;
        while (end >= 2 && value.substring(end - 2, end).equals("[]")) {
            end -= 2;
            if (++dimensions > 255) return null;
        }
        String type = value.substring(0, end);
        if (!NamespaceRules.validBinaryName(type) || !(type.startsWith("javax.") || type.startsWith("jakarta.")))
            return null;
        return type.replace('.', '/');
    }

    private static boolean variableConstructor(AbstractInsnNode argument, String namespace) {
        AbstractInsnNode declare = argument.getNext();
        if (declare == null || (declare.getOpcode() != Opcodes.ICONST_0 && declare.getOpcode() != Opcodes.ICONST_1))
            return false;
        AbstractInsnNode scope = declare.getNext();
        if (scope == null || scope.getOpcode() < Opcodes.ICONST_0 || scope.getOpcode() > Opcodes.ICONST_2)
            return false;
        return scope.getNext() instanceof MethodInsnNode init && init.getOpcode() == Opcodes.INVOKESPECIAL
                && !init.itf && init.owner.equals(namespace + "/servlet/jsp/tagext/VariableInfo")
                && init.name.equals("<init>") && init.desc.equals("(Ljava/lang/String;Ljava/lang/String;ZI)V");
    }

    private static List<LdcInsnNode> provedArrays(ClassNode node) {
        String ns;
        if ("javax/servlet/jsp/tagext/TagExtraInfo".equals(node.superName)) ns = "javax";
        else if ("jakarta/servlet/jsp/tagext/TagExtraInfo".equals(node.superName)) ns = "jakarta";
        else return List.of();
        String descriptor = "(L" + ns + "/servlet/jsp/tagext/TagData;)[L" + ns + "/servlet/jsp/tagext/VariableInfo;";
        List<LdcInsnNode> result = new ArrayList<>();
        for (MethodNode method : node.methods) {
            if (!method.name.equals("getVariableInfo") || !method.desc.equals(descriptor)
                    || (method.access & Opcodes.ACC_STATIC) != 0 || method.instructions.size() > 8192) continue;
            Set<Integer> slots = new HashSet<>();
            for (AbstractInsnNode insn : method.instructions) {
                if (!(insn instanceof LdcInsnNode ldc) || !(ldc.cst instanceof String value)
                        || !candidate(value) || element(value) == null) continue;
                if (variableConstructor(ldc, ns)) result.add(ldc);
                else if (ldc.getNext() instanceof VarInsnNode store && store.getOpcode() == Opcodes.ASTORE
                        && store.var >= 2) slots.add(store.var);
            }
            // Keep the dedicated-local proof bounded even for hostile bytecode.
            if (slots.size() > 16) continue;
            for (int slot : slots) {
                List<LdcInsnNode> arrays = new ArrayList<>();
                boolean loaded = false, valid = true;
                for (AbstractInsnNode insn : method.instructions) {
                    if (insn instanceof IincInsnNode increment && increment.var == slot) { valid = false; break; }
                    if (!(insn instanceof VarInsnNode variable)) continue;
                    int opcode = variable.getOpcode();
                    if (variable.var == slot - 1 && (opcode == Opcodes.LSTORE || opcode == Opcodes.DSTORE
                            || opcode == Opcodes.LLOAD || opcode == Opcodes.DLOAD)) { valid = false; break; }
                    if (variable.var != slot) continue;
                    if (opcode == Opcodes.ALOAD && variableConstructor(variable, ns)) loaded = true;
                    else if (opcode == Opcodes.ASTORE) {
                        AbstractInsnNode previous = variable.getPrevious();
                        if (previous != null && previous.getOpcode() == Opcodes.ACONST_NULL) continue;
                        if (!(previous instanceof LdcInsnNode ldc) || !(ldc.cst instanceof String value)
                                || element(value) == null) { valid = false; break; }
                        if (candidate(value)) arrays.add(ldc);
                    } else { valid = false; break; }
                }
                if (valid && loaded) result.addAll(arrays);
            }
        }
        return result;
    }

    static boolean rewrite(ClassNode node, Set<String> mappings) {
        boolean changed = false;
        for (LdcInsnNode ldc : provedArrays(node)) {
            String value = (String) ldc.cst;
            String type = element(value);
            String mapped = NamespaceRules.internalName(type);
            if (!mapped.equals(type)) {
                String replacement = mapped.replace('/', '.') + value.substring(type.length());
                ldc.cst = replacement;
                mappings.add("JSP VariableInfo array type: " + value + " -> " + replacement);
                changed = true;
            }
        }
        return changed;
    }

    static Set<String> references(ClassReader reader) {
        if (!"jakarta/servlet/jsp/tagext/TagExtraInfo".equals(reader.getSuperName()))
            return Set.of();
        ClassNode node = new ClassNode(Opcodes.ASM9);
        reader.accept(node, 0);
        Set<String> result = new TreeSet<>();
        for (LdcInsnNode ldc : provedArrays(node)) {
            String type = element((String) ldc.cst);
            if (type.startsWith("jakarta/")) result.add(type);
        }
        return result;
    }
}
