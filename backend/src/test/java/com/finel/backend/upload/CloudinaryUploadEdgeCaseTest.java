package com.finel.backend.upload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class CloudinaryUploadEdgeCaseTest {
    private static final String URL = "https://api.cloudinary.com/v1_1/demo-cloud/image/upload";
    private static final int MAX = 5 * 1024 * 1024;
    private static final String WEBP = "UklGRjwAAABXRUJQVlA4IDAAAADQAQCdASoBAAEAAUAmJaACdLoB+AADsAD+8ut//NgVzXPv9//S4P0uD9Lg/9KQAAA=";

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final CloudinaryUploadService service = new CloudinaryUploadService(
            new CloudinaryProperties("demo-cloud", "k", "s", "products"), builder.build());

    private void expectOk() {
        server.expect(requestTo(URL)).andRespond(withSuccess("{\"secure_url\":\"https://example.org/a\"}", MediaType.APPLICATION_JSON));
    }

    private static byte[] encode(int w, int h, int type, String fmt) throws IOException {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(w, h, type), fmt, out);
        return out.toByteArray();
    }

    private static byte[] png() throws IOException { return encode(1, 1, BufferedImage.TYPE_INT_RGB, "png"); }
    private static byte[] jpeg() throws IOException { return encode(2, 2, BufferedImage.TYPE_INT_RGB, "jpeg"); }
    private static byte[] gif() throws IOException { return encode(2, 2, BufferedImage.TYPE_INT_RGB, "gif"); }

    private static MockMultipartFile file(String name, String type, byte[] bytes) {
        return new MockMultipartFile("file", name, type, bytes);
    }

    private void assertRejected(MockMultipartFile f) {
        assertThatThrownBy(() -> service.upload(f)).isInstanceOf(IllegalArgumentException.class);
        server.verify();
    }

    // ---- size boundaries ----
    @Test void zeroBytesRejectedAsRequired() {
        assertThatThrownBy(() -> service.upload(file("a.png", "image/png", new byte[0])))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Image file is required.");
    }
    @Test void nullFileRejected() {
        assertThatThrownBy(() -> service.upload(null)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void oneByteRejectedAsInvalidImage() { assertRejected(file("a.png", "image/png", new byte[]{1})); }
    @Test void exactlyFiveMiBRealPngAccepted() throws Exception {
        expectOk();
        // valid PNG padded with trailing bytes to exactly 5 MiB
        service.upload(file("a.png", "image/png", Arrays.copyOf(png(), MAX)));
        server.verify();
    }
    @Test void fiveMiBPlusOneRejectedWithSizeMessage() throws Exception {
        assertThatThrownBy(() -> service.upload(file("a.png", "image/png", Arrays.copyOf(png(), MAX + 1))))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Image file must be 5MB or smaller.");
    }

    // ---- content type ----
    @ParameterizedTest
    @CsvSource({"IMAGE/PNG", "Image/Png", "image/PNG"})
    void contentTypeCaseInsensitive(String type) throws Exception {
        expectOk();
        service.upload(file("a.png", type, png()));
        server.verify();
    }
    @ParameterizedTest
    @ValueSource(strings = {"image/jpg", "image/svg+xml", "image/avif", "image/bmp", "image/tiff", "text/html",
            "application/octet-stream", "image/png; charset=utf-8", "image/", ""})
    void disallowedContentTypesRejected(String type) throws Exception {
        assertRejected(file("a.png", type, png()));
    }
    @Test void nullContentTypeRejected() throws Exception {
        assertRejected(new MockMultipartFile("file", "a.png", null, png()));
    }
    @Test void jpegBytesDeclaredPngRejected() throws Exception { assertRejected(file("a.png", "image/png", jpeg())); }
    @Test void pngBytesDeclaredJpegRejected() throws Exception { assertRejected(file("a.jpg", "image/jpeg", png())); }
    @Test void gifBytesWithPngExtensionAndPngTypeRejected() throws Exception { assertRejected(file("a.png", "image/png", gif())); }
    @Test void gifBytesWithPngExtensionButGifTypeAccepted() throws Exception {
        expectOk();
        service.upload(file("a.png", "image/gif", gif()));
        server.verify();
    }

    // ---- corrupted / polyglot ----
    @Test void truncatedPngHeaderOnlyRejected() throws Exception {
        assertRejected(file("a.png", "image/png", Arrays.copyOf(png(), 33)));
    }
    @Test void truncatedPngMidDataRejected() throws Exception {
        byte[] p = noisy("png");
        assertRejected(file("a.png", "image/png", Arrays.copyOf(p, p.length - 50)));
        assertRejected(file("a.png", "image/png", Arrays.copyOf(p, p.length / 2)));
    }
    /** Documents known gap: ImageIO tolerates a PNG missing only its IEND/CRC tail and truncated JPEGs. */
    @Test void truncatedJpegAndPngWithoutIendAreCurrentlyAccepted() throws Exception {
        byte[] p = noisy("png");
        byte[] j = noisy("jpeg");
        expectOk();
        expectOk();
        service.upload(file("a.png", "image/png", Arrays.copyOf(p, p.length - 12)));
        service.upload(file("a.jpg", "image/jpeg", Arrays.copyOf(j, j.length / 2)));
        server.verify();
    }
    private static byte[] noisy(String fmt) throws IOException {
        var im = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        var rnd = new java.util.Random(1);
        for (int x = 0; x < 64; x++) for (int y = 0; y < 64; y++) im.setRGB(x, y, rnd.nextInt());
        var out = new ByteArrayOutputStream();
        ImageIO.write(im, fmt, out);
        return out.toByteArray();
    }
    @Test void htmlPrefixBeforePngRejected() throws Exception {
        byte[] html = "<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8);
        byte[] p = png();
        byte[] all = new byte[html.length + p.length];
        System.arraycopy(html, 0, all, 0, html.length);
        System.arraycopy(p, 0, all, html.length, p.length);
        assertRejected(file("a.png", "image/png", all));
    }
    /** Documents current behaviour: bytes after a valid image are forwarded as-is (polyglot tail). */
    @Test void polyglotHtmlTailAfterValidPngIsForwardedToCloudinary() throws Exception {
        byte[] tail = "<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8);
        byte[] p = png();
        byte[] all = Arrays.copyOf(p, p.length + tail.length);
        System.arraycopy(tail, 0, all, p.length, tail.length);
        AtomicReference<String> body = new AtomicReference<>();
        server.expect(requestTo(URL)).andExpect(r -> body.set(((MockClientHttpRequest) r).getBodyAsString(StandardCharsets.ISO_8859_1)))
                .andRespond(withSuccess("{\"secure_url\":\"https://example.org/a\"}", MediaType.APPLICATION_JSON));
        service.upload(file("a.png", "image/png", all));
        assertThat(body.get()).contains("<script>alert(1)</script>");
    }
    @Test void scriptWithPngMimeRejected() {
        assertRejected(file("a.png", "image/png", "<svg onload=alert(1)>".getBytes(StandardCharsets.UTF_8)));
    }

    // ---- dimensions ----
    private static byte[] binaryPng(int w, int h) throws IOException { return encode(w, h, BufferedImage.TYPE_BYTE_BINARY, "png"); }

    @ParameterizedTest
    @CsvSource({"1,1", "8192,1953", "1953,8192"})
    void dimensionsAtLimitAccepted(int w, int h) throws Exception {
        expectOk();
        service.upload(file("a.png", "image/png", binaryPng(w, h)));
        server.verify();
    }
    @ParameterizedTest
    @CsvSource({"8193,1", "1,8193", "8192,1954", "1954,8192", "8192,8192", "4001,4000"})
    void dimensionsOverLimitRejected(int w, int h) throws Exception {
        assertRejected(file("a.png", "image/png", binaryPng(w, h)));
    }

    // ---- gif / webp ----
    @Test void animatedGifAccepted() throws Exception {
        var out = new ByteArrayOutputStream();
        ImageWriter writer = ImageIO.getImageWritersByFormatName("gif").next();
        try (var ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            writer.prepareWriteSequence(null);
            for (int i = 0; i < 3; i++) {
                writer.writeToSequence(new IIOImage(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), null, null), null);
            }
            writer.endWriteSequence();
        } finally { writer.dispose(); }
        expectOk();
        service.upload(file("a.gif", "image/gif", out.toByteArray()));
        server.verify();
    }
    @Test void validWebpAccepted() {
        expectOk();
        service.upload(file("a.webp", "image/webp", Base64.getDecoder().decode(WEBP)));
        server.verify();
    }
    @Test void corruptWebpRejected() {
        byte[] w = Base64.getDecoder().decode(WEBP);
        assertRejected(file("a.webp", "image/webp", Arrays.copyOf(w, 30)));
        byte[] flipped = w.clone();
        for (int i = 20; i < flipped.length; i++) flipped[i] = (byte) 0xFF;
        assertRejected(file("a.webp", "image/webp", flipped));
    }
    @Test void riffNotWebpRejected() {
        assertRejected(file("a.webp", "image/webp", "RIFF\u0004\u0000\u0000\u0000WAVE".getBytes(StandardCharsets.ISO_8859_1)));
    }

    // ---- filename sanitising ----
    @ParameterizedTest
    @ValueSource(strings = {"../../etc/passwd.png", "a\u0000.png", "한글 파일.png", "..\\..\\x.png", "x\r\nContent-Type: text/html.png"})
    void hostileFilenamesReplacedByServerUuid(String name) throws Exception {
        assertServerFilename(name);
    }
    @Test void veryLongFilenameReplacedByServerUuid() throws Exception { assertServerFilename("a".repeat(5000) + ".png"); }
    @Test void nullOriginalFilenameStillWorks() throws Exception { assertServerFilename(null); }

    private void assertServerFilename(String original) throws Exception {
        AtomicReference<String> body = new AtomicReference<>();
        server.expect(requestTo(URL)).andExpect(r -> body.set(((MockClientHttpRequest) r).getBodyAsString(StandardCharsets.ISO_8859_1)))
                .andRespond(withSuccess("{\"secure_url\":\"https://example.org/a\"}", MediaType.APPLICATION_JSON));
        service.upload(new MockMultipartFile("file", original, "image/png", png()));
        Matcher m = Pattern.compile("name=\"file\"; filename=\"([^\"]*)\"").matcher(body.get());
        assertThat(m.find()).isTrue();
        assertThat(m.group(1)).matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.png");
        if (original != null && original.length() > 3) assertThat(body.get()).doesNotContain("passwd").doesNotContain("한글");
    }
}
