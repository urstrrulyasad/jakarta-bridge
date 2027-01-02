package io.github.urstrrulyasad.jakartabridge;

import java.util.List;
import java.util.Set;

/** Java EE namespace allowlist. Never replace all javax packages. */
public final class NamespaceRules {
    private NamespaceRules() {}
    private static final List<String> MOVED = List.of(
        "activation", "batch", "decorator", "ejb", "el", "enterprise", "faces",
        "inject", "interceptor", "jms", "json", "mail", "persistence", "resource",
        "security/auth/message", "security/enterprise", "security/jacc", "servlet", "transaction",
        "validation", "websocket", "ws/rs", "xml/bind", "xml/soap", "xml/ws",
        "jws", "annotation/security", "annotation/sql");
    private static final Set<String> ANNOTATIONS = Set.of("PostConstruct", "PreDestroy",
        "Resource", "Resources", "Generated", "ManagedBean", "Priority");

    public static String internalName(String name) {
        if (!name.startsWith("javax/") || matches(name, "javax/transaction/xa")) return name;
        String suffix = name.substring(6);
        if (MOVED.stream().anyMatch(p -> matches(suffix, p))
            || ANNOTATIONS.stream().anyMatch(a -> suffix.equals("annotation/" + a)
                || suffix.startsWith("annotation/" + a + "$"))) return "jakarta/" + suffix;
        return name;
    }
    private static boolean matches(String name, String prefix) {
        return name.equals(prefix) || name.startsWith(prefix + "/");
    }
    public static String binaryName(String name) {
        return internalName(name.replace('.', '/')).replace('/', '.');
    }
    /** Preserve the conservative ASCII namespace grammar without recursive regex matching. */
    static boolean validBinaryName(String name) {
        if (name.isEmpty() || name.length() > 1024) return false;
        boolean first = true;
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (ch > 127) return false;
            if (ch == '.' && !first) {
                first = true;
            } else if (first ? Character.isJavaIdentifierStart(ch) : Character.isJavaIdentifierPart(ch)) {
                if (Character.isIdentifierIgnorable(ch)) return false;
                first = false;
            } else return false;
        }
        return !first;
    }

    // Constant values shared by javax Servlet 4.0 and Jakarta Servlet 6.1:
    // RequestDispatcher, AsyncContext and ServletContext. Not package prefixes.
    private static final Set<String> SERVLET_ATTRIBUTES = Set.of(
        "forward.request_uri", "forward.context_path", "forward.mapping",
        "forward.path_info", "forward.servlet_path", "forward.query_string",
        "include.request_uri", "include.context_path", "include.mapping",
        "include.path_info", "include.servlet_path", "include.query_string",
        "error.exception", "error.exception_type", "error.message", "error.request_uri",
        "error.servlet_name", "error.status_code",
        "async.request_uri", "async.context_path", "async.mapping", "async.path_info",
        "async.servlet_path", "async.query_string", "context.tempdir", "context.orderedLibs",
        // Jakarta Servlet 6.1, SSL Attributes (section 3.11), and legacy Servlet 4.0.
        "request.X509Certificate", "request.ssl_session_id",
        // Shared keys from JSTL 1.2 / Jakarta Tags 3.0.2 Config.
        "jsp.jstl.fmt.locale", "jsp.jstl.fmt.fallbackLocale", "jsp.jstl.fmt.localizationContext",
        "jsp.jstl.fmt.timeZone", "jsp.jstl.sql.dataSource", "jsp.jstl.sql.maxRows");

    static String servletAttribute(String value) {
        String prefix = "javax.servlet.";
        if (value.startsWith(prefix) && SERVLET_ATTRIBUTES.contains(value.substring(prefix.length())))
            return "jakarta.servlet." + value.substring(prefix.length());
        return value;
    }

    static boolean jakartaServletAttribute(String value) {
        String prefix = "jakarta.servlet.";
        return value.startsWith(prefix) && SERVLET_ATTRIBUTES.contains(value.substring(prefix.length()));
    }

    // ManagedTask property values shared by javax Concurrency 1.1 and Jakarta Concurrency 3.0.3.
    // The other two ManagedTask constants are unqualified values, not namespace keys.
    private static final Set<String> MANAGED_TASK_PROPERTIES = Set.of(
            "IDENTITY_NAME", "LONGRUNNING_HINT", "TRANSACTION");

    static String managedTaskProperty(String value) {
        String prefix = "javax.enterprise.concurrent.";
        if (value.startsWith(prefix) && MANAGED_TASK_PROPERTIES.contains(value.substring(prefix.length())))
            return "jakarta.enterprise.concurrent." + value.substring(prefix.length());
        return value;
    }

    static boolean jakartaManagedTaskProperty(String value) {
        String prefix = "jakarta.enterprise.concurrent.";
        return value.startsWith(prefix) && MANAGED_TASK_PROPERTIES.contains(value.substring(prefix.length()));
    }

    // Standard BindingProvider context keys, statically confirmed in JAX-WS
    // API 2.3.1 and the Jakarta EE 10 XML Web Services API.
    private static final Set<String> BINDING_PROVIDER_PROPERTIES = Set.of(
            "security.auth.username", "security.auth.password",
            "service.endpoint.address", "session.maintain",
            "soap.http.soapaction.use", "soap.http.soapaction.uri");

    static String bindingProviderProperty(String value) {
        String prefix = "javax.xml.ws.";
        return value.startsWith(prefix) && BINDING_PROVIDER_PROPERTIES.contains(value.substring(prefix.length()))
                ? "jakarta.xml.ws." + value.substring(prefix.length()) : value;
    }

    static boolean jakartaBindingProviderProperty(String value) {
        String prefix = "jakarta.xml.ws.";
        return value.startsWith(prefix) && BINDING_PROVIDER_PROPERTIES.contains(value.substring(prefix.length()));
    }

    // Exact portable Persistence configuration properties and hints from the
    // Jakarta Persistence 3.1 and 3.2 specifications. The 3.1 introduction
    // explicitly describes the property namespace rename in 3.0. Do not
    // map arbitrary provider-specific or misspelled javax.persistence keys.
    private static final Set<String> PERSISTENCE_PROPERTIES = Set.of(
        "bean.manager", "cache.retrieveMode", "cache.storeMode",
        "database-major-version", "database-minor-version", "database-product-name",
        "fetchgraph", "jdbc.driver", "jdbc.password",
        "jdbc.url", "jdbc.user", "jtaDataSource",
        "loadgraph", "lock.scope", "lock.timeout",
        "nonJtaDataSource", "provider", "query.timeout",
        "schema-generation.connection", "schema-generation.create-database-schemas", "schema-generation.create-script-source",
        "schema-generation.create-source", "schema-generation.database.action", "schema-generation.drop-script-source",
        "schema-generation.drop-source", "schema-generation.scripts.action", "schema-generation.scripts.create-target",
        "schema-generation.scripts.drop-target", "sharedCache.mode", "sql-load-script-source",
        "transactionType", "validation.factory", "validation.group.pre-persist",
        "validation.group.pre-remove", "validation.group.pre-update", "validation.mode");

    static String persistenceProperty(String value) {
        String prefix = "javax.persistence.";
        return value.startsWith(prefix) && PERSISTENCE_PROPERTIES.contains(value.substring(prefix.length()))
                ? "jakarta.persistence." + value.substring(prefix.length()) : value;
    }

    static boolean jakartaPersistenceProperty(String value) {
        String prefix = "jakarta.persistence.";
        return value.startsWith(prefix) && PERSISTENCE_PROPERTIES.contains(value.substring(prefix.length()));
    }

    // Default message keys shared by the 22 standard constraint annotations in
    // Bean Validation 2.0.1.Final and Jakarta Validation 3.0.2.
    private static final Set<String> VALIDATION_CONSTRAINTS = Set.of(
            "AssertFalse", "AssertTrue", "DecimalMax", "DecimalMin", "Digits", "Email",
            "Future", "FutureOrPresent", "Max", "Min", "Negative", "NegativeOrZero",
            "NotBlank", "NotEmpty", "NotNull", "Null", "Past", "PastOrPresent",
            "Pattern", "Positive", "PositiveOrZero", "Size");
    private static final String LEGACY_VALIDATION = "javax.validation.constraints.";
    private static final String JAKARTA_VALIDATION = "jakarta.validation.constraints.";

    private static boolean validationKey(String key, String prefix) {
        return key.length() > prefix.length() + 8 && key.startsWith(prefix) && key.endsWith(".message")
                && VALIDATION_CONSTRAINTS.contains(key.substring(prefix.length(), key.length() - 8));
    }

    static String validationBundleKey(String value) {
        return validationKey(value, LEGACY_VALIDATION)
                ? JAKARTA_VALIDATION + value.substring(LEGACY_VALIDATION.length()) : value;
    }

    static String validationMessage(String value) {
        if (value.length() >= 2 && value.startsWith("{") && value.endsWith("}")) {
            String key = value.substring(1, value.length() - 1);
            return "{" + validationBundleKey(key) + "}";
        }
        return value;
    }

    static boolean jakartaValidationMessage(String value) {
        return value.length() >= 2 && value.startsWith("{") && value.endsWith("}")
                && validationKey(value.substring(1, value.length() - 1), JAKARTA_VALIDATION);
    }

    /** Exact binary/internal names, Class.forName array names and object descriptors only. */
    static String reflectiveType(String value) {
        int dimensions = 0;
        while (dimensions < value.length() && value.charAt(dimensions) == '[') dimensions++;
        if (dimensions > 255) return null;
        String name = value;
        if (value.startsWith("L", dimensions) && value.endsWith(";")) {
            name = value.substring(dimensions + 1, value.length() - 1);
            if (dimensions == 0 && name.indexOf('.') >= 0) return null;
        } else if (dimensions != 0) return null;
        if (!name.startsWith("javax.") && !name.startsWith("javax/") &&
            !name.startsWith("jakarta.") && !name.startsWith("jakarta/")) return null;
        if (name.indexOf('.') >= 0 && name.indexOf('/') >= 0) return null;
        return validBinaryName(name.replace('/', '.')) ? name.replace('.', '/') : null;
    }

    private static final java.util.regex.Pattern LEGACY_TOKEN =
            java.util.regex.Pattern.compile("javax[./][A-Za-z0-9_$./]+");

    static boolean containsLegacy(String value) {
        // Tokenize rather than blindly replacing substrings (e.g. javax.sql and javax.crypto).
        var matcher = LEGACY_TOKEN.matcher(value);
        while (matcher.find()) {
            String s = matcher.group();
            if (!internalName(s.replace('.', '/')).equals(s.replace('.', '/'))) return true;
        }
        return false;
    }
}
