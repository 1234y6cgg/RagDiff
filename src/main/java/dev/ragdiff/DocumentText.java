package dev.ragdiff;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import javax.xml.stream.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.zip.ZipInputStream;

final class DocumentText {
    private DocumentText() {}

    static String extract(String name,byte[] bytes) {
        Dataset.require(bytes.length>0 && bytes.length<=Input.LIMIT,"文件为空或超过 5 MiB");
        String file=name.toLowerCase(Locale.ROOT);
        String text;
        try {
            if (file.endsWith(".txt") || file.endsWith(".md") || file.endsWith(".markdown"))
                text=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            else if (file.endsWith(".pdf")) {
                try (var pdf=Loader.loadPDF(bytes)) {
                    Dataset.require(pdf.getNumberOfPages()<=100,"PDF 最多 100 页");
                    var stripper=new PDFTextStripper();
                    stripper.setSortByPosition(true);
                    text=stripper.getText(pdf);
                }
            } else if (file.endsWith(".docx")) text=word(bytes);
            else throw new IllegalArgumentException("请上传 UTF-8 TXT、Markdown、文本型 PDF 或 DOCX");
        } catch (IOException | XMLStreamException ex) {
            throw new IllegalArgumentException("文档解析失败，请检查编码、加密状态和文件格式");
        }
        text=text.replaceFirst("^\uFEFF","").replace("\r\n","\n").replace('\r','\n').strip();
        Dataset.require(!text.isBlank(),"未提取到文字，扫描件请先进行 OCR");
        return Dataset.text(text,60000,"文档正文");
    }

    // Read only body paragraphs. No external links, relationships, macros or embedded objects.
    private static String word(byte[] bytes) throws IOException, XMLStreamException {
        try (var zip=new ZipInputStream(new ByteArrayInputStream(bytes))) {
            int budget=12*1024*1024;
            for (int i=0;i<1000;i++) {
                var entry=zip.getNextEntry();
                if (entry==null) break;
                byte[] data=zip.readNBytes(budget+1);
                budget-=data.length;
                Dataset.require(budget>=0,"DOCX 解压内容过大，请拆分文档");
                if (!entry.getName().equals("word/document.xml")) continue;
                var factory=XMLInputFactory.newFactory();
                factory.setProperty(XMLInputFactory.SUPPORT_DTD,false);
                factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES,false);
                var xml=factory.createXMLStreamReader(new ByteArrayInputStream(data));
                var out=new StringBuilder();
                try {
                    while (xml.hasNext()) {
                        int event=xml.next();
                        if (event==XMLStreamConstants.START_ELEMENT && xml.getLocalName().equals("t"))
                            out.append(xml.getElementText());
                        if (event==XMLStreamConstants.END_ELEMENT && xml.getLocalName().equals("p"))
                            out.append('\n');
                        Dataset.require(out.length()<=60001,"文档超过 6 万字符，请拆分文档");
                    }
                    return out.toString();
                } finally { xml.close(); }
            }
        }
        throw new IOException("Missing Word body");
    }
}
