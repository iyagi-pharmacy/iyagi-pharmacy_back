package com.iyagi.iyagipharmacy_back.domain.drug.importer;

import java.io.StringReader;
import java.util.ArrayList;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;

/** 허가 문서 XML의 절 제목과 본문을 원문 순서로 읽는다. */
final class PermitLabel {
    private PermitLabel() {}

    static String read(String raw) {
        if (raw == null || !raw.startsWith("<")) {
            return raw;
        }
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            var doc = factory.newDocumentBuilder().parse(new InputSource(new StringReader(raw)));
            var lines = new ArrayList<String>();
            collect(doc.getDocumentElement(), lines);
            return lines.isEmpty() ? null : String.join("\n", lines);
        } catch (Exception ex) {
            throw new IllegalArgumentException("허가 문서 XML을 읽을 수 없습니다.", ex);
        }
    }

    private static void collect(Node node, ArrayList<String> lines) {
        if (node instanceof Element element) {
            String title = element.getAttribute("title").strip();
            if (!title.isEmpty()) {
                lines.add(title);
            }
        } else if (node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE) {
            String content = node.getTextContent().strip();
            if (!content.isEmpty()) {
                lines.add(content);
            }
        }
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) {
            collect(child, lines);
        }
    }
}
