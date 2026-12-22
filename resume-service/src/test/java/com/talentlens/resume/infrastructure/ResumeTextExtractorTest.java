package com.talentlens.resume.infrastructure;

import static com.talentlens.resume.TestDocuments.docx;
import static com.talentlens.resume.TestDocuments.pdf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import com.talentlens.resume.infrastructure.ResumeTextExtractor.UnreadableResumeException;
import org.junit.jupiter.api.Test;

class ResumeTextExtractorTest {

    private static final List<String> LINES = List.of("Asha Rao", "Experience", "Engineer, Acme, Jan 2020 - Dec 2021");

    private final ResumeTextExtractor extractor = new ResumeTextExtractor();

    @Test
    void readsPdfLineByLine() throws IOException {
        byte[] file = pdf(LINES);

        assertThat(extractor.supportedType(file)).contains(ResumeTextExtractor.PDF);
        assertThat(extractor.extract(file).lines().map(String::strip).filter(line -> !line.isEmpty()))
                .containsExactlyElementsOf(LINES);
    }

    @Test
    void readsDocxLineByLine() throws IOException {
        byte[] file = docx(LINES);

        assertThat(extractor.supportedType(file)).contains(ResumeTextExtractor.DOCX);
        assertThat(extractor.extract(file).lines().map(String::strip).filter(line -> !line.isEmpty()))
                .containsExactlyElementsOf(LINES);
    }

    @Test
    void typeComesFromTheContent() {
        assertThat(extractor.supportedType("MZ not a resume".getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(extractor.supportedType("<html><body>hi</body></html>".getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(extractor.supportedType(new byte[0])).isEmpty();
    }

    @Test
    void refusesDamagedEmptyAndOversizedDocuments() throws IOException {
        byte[] truncated = Arrays.copyOf(docx(LINES), 400);
        assertThatThrownBy(() -> extractor.extract(truncated)).isInstanceOf(UnreadableResumeException.class);

        byte[] blank = pdf(List.of());
        assertThatThrownBy(() -> extractor.extract(blank)).isInstanceOf(UnreadableResumeException.class)
                .hasMessageContaining("no text");

        byte[] huge = docx(List.of("x".repeat(ResumeTextExtractor.MAX_CHARACTERS + 1)));
        assertThatThrownBy(() -> extractor.extract(huge)).isInstanceOf(UnreadableResumeException.class)
                .hasMessageContaining("too long");
    }
}
