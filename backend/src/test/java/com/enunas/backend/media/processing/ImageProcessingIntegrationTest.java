package com.enunas.backend.media.processing;

import com.adobe.testing.s3mock.testcontainers.S3MockContainer;
import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.media.storage.MediaPurpose;
import com.enunas.backend.media.storage.MediaStorageService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Testcontainers
class ImageProcessingIntegrationTest extends AbstractDiscountIntegrationTest {

    private static final String PRODUCT = "enunas-proc-products";
    private static final String BRAND = "enunas-proc-brands";
    private static final String ARTICLE = "enunas-proc-articles";

    @Container
    static final S3MockContainer S3_MOCK =
            new S3MockContainer("latest").withInitialBuckets(PRODUCT + "," + BRAND + "," + ARTICLE);

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("enunas.media.buckets.product", () -> PRODUCT);
        r.add("enunas.media.buckets.brand", () -> BRAND);
        r.add("enunas.media.buckets.article", () -> ARTICLE);
        r.add("enunas.media.endpoint", S3_MOCK::getHttpEndpoint);
    }

    @BeforeAll
    static void creds() {
        System.setProperty("aws.accessKeyId", "test");
        System.setProperty("aws.secretAccessKey", "test");
    }

    @AfterAll
    static void clearCreds() {
        System.clearProperty("aws.accessKeyId");
        System.clearProperty("aws.secretAccessKey");
    }

    @Autowired ImageProcessingService service;
    @Autowired MediaStorageService mediaStorageService;
    @Autowired S3Client s3;

    @BeforeEach
    void emptyBuckets() {
        for (String bucket : new String[]{PRODUCT, BRAND, ARTICLE}) {
            s3.listObjectsV2Paginator(b -> b.bucket(bucket)).contents()
                    .forEach(o -> s3.deleteObject(b -> b.bucket(bucket).key(o.key())));
        }
    }

    private static byte[] encode(int w, int h, int type, String format) throws Exception {
        BufferedImage img = new BufferedImage(w, h, type);
        var g = img.createGraphics();
        g.setPaint(new java.awt.GradientPaint(0, 0, java.awt.Color.RED, w, h, java.awt.Color.BLUE));
        g.fillRect(0, 0, w, h);
        g.dispose();
        var out = new ByteArrayOutputStream();
        ImageIO.write(img, format, out);
        return out.toByteArray();
    }

    /** JPEG with a fake EXIF APP1 segment spliced in right after SOI. */
    private static byte[] jpegWithExif(int w, int h) throws Exception {
        byte[] jpeg = encode(w, h, BufferedImage.TYPE_INT_RGB, "jpg");
        byte[] payload = "Exif\0\0SECRET-GPS-DATA".getBytes(StandardCharsets.ISO_8859_1);
        var out = new ByteArrayOutputStream();
        out.write(jpeg, 0, 2);
        out.write(0xFF);
        out.write(0xE1);
        out.write((payload.length + 2) >> 8);
        out.write((payload.length + 2) & 0xFF);
        out.write(payload);
        out.write(jpeg, 2, jpeg.length - 2);
        return out.toByteArray();
    }

    private void put(String bucket, String key, byte[] body, String type) {
        s3.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentType(type).build(),
                RequestBody.fromBytes(body));
    }

    private byte[] get(String bucket, String key) {
        return s3.getObjectAsBytes(b -> b.bucket(bucket).key(key)).asByteArray();
    }

    private boolean exists(String bucket, String key) {
        try {
            s3.headObject(b -> b.bucket(bucket).key(key));
            return true;
        } catch (S3Exception e) {
            return false;
        }
    }

    @Test
    void largeJpeg_isScaledAndExifStripped_originalKept() throws Exception {
        byte[] upload = jpegWithExif(4000, 3000);
        String key = "products/1/images/big.jpg";
        put(PRODUCT, key, upload, "image/jpeg");

        assertThat(service.process(key, MediaPurpose.PRODUCT_IMAGE)).isTrue();

        byte[] served = get(PRODUCT, key);
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(served));
        assertThat(Math.max(img.getWidth(), img.getHeight())).isLessThanOrEqualTo(2560);
        assertThat(img.getWidth()).isEqualTo(2560);
        assertThat(new String(served, StandardCharsets.ISO_8859_1)).doesNotContain("Exif");
        assertThat(get(PRODUCT, "originals/" + key)).isEqualTo(upload);
        assertThat(s3.headObject(b -> b.bucket(PRODUCT).key(key)).contentType()).isEqualTo("image/jpeg");
    }

    @Test
    void pngWithAlpha_staysPng() throws Exception {
        String key = "brands/1/logo/a.png";
        put(BRAND, key, encode(300, 200, BufferedImage.TYPE_INT_ARGB, "png"), "image/png");

        assertThat(service.process(key, MediaPurpose.BRAND_LOGO)).isTrue();

        BufferedImage img = ImageIO.read(new ByteArrayInputStream(get(BRAND, key)));
        assertThat(img.getColorModel().hasAlpha()).isTrue();
        assertThat(s3.headObject(b -> b.bucket(BRAND).key(key)).contentType()).isEqualTo("image/png");
    }

    @Test
    void pngWithoutAlpha_becomesJpegUnderSameKey() throws Exception {
        String key = "articles/1/cover/a.png";
        put(ARTICLE, key, encode(300, 200, BufferedImage.TYPE_INT_RGB, "png"), "image/png");

        assertThat(service.process(key, MediaPurpose.ARTICLE_COVER)).isTrue();

        assertThat(s3.headObject(b -> b.bucket(ARTICLE).key(key)).contentType()).isEqualTo("image/jpeg");
        assertThat(ImageIO.read(new ByteArrayInputStream(get(ARTICLE, key)))).isNotNull();
    }

    @Test
    void webpInput_isReadable() {
        // 1x1 lossless WebP; proves the TwelveMonkeys reader is on the classpath.
        byte[] webp = java.util.Base64.getDecoder().decode("UklGRhoAAABXRUJQVlA4TA0AAAAvAAAAEAcQERGIiP4HAA==");
        String key = "products/1/images/w.webp";
        put(PRODUCT, key, webp, "image/webp");

        assertThat(service.process(key, MediaPurpose.PRODUCT_IMAGE)).isTrue();
        assertThat(exists(PRODUCT, "originals/" + key)).isTrue();
    }

    @Test
    void smallImage_isNotUpscaled() throws Exception {
        String key = "products/1/images/small.jpg";
        put(PRODUCT, key, encode(800, 600, BufferedImage.TYPE_INT_RGB, "jpg"), "image/jpeg");

        assertThat(service.process(key, MediaPurpose.PRODUCT_IMAGE)).isTrue();

        BufferedImage img = ImageIO.read(new ByteArrayInputStream(get(PRODUCT, key)));
        assertThat(img.getWidth()).isEqualTo(800);
        assertThat(img.getHeight()).isEqualTo(600);
    }

    @Test
    void garbageBytes_leaveServedObjectAndWriteNoOriginalsCopy() {
        byte[] garbage = "not an image".getBytes(StandardCharsets.UTF_8);
        String key = "products/1/images/bad.jpg";
        put(PRODUCT, key, garbage, "image/jpeg");

        assertThat(service.process(key, MediaPurpose.PRODUCT_IMAGE)).isFalse();

        assertThat(get(PRODUCT, key)).isEqualTo(garbage);
        assertThat(exists(PRODUCT, "originals/" + key)).isFalse();
    }

    @Test
    void oversizedPixelCount_isRejectedBeforeDecode_servedObjectUntouched() throws Exception {
        byte[] huge = encode(10_000, 6_000, BufferedImage.TYPE_BYTE_BINARY, "png"); // 60 MP, tiny file
        String key = "products/1/images/huge.png";
        put(PRODUCT, key, huge, "image/png");

        assertThat(service.process(key, MediaPurpose.PRODUCT_IMAGE)).isFalse();

        assertThat(get(PRODUCT, key)).isEqualTo(huge);
        assertThat(exists(PRODUCT, "originals/" + key)).isFalse();
    }

    @Test
    void verifyUploaded_triggersProcessingAfterwards() throws Exception {
        String key = "products/5/images/e2e.jpg";
        put(PRODUCT, key, encode(3000, 1000, BufferedImage.TYPE_INT_RGB, "jpg"), "image/jpeg");

        mediaStorageService.verifyUploaded(key, MediaPurpose.PRODUCT_IMAGE, 5L);

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(exists(PRODUCT, "originals/" + key)).isTrue());
    }

    @Test
    void reprocessAll_countsProcessedSkippedFailed_adminOnly() throws Exception {
        byte[] jpg = encode(100, 100, BufferedImage.TYPE_INT_RGB, "jpg");
        put(PRODUCT, "products/1/images/new.jpg", jpg, "image/jpeg");
        put(PRODUCT, "products/1/images/done.jpg", jpg, "image/jpeg");
        put(PRODUCT, "originals/products/1/images/done.jpg", jpg, "image/jpeg");
        put(PRODUCT, "products/1/images/bad.jpg", "xx".getBytes(StandardCharsets.UTF_8), "image/jpeg");
        put(PRODUCT, "products/1/videos/v.mp4", jpg, "video/mp4"); // not an image purpose

        seedAdmin();
        seedCustomer();
        var forbidden = rest.exchange("/admin/media/reprocess", HttpMethod.POST,
                new HttpEntity<>(auth(login("customer@it.local", "Customer123!"))), Map.class);
        assertThat(forbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        var ok = rest.exchange("/admin/media/reprocess", HttpMethod.POST,
                new HttpEntity<>(auth(login("admin@it.local", "Admin123!"))),
                new ParameterizedTypeReference<Map<String, Integer>>() {});
        assertThat(ok.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ok.getBody()).containsEntry("processed", 1).containsEntry("skipped", 1)
                .containsEntry("failed", 1);
    }
}
