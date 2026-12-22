package com.talentlens.resume.infrastructure;

import java.io.IOException;
import java.util.Optional;

import org.apache.tika.Tika;
import org.apache.tika.exception.TikaException;
import org.apache.tika.exception.WriteLimitReachedException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.springframework.stereotype.Component;
import org.xml.sax.SAXException;

/** Reads the text of PDF and DOCX files with Apache Tika. */
@Component
public class ResumeTextExtractor {

    public static final String PDF = "application/pdf";
    public static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    /**
     * Far beyond any real resume. Stops a small file from expanding into gigabytes of text, and keeps
     * the ResumeParsed event under Kafka's 1 MB message limit.
     */
    static final int MAX_CHARACTERS = 100_000;

    private final AutoDetectParser parser = new AutoDetectParser();
    private final Tika detector = new Tika();

    /** Detects the type from the content; the file name and the client's Content-Type are not trusted. */
    public Optional<String> supportedType(byte[] file) {
        try (TikaInputStream in = TikaInputStream.get(file)) {
            String type = detector.detect(in);
            return PDF.equals(type) || DOCX.equals(type) ? Optional.of(type) : Optional.empty();
        } catch (IOException ex) {
            return Optional.empty();
        }
    }

    /** @throws UnreadableResumeException when the file is damaged, encrypted, too long or has no text */
    public String extract(byte[] file) {
        BodyContentHandler text = new BodyContentHandler(MAX_CHARACTERS);
        ParseContext context = new ParseContext();
        // No parser for embedded files: attachments and images inside a resume are ignored.
        context.set(org.apache.tika.parser.Parser.class, new org.apache.tika.parser.EmptyParser());
        try (TikaInputStream in = TikaInputStream.get(file)) {
            parser.parse(in, text, new Metadata(), context);
        } catch (SAXException | TikaException | IOException ex) {
            throw new UnreadableResumeException(WriteLimitReachedException.isWriteLimitReached(ex)
                    ? "The document is too long to be a resume."
                    : "The document is damaged, encrypted or not a readable PDF or DOCX.", ex);
        }
        // Postgres text columns cannot hold NUL, which some PDFs contain.
        String result = text.toString().replace("\u0000", "").strip();
        if (result.isEmpty()) {
            throw new UnreadableResumeException("The document contains no text; it may be a scanned image.", null);
        }
        return result;
    }

    public static class UnreadableResumeException extends RuntimeException {

        public UnreadableResumeException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
