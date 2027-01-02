package io.github.urstrrulyasad.jakartabridge;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.*;

class XsdDocumentationTest {
    private static final String SCHEMA = """
        <?xml version="1.0" encoding="UTF-8"?>
        <xsd:schema xmlns:xsd="http://www.w3.org/2001/XMLSchema">
            <xsd:element name="sample" type="xsd:string">
                <xsd:annotation><xsd:documentation><![CDATA[Writes to the "javax.servlet.ServletOutputStream".]]></xsd:documentation></xsd:annotation>
            </xsd:element>
        </xsd:schema>""";

    @Test void onlyTheDocumentedTypeChanges() {
        var mappings = new HashSet<String>();
        byte[] output = XsdDocumentation.rewrite(SCHEMA.getBytes(StandardCharsets.UTF_8), mappings);
        assertEquals(SCHEMA.replace("javax.servlet.ServletOutputStream", "jakarta.servlet.ServletOutputStream"),
                new String(output, StandardCharsets.UTF_8));
        assertEquals(1, mappings.size());
    }

    @Test void neverChangesSchemaRulesOrAmbiguousReferences() {
        for (String xml : new String[] {
                SCHEMA.replace("type=\"xsd:string\"", "type=\"javax.servlet.ServletOutputStream\""),
                SCHEMA.replace("type=\"xsd:string\"", "type=\"jav&#97;x.servlet.ServletOutputStream\""),
                SCHEMA.replace("xsd:documentation", "xsd:appinfo"),
                SCHEMA.replace("javax.servlet.ServletOutputStream", "javax.servlet.ServletRequest"),
                SCHEMA.replace("Writes to the ", "Another javax.servlet.ServletRequest and "),
                SCHEMA.replace("<xsd:schema", "<!DOCTYPE schema [<!ENTITY xxe SYSTEM \"file:///unavailable\">]><xsd:schema"),
                SCHEMA.replace("<xsd:element", "<!-- \"javax.servlet.ServletOutputStream\" --><xsd:element")
        }) {
            var mappings = new HashSet<String>();
            assertThrows(IllegalArgumentException.class,
                    () -> XsdDocumentation.rewrite(xml.getBytes(StandardCharsets.UTF_8), mappings), xml);
            assertTrue(mappings.isEmpty());
        }
    }
}
