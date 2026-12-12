package com.example.lancerpick.product.media;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class MediaInspectorTests {
    static byte[] png(int width, int height) throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", out);
        return out.toByteArray();
    }

    static byte[] jpeg(int width, int height) throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "jpg", out);
        return out.toByteArray();
    }

    /** VP8X 확장 헤더만 있는 WebP. 크기 판정은 헤더만 읽는다. */
    static byte[] webp(int width, int height) {
        byte[] h = new byte[40];
        System.arraycopy("RIFF".getBytes(StandardCharsets.US_ASCII), 0, h, 0, 4);
        System.arraycopy("WEBPVP8X".getBytes(StandardCharsets.US_ASCII), 0, h, 8, 8);
        h[16] = 10;
        int w = width - 1;
        int ht = height - 1;
        h[24] = (byte) w;
        h[25] = (byte) (w >> 8);
        h[26] = (byte) (w >> 16);
        h[27] = (byte) ht;
        h[28] = (byte) (ht >> 8);
        h[29] = (byte) (ht >> 16);
        return h;
    }

    @Test
    void acceptsJpegPngWebpWithinDimensions() throws Exception {
        assertThat(MediaInspector.image(png(20, 10)))
                .hasValueSatisfying(d -> assertThat(d.contentType()).isEqualTo("image/png"));
        assertThat(MediaInspector.image(jpeg(30, 40)))
                .hasValueSatisfying(d -> assertThat(d.servedType()).isEqualTo("image/jpeg"));
        assertThat(MediaInspector.image(webp(1600, 900)))
                .hasValueSatisfying(d -> assertThat(d.contentType()).isEqualTo("image/webp"));
    }

    @Test
    void rejectsOversizedSvgGifAndHtml() throws Exception {
        assertThat(MediaInspector.image(png(4001, 10))).isEmpty();
        assertThat(MediaInspector.image(webp(10, 4001))).isEmpty();
        assertThat(MediaInspector.image("<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".getBytes()))
                .isEmpty();
        assertThat(MediaInspector.image("GIF89a....".getBytes())).isEmpty();
        assertThat(MediaInspector.image("<html><script>alert(1)</script>".getBytes()))
                .isEmpty();
    }

    @Test
    void attachmentsNeedMatchingExtensionAndContent() throws Exception {
        byte[] pdf = "%PDF-1.7\n...".getBytes(StandardCharsets.US_ASCII);
        assertThat(MediaInspector.attachment(pdf, "견적서.PDF")).hasValueSatisfying(d -> {
            assertThat(d.contentType()).isEqualTo("application/pdf");
            assertThat(d.servedType()).isEqualTo("application/octet-stream");
        });
        assertThat(MediaInspector.attachment(pdf, "견적서.docx")).isEmpty();
        byte[] zip = {0x50, 0x4B, 0x03, 0x04, 0, 0};
        assertThat(MediaInspector.attachment(zip, "문서.docx")).isPresent();
        assertThat(MediaInspector.attachment(zip, "문서.hwpx")).isPresent();
        assertThat(MediaInspector.attachment(zip, "run.exe")).isEmpty();
        assertThat(MediaInspector.attachment("안내문입니다".getBytes(StandardCharsets.UTF_8), "안내.txt"))
                .isPresent();
        assertThat(MediaInspector.attachment(new byte[] {'M', 'Z', 0, 0}, "안내.txt"))
                .isEmpty();
        assertThat(MediaInspector.attachment("<html>".getBytes(), "page.html")).isEmpty();
        assertThat(MediaInspector.attachment(png(2, 2), "그림.png")).isPresent();
        assertThat(MediaInspector.attachment(png(2, 2), "그림.pdf")).isEmpty();
        assertThat(MediaInspector.attachment(pdf, "확장자없음")).isEmpty();
    }

    @Test
    void imageTokensMustFillTheWholeLine() {
        String a = "0f8fad5b-d9cb-469f-a165-70867728950e";
        String b = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
        String text = "소개\n[사진:" + a + "]\n  [사진:" + b + "]  \n문장 중간 [사진:" + a + "] 은 글자\n[사진:" + a + "]\n[사진:"
                + a.toUpperCase() + "]";
        assertThat(ImageTokens.ids(text)).containsExactly(a, b);
    }

    @Test
    void originalNameDropsPathsAndControlCharacters() {
        assertThat(ProductMediaUploadService.originalName("C:\\temp\\..\\견적서.pdf", ProductMediaKind.ATTACHMENT))
                .isEqualTo("견적서.pdf");
        assertThat(ProductMediaUploadService.originalName("../../etc/passwd", ProductMediaKind.ATTACHMENT))
                .isEqualTo("passwd");
        assertThat(ProductMediaUploadService.originalName("a\u0000b\u202E.txt", ProductMediaKind.ATTACHMENT))
                .isEqualTo("ab.txt");
        assertThat(ProductMediaUploadService.originalName("...", ProductMediaKind.IMAGE))
                .isEqualTo("image");
        String longName = "가".repeat(300) + ".pdf";
        String trimmed = ProductMediaUploadService.originalName(longName, ProductMediaKind.ATTACHMENT);
        assertThat(trimmed.codePointCount(0, trimmed.length())).isEqualTo(255);
        assertThat(trimmed).endsWith(".pdf");
    }
}
