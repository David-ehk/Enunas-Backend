package com.enunas.backend.media.processing;

import com.enunas.backend.media.storage.MediaPurpose;
import com.enunas.backend.media.storage.MediaStorageProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

/**
 * Re-encodes an uploaded image the server has already verified: strips all metadata (EXIF/GPS),
 * caps the long edge at {@link #MAX_EDGE}, and overwrites the served key (same key, so no URL or
 * DB change). The untouched upload is kept privately under {@code originals/<key>}, which
 * {@code MediaUrlResolver} never resolves.
 *
 * <p>ponytail: overwriting the same key is safe only because no CDN fronts the buckets today; a CDN
 * added later would keep serving the stale large original until its cache entry expires.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ImageProcessingService {

    static final String ORIGINALS = "originals/";
    private static final int MAX_EDGE = 2560;
    private static final float JPEG_QUALITY = 0.85f;
    private static final int BATCH = 50;
    /** Decompression-bomb guard: a few MB of PNG/WebP can declare gigapixels. */
    private static final long MAX_PIXELS = 50_000_000L;

    public record ReprocessResult(int processed, int skipped, int failed) {}

    private final S3Client s3;
    private final MediaStorageProperties properties;

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onUploaded(ImageUploadedEvent event) {
        process(event.key(), event.purpose());
    }

    /** Never throws: on any failure the served object is untouched (the final put is the last step). */
    public boolean process(String key, MediaPurpose purpose) {
        String bucket = properties.bucketFor(purpose.scope());
        try {
            byte[] original = s3.getObjectAsBytes(b -> b.bucket(bucket).key(key)).asByteArray();
            if (exceedsPixelLimit(original)) {
                log.warn("IMAGE_PROCESSING_REJECTED_TOO_LARGE key={}", key);
                return false;
            }
            BufferedImage source = ImageIO.read(new ByteArrayInputStream(original));
            if (source == null) {
                throw new IllegalArgumentException("unreadable image");
            }
            boolean alpha = source.getColorModel().hasAlpha();
            byte[] result = encode(scale(source, alpha), alpha);

            s3.copyObject(b -> b.sourceBucket(bucket).sourceKey(key)
                    .destinationBucket(bucket).destinationKey(ORIGINALS + key));
            s3.putObject(b -> b.bucket(bucket).key(key).contentType(alpha ? "image/png" : "image/jpeg"),
                    RequestBody.fromBytes(result));
            return true;
        } catch (Exception e) {
            log.warn("IMAGE_PROCESSING_FAILED key={}", key, e);
            return false;
        }
    }

    /** Reads only the header; unreadable input falls through to the normal "unreadable image" failure. */
    private static boolean exceedsPixelLimit(byte[] bytes) throws java.io.IOException {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return false;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in);
                return (long) reader.getWidth(0) * reader.getHeight(0) > MAX_PIXELS;
            } finally {
                reader.dispose();
            }
        }
    }

    /**
     * One-off backfill: every served image without an {@code originals/} copy. Keys come from the
     * bucket listing (not the DB) so inline article images, which live inside markdown, are covered.
     * ponytail: synchronous, no job table; fine for a one-off, revisit if the catalogue gets huge.
     */
    public ReprocessResult reprocessAll() {
        int processed = 0, skipped = 0, failed = 0;
        for (MediaPurpose purpose : MediaPurpose.values()) {
            if (!purpose.isProcessableImage()) {
                continue;
            }
            String bucket = properties.bucketFor(purpose.scope());
            var keys = s3.listObjectsV2Paginator(b -> b.bucket(bucket)
                            .prefix(purpose.scope().keyRoot()).maxKeys(BATCH))
                    .contents().stream().map(o -> o.key()).filter(purpose::ownsKey).toList();
            for (String key : keys) {
                if (hasOriginal(bucket, key)) {
                    skipped++;
                } else if (process(key, purpose)) {
                    processed++;
                } else {
                    failed++;
                }
            }
        }
        log.info("Media reprocess done: processed={} skipped={} failed={}", processed, skipped, failed);
        return new ReprocessResult(processed, skipped, failed);
    }

    private boolean hasOriginal(String bucket, String key) {
        try {
            s3.headObject(b -> b.bucket(bucket).key(ORIGINALS + key));
            return true;
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return false;
            }
            throw e;
        }
    }

    /** Draws into a fresh image: this is what drops all metadata, and applies the never-upscale cap. */
    private static BufferedImage scale(BufferedImage src, boolean alpha) {
        double factor = Math.min(1.0, (double) MAX_EDGE / Math.max(src.getWidth(), src.getHeight()));
        int w = Math.max(1, (int) Math.round(src.getWidth() * factor));
        int h = Math.max(1, (int) Math.round(src.getHeight() * factor));
        BufferedImage out = new BufferedImage(w, h, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        var g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    private static byte[] encode(BufferedImage img, boolean png) throws Exception {
        var bytes = new ByteArrayOutputStream();
        if (png) {
            ImageIO.write(img, "png", bytes);
            return bytes.toByteArray();
        }
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        try (var out = new MemoryCacheImageOutputStream(bytes)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(JPEG_QUALITY);
            writer.setOutput(out);
            writer.write(null, new IIOImage(img, null, null), param);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }
}
