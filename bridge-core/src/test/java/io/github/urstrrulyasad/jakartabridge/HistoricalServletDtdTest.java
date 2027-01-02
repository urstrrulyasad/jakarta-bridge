package io.github.urstrrulyasad.jakartabridge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class HistoricalServletDtdTest {
    @TempDir Path dir;
    static final String COMMENT = "<!-- Historical example javax.jms.Queue -->\n";
    static final String NAME = "META-INF/web-app_2_3.dtd";

    Path fixture(String name, String dtd) throws IOException {
        Path p = Files.createTempFile(dir,"dtd-", ".jar");
        try(var out = new ZipOutputStream(Files.newOutputStream(p))) {
            out.putNextEntry(new ZipEntry(name));
            out.write(dtd.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return p;
    }

    @Test void unknownGrammarAndUnsafeConstructsNeverReceiveExemption() throws Exception {
        String arbitrary = COMMENT + "<!ELEMENT web-app EMPTY>\n<!ATTLIST web-app id ID #IMPLIED>";
        StringBuilder sameCounts = new StringBuilder(COMMENT);
        for(int i=0;i<77;i++) sameCounts.append("<!ELEMENT n").append(i).append(" EMPTY>\n");
        for(int i=0;i<77;i++) sameCounts.append("<!ATTLIST n").append(i).append(" id ID #IMPLIED>\n");
        var bridge = new JakartaBridge();
        for(String value : List.of(arbitrary,sameCounts.toString(),
                COMMENT + "<!ENTITY export SYSTEM \"file:///not-read\">",
                COMMENT + "<!ENTITY % a SYSTEM \"file:///not-read\">%a;",
                COMMENT + "<![INCLUDE[<!ELEMENT web-app EMPTY>]]>",
                COMMENT + "<?external process?>",
                COMMENT + "<!ELEMENT web<!-- split -->-app EMPTY>",
                "<!-- invalid -- comment javax.jms.Queue -->\n<!ELEMENT web-app EMPTY>",
                "<!-- unterminated javax.jms.Queue",
                COMMENT + "<!ELEMENT javax.jms.Queue EMPTY>",
                COMMENT + "<!ATTLIST app x CDATA \" javax.jms.Queue \">")) {
            assertFalse(HistoricalServletDtd.recognizes(NAME,value.getBytes(StandardCharsets.UTF_8)),value);
            Path input = fixture(NAME,value);
            assertFalse(bridge.scan(input).eligible());
            assertThrows(IOException.class, () -> bridge.transform(input,dir.resolve("forbidden.jar")));
            assertFalse(Files.exists(dir.resolve("forbidden.jar")));
        }
        assertFalse(HistoricalServletDtd.recognizes("META-INF/other.dtd",arbitrary.getBytes(StandardCharsets.UTF_8)));
        assertFalse(HistoricalServletDtd.recognizes(NAME,(COMMENT+" ".repeat(65536)).getBytes(StandardCharsets.UTF_8)));
    }
}
