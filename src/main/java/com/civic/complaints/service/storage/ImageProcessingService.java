package com.civic.complaints.service.storage;

import com.civic.complaints.exception.BusinessException;
import com.civic.complaints.exception.PayloadTooLargeException;
import com.civic.complaints.service.complaint.GeoValidationService;
import com.civic.complaints.service.complaint.TextSanitizerService;
import com.drew.imaging.ImageMetadataReader;
import com.drew.lang.GeoLocation;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.GpsDirectory;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Iterator;

/**
 * Validates uploaded complaint images strictly by magic bytes, blocks decompression bombs before
 * raster allocation, extracts optional EXIF GPS match boolean before re-encoding, and produces
 * sanitized EXIF-free full images plus 480 px WebP thumbnails.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ImageProcessingService {

    private final GeoValidationService geoValidationService;
    private final TextSanitizerService textSanitizerService;

    @Value("${app.storage.max-file-size-bytes:5242880}")
    private long maxFileSizeBytes;

    @Value("${app.storage.max-pixel-width:8192}")
    private int maxPixelWidth;

    @Value("${app.storage.max-pixel-height:8192}")
    private int maxPixelHeight;

    @Value("${app.storage.max-total-pixels:25000000}")
    private long maxTotalPixels;

    @Value("${app.storage.thumbnail-max-dimension:480}")
    private int thumbnailMaxDimension;

    @Value("${app.storage.exif-match-radius-meters:250.0}")
    private double exifMatchRadiusMeters;

    @PostConstruct
    void initImageIoPlugins() {
        ImageIO.setUseCache(false);
        ImageIO.scanForPlugins();
    }

    public enum ImageFormat {
        JPEG("jpeg", "jpg", "image/jpeg"),
        PNG("png", "png", "image/png"),
        WEBP("webp", "webp", "image/webp");

        private final String imageIoFormat;
        private final String extension;
        private final String mimeType;

        ImageFormat(String imageIoFormat, String extension, String mimeType) {
            this.imageIoFormat = imageIoFormat;
            this.extension = extension;
            this.mimeType = mimeType;
        }

        public String imageIoFormat() { return imageIoFormat; }
        public String extension() { return extension; }
        public String mimeType() { return mimeType; }
    }

    public record ProcessedImage(
            String sanitizedOriginalFilename,
            ImageFormat format,
            int width,
            int height,
            byte[] fullBytes,
            byte[] thumbnailBytes,
            String sha256,
            Boolean photoLocationMatches
    ) {}

    public ProcessedImage process(MultipartFile file, double complaintLat, double complaintLng) {
        if (file == null || file.isEmpty() || file.getSize() == 0) {
            throw new BusinessException("Uploaded image file must not be empty.");
        }
        if (file.getSize() > maxFileSizeBytes) {
            throw new PayloadTooLargeException("Image file exceeds maximum allowed size of " + maxFileSizeBytes + " bytes.");
        }

        byte[] rawBytes;
        try {
            rawBytes = file.getBytes();
        } catch (IOException ex) {
            throw new BusinessException("Unable to read uploaded image bytes.");
        }

        if (rawBytes.length == 0) {
            throw new BusinessException("Uploaded image file must not be empty.");
        }
        if (rawBytes.length > maxFileSizeBytes) {
            throw new PayloadTooLargeException("Image file exceeds maximum allowed size of " + maxFileSizeBytes + " bytes.");
        }

        ImageFormat detected = detectMagicFormat(rawBytes);
        Boolean exifMatches = checkExifLocationMatch(rawBytes, complaintLat, complaintLng);

        BufferedImage decoded = decodeSafely(rawBytes, detected);
        int width = decoded.getWidth();
        int height = decoded.getHeight();

        byte[] reencodedFull = reencodeImage(decoded, detected.imageIoFormat());
        BufferedImage thumbImage = scaleThumbnail(decoded, thumbnailMaxDimension);
        byte[] thumbWebp = reencodeImage(thumbImage, ImageFormat.WEBP.imageIoFormat());

        String sha256 = sha256Hex(reencodedFull);
        String safeOrig = textSanitizerService.sanitizeOriginalFilename(file.getOriginalFilename());

        return new ProcessedImage(
                safeOrig,
                detected,
                width,
                height,
                reencodedFull,
                thumbWebp,
                sha256,
                exifMatches
        );
    }

    public ImageFormat detectMagicFormat(byte[] bytes) {
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xFF
                && (bytes[1] & 0xFF) == 0xD8
                && (bytes[2] & 0xFF) == 0xFF) {
            return ImageFormat.JPEG;
        }
        if (bytes.length >= 8
                && (bytes[0] & 0xFF) == 0x89
                && bytes[1] == 0x50
                && bytes[2] == 0x4E
                && bytes[3] == 0x47
                && (bytes[4] & 0xFF) == 0x0D
                && (bytes[5] & 0xFF) == 0x0A
                && (bytes[6] & 0xFF) == 0x1A
                && (bytes[7] & 0xFF) == 0x0A) {
            return ImageFormat.PNG;
        }
        if (bytes.length >= 12
                && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
            return ImageFormat.WEBP;
        }
        throw new BusinessException("Unsupported or invalid image file signature. Only JPEG, PNG, and WEBP are accepted.");
    }

    private Boolean checkExifLocationMatch(byte[] rawBytes, double complaintLat, double complaintLng) {
        try {
            Metadata metadata = ImageMetadataReader.readMetadata(new ByteArrayInputStream(rawBytes));
            GpsDirectory gpsDir = metadata.getFirstDirectoryOfType(GpsDirectory.class);
            if (gpsDir == null) {
                return null;
            }
            GeoLocation geo = gpsDir.getGeoLocation();
            if (geo == null || geo.isZero()
                    || !Double.isFinite(geo.getLatitude())
                    || !Double.isFinite(geo.getLongitude())) {
                return null;
            }
            double dist = geoValidationService.haversineDistanceMeters(
                    complaintLat, complaintLng, geo.getLatitude(), geo.getLongitude());
            return dist <= exifMatchRadiusMeters;
        } catch (Exception ex) {
            return null;
        }
    }

    private BufferedImage decodeSafely(byte[] rawBytes, ImageFormat expectedFormat) {
        try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(rawBytes))) {
            if (iis == null) {
                throw new BusinessException("Corrupted or unreadable image data.");
            }
            Iterator<ImageReader> readers = ImageIO.getImageReadersByMIMEType(expectedFormat.mimeType());
            if (!readers.hasNext()) {
                readers = ImageIO.getImageReaders(iis);
            }
            if (!readers.hasNext()) {
                throw new BusinessException("No image decoder available for format " + expectedFormat.mimeType());
            }

            ImageReader reader = readers.next();
            try {
                reader.setInput(iis, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0) {
                    throw new BusinessException("Image has invalid zero or negative dimensions.");
                }
                if (width > maxPixelWidth || height > maxPixelHeight || ((long) width * height) > maxTotalPixels) {
                    throw new BusinessException("Image dimensions exceed maximum allowed pixel limits ("
                            + maxPixelWidth + "x" + maxPixelHeight + ", max " + maxTotalPixels + " pixels).");
                }
                BufferedImage img = reader.read(0);
                if (img == null) {
                    throw new BusinessException("Corrupted or unreadable image frame.");
                }
                return img;
            } finally {
                reader.dispose();
            }
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BusinessException("Corrupted or invalid image file.");
        }
    }

    private byte[] reencodeImage(BufferedImage source, String formatName) {
        boolean supportsAlpha = !"jpeg".equalsIgnoreCase(formatName) && source.getColorModel().hasAlpha();
        int targetType = supportsAlpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;

        BufferedImage clean = new BufferedImage(source.getWidth(), source.getHeight(), targetType);
        Graphics2D g = clean.createGraphics();
        try {
            if (!supportsAlpha) {
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, clean.getWidth(), clean.getHeight());
            }
            g.drawImage(source, 0, 0, null);
        } finally {
            g.dispose();
        }

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            boolean written = ImageIO.write(clean, formatName, baos);
            if (!written || baos.size() == 0) {
                throw new IllegalStateException("Failed to re-encode image as " + formatName);
            }
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to serialize re-encoded image", ex);
        }
    }

    private BufferedImage scaleThumbnail(BufferedImage source, int maxDimension) {
        int srcW = source.getWidth();
        int srcH = source.getHeight();
        int targetW = srcW;
        int targetH = srcH;
        if (srcW > maxDimension || srcH > maxDimension) {
            double ratio = Math.min((double) maxDimension / srcW, (double) maxDimension / srcH);
            targetW = Math.max(1, (int) Math.round(srcW * ratio));
            targetH = Math.max(1, (int) Math.round(srcH * ratio));
        }

        int targetType = source.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
        BufferedImage scaled = new BufferedImage(targetW, targetH, targetType);
        Graphics2D g = scaled.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(source, 0, 0, targetW, targetH, null);
        } finally {
            g.dispose();
        }
        return scaled;
    }

    private String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
