package io.github.urstrrulyasad.jakartabridge;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Exact independently referenced type names in proven diagnostic-only bytecode contexts. */
final class LogDiagnosticNames {
    private static final Set<String> LEVELS = Set.of("trace", "debug", "info", "warn", "error", "fatal");
    private static final Pattern QUOTED = Pattern.compile("'([^']{1,512})'");
    private static final Pattern BRACKETED = Pattern.compile("\\[([^\\[\\]]{1,512})\\]");
    private static final int MAX_MESSAGE = 1024;

    private LogDiagnosticNames() {}

    /**
     * A quoted or bracketed message token is supported only when an independent exact type
     * literal in the same class is already subject to the ordinary remapper
     * and linkage verifier. Other occurrences of the string still go through
     * the existing conservative checks.
     */
    static ClassNode rewrite(ClassReader reader, Set<String> mappings) {
        char[] buffer = new char[reader.getMaxStringLength()];
        boolean candidate = false;
        for (int i = 1; i < reader.getItemCount(); i++) {
            int item = reader.getItem(i);
            if (item > 0 && reader.readByte(item - 1) == 8
                    && reader.readConst(i, buffer) instanceof String value
                    && value.length() <= MAX_MESSAGE && (value.contains("'javax.") || value.contains("[javax.") || JspVariableNames.candidate(value) || TerminalLogType.type(value) != null)) {
                candidate = true;
                break;
            }
        }
        if (!candidate) return null;
        ClassNode node = new ClassNode(Opcodes.ASM9);
        reader.accept(node, 0);
        Set<String> independentlyReferenced = new HashSet<>();
        Set<String> exceptionTypes = new HashSet<>();
        Set<String> terminalTypes = new HashSet<>(node.interfaces);
        if (node.superName != null) terminalTypes.add(node.superName);
        for (var method : node.methods) for (var insn : method.instructions) {
            // A CHECKCAST/INSTANCEOF is independently remapped and checked as
            // a real type reference. Extend only the exception-message proof.
            if (insn instanceof TypeInsnNode typed && (typed.getOpcode() == Opcodes.CHECKCAST
                    || typed.getOpcode() == Opcodes.INSTANCEOF)
                    && !NamespaceRules.internalName(typed.desc).equals(typed.desc)) {
                exceptionTypes.add(typed.desc);
                terminalTypes.add(typed.desc);
            }
            if (!(insn instanceof LdcInsnNode ldc)) continue;
            if (ldc.cst instanceof Type t && t.getSort() == Type.OBJECT)
                terminalTypes.add(t.getInternalName());
            String type = ldc.cst instanceof String s ? NamespaceRules.reflectiveType(s)
                    : ldc.cst instanceof Type t && t.getSort() == Type.OBJECT ? t.getInternalName() : null;
            if (type != null && !NamespaceRules.internalName(type).equals(type))
                independentlyReferenced.add(type);
        }
        exceptionTypes.addAll(independentlyReferenced);
        boolean changed = JspVariableNames.rewrite(node, mappings);
        for (var method : node.methods) for (var insn : method.instructions) {
            if (!(insn instanceof LdcInsnNode ldc) || !(ldc.cst instanceof String value)
                    || value.length() > MAX_MESSAGE || !NamespaceRules.containsLegacy(value)) continue;
            String terminal = TerminalLogType.type(value);
            if (terminal != null && terminalTypes.contains(terminal) && TerminalLogType.directLog(ldc)) {
                String mapped = NamespaceRules.internalName(terminal).replace('/', '.');
                String replacement = value.substring(0, value.length() - terminal.length()) + mapped;
                if (!NamespaceRules.containsLegacy(replacement)) {
                    ldc.cst = replacement;
                    mappings.add("Terminal logging type name: " + terminal.replace('/', '.') + " -> " + mapped);
                    changed = true;
                    continue;
                }
            }
            boolean logging = value.contains("'javax.") && insn.getNext() instanceof MethodInsnNode call
                    && call.getOpcode() == Opcodes.INVOKEINTERFACE && call.itf
                    && call.owner.equals("org/apache/commons/logging/Log")
                    && call.desc.equals("(Ljava/lang/Object;)V") && LEVELS.contains(call.name);
            boolean throwing = !logging && value.contains("[javax.") && ExceptionDiagnosticNames.isDirectThrow(ldc);
            if (!logging && !throwing) continue;
            Set<String> local = new HashSet<>();
            String replacement = rewriteMessage(value, logging ? independentlyReferenced : exceptionTypes, local,
                    logging ? QUOTED : BRACKETED,
                    logging ? "'" : "[", logging ? "'" : "]",
                    logging ? "Quoted logging type name: " : "Bracketed exception type name: ");
            if (!replacement.equals(value)) {
                ldc.cst = replacement;
                mappings.addAll(local);
                changed = true;
            }
        }
        return changed ? node : null;
    }

    private static String rewriteMessage(String value, Set<String> independentlyReferenced, Set<String> mappings,
                                         Pattern pattern, String opening, String closing, String label) {
        if (value.length() > MAX_MESSAGE || !NamespaceRules.containsLegacy(value)) return value;
        Matcher matcher = pattern.matcher(value);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String type = matcher.group(1);
            String internal = NamespaceRules.reflectiveType(type);
            if (type.startsWith("javax.") && internal != null && independentlyReferenced.contains(internal)
                    && type.equals(internal.replace('/', '.'))) {
                String mapped = NamespaceRules.internalName(internal).replace('/', '.');
                matcher.appendReplacement(result, Matcher.quoteReplacement(opening + mapped + closing));
                mappings.add(label + type + " -> " + mapped);
            }
        }
        matcher.appendTail(result);
        String replacement = result.toString();
        return NamespaceRules.containsLegacy(replacement) ? value : replacement;
    }
}
