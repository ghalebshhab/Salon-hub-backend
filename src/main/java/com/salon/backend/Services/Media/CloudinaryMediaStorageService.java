package com.salon.backend.Services.Media;

import com.salon.backend.DTOs.ApiResponse;
import com.salon.backend.Entities.media.MediaResourceType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.multipart.MultipartFile;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class CloudinaryMediaStorageService implements MediaStorageService {

    private static final long MAX_IMAGE_BYTES = 8L * 1024 * 1024;
    private static final long MAX_VIDEO_BYTES = 40L * 1024 * 1024;
    private static final int MAX_MEDIA_DIMENSION = 6_000;
    private static final double MAX_VIDEO_DURATION_SECONDS = 600;
    private static final Set<String> IMAGE_TYPES = Set.of(
            "image/jpeg", "image/png", "image/webp", "image/gif");
    private static final Set<String> VIDEO_TYPES = Set.of("video/mp4", "video/webm");
    private static final Set<String> REMOTE_HOSTS = Set.of(
            "drive.google.com", "docs.google.com");
    private static final Pattern DRIVE_FILE_PATH = Pattern.compile("/file/d/([A-Za-z0-9_-]+)(?:/(?:view|preview|edit))?/?");

    private final RestClient restClient;
    private final String cloudName;
    private final String apiKey;
    private final String apiSecret;
    private final MediaCleanupService cleanupService;

    @Autowired
    public CloudinaryMediaStorageService(
            @Value("${cloudinary.cloud-name:}") String cloudName,
            @Value("${cloudinary.api-key:}") String apiKey,
            @Value("${cloudinary.api-secret:}") String apiSecret,
            @Lazy MediaCleanupService cleanupService) {
        this(cloudName, apiKey, apiSecret, RestClient.builder(), cleanupService);
    }

    CloudinaryMediaStorageService(String cloudName, String apiKey, String apiSecret,
                                 RestClient.Builder clientBuilder, MediaCleanupService cleanupService) {
        this.restClient = clientBuilder.build();
        this.cloudName = cloudName == null ? "" : cloudName.trim();
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.apiSecret = apiSecret == null ? "" : apiSecret.trim();
        this.cleanupService = cleanupService;
    }

    @Override
    public ApiResponse<MediaUploadResult> upload(MultipartFile file, String folder) {
        if (!isConfigured()) {
            return ApiResponse.error("Media uploads are not configured. Add the Cloudinary environment credentials and restart the backend.");
        }
        String validationError = validateFile(file);
        if (validationError != null) {
            return ApiResponse.error(validationError);
        }
        try {
            MultiValueMap<String, Object> body = signedBody(folder);
            body.add("file", file.getResource());
            return executeUpload(body);
        } catch (Exception exception) {
            return ApiResponse.error("The media file could not be uploaded. Please verify the file and try again.");
        }
    }

    @Override
    public ApiResponse<MediaUploadResult> uploadRemote(String url, String folder) {
        if (!isConfigured()) {
            return ApiResponse.error("Media uploads are not configured. Add the Cloudinary environment credentials and restart the backend.");
        }
        String normalized = normalizeRemoteUrl(url);
        if (normalized == null) {
            return ApiResponse.error("Enter a public HTTPS Google Drive file share link (file/d, open?id, or uc?id).");
        }
        try {
            MultiValueMap<String, Object> body = signedBody(folder);
            body.add("file", normalized);
            return executeUpload(body);
        } catch (Exception exception) {
            return ApiResponse.error("Cloudinary could not read that Google Drive file. Make sure its sharing setting is 'Anyone with the link'.");
        }
    }

    @Override
    public ApiResponse<Void> delete(String publicId, String resourceType) {
        if (!isConfigured()) {
            return ApiResponse.error("Media deletion is not configured. Add the Cloudinary environment credentials and retry.");
        }
        if (publicId == null || publicId.isBlank()) {
            return ApiResponse.error("The stored media asset identifier is missing.");
        }
        if (!"image".equalsIgnoreCase(resourceType) && !"video".equalsIgnoreCase(resourceType)) {
            return ApiResponse.error("The stored media resource type is not supported.");
        }
        String normalizedType = resourceType.toLowerCase(Locale.ROOT);
        long timestamp = Instant.now().getEpochSecond();
        String parameters = "invalidate=true&public_id=" + publicId + "&timestamp=" + timestamp;
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("public_id", publicId);
        body.add("timestamp", Long.toString(timestamp));
        body.add("invalidate", "true");
        body.add("api_key", apiKey);
        body.add("signature", sha1(parameters + apiSecret));
        try {
            Map<?, ?> response = restClient.post()
                    .uri("https://api.cloudinary.com/v1_1/{cloud}/{type}/destroy", cloudName, normalizedType)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(body)
                    .retrieve()
                    .body(Map.class);
            if (response == null || !("ok".equals(response.get("result"))
                    || "not found".equals(response.get("result")))) {
                return ApiResponse.error("Cloudinary did not confirm deletion of the stored media. Please retry.");
            }
            return ApiResponse.success("Media deleted", null);
        } catch (Exception exception) {
            return ApiResponse.error("The stored media could not be deleted from Cloudinary.");
        }
    }

    @Override
    public boolean isConfigured() {
        return !cloudName.isBlank() && !apiKey.isBlank() && !apiSecret.isBlank();
    }

    private MultiValueMap<String, Object> signedBody(String folder) {
        String safeFolder = folder == null || folder.isBlank() ? "salonhub" : folder;
        long timestamp = Instant.now().getEpochSecond();
        String parameters = "folder=" + safeFolder + "&timestamp=" + timestamp;
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("folder", safeFolder);
        body.add("timestamp", Long.toString(timestamp));
        body.add("api_key", apiKey);
        body.add("signature", sha1(parameters + apiSecret));
        return body;
    }

    @SuppressWarnings("unchecked")
    private ApiResponse<MediaUploadResult> executeUpload(MultiValueMap<String, Object> body) {
        Map<String, Object> response = restClient.post()
                .uri("https://api.cloudinary.com/v1_1/{cloud}/auto/upload", cloudName)
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(body)
                .retrieve()
                .body(Map.class);
        if (response == null
                || !(response.get("public_id") instanceof String publicId)
                || publicId.isBlank() || publicId.length() > 255
                || publicId.chars().anyMatch(Character::isISOControl)
                || !(response.get("resource_type") instanceof String type)
                || !("image".equals(type) || "video".equals(type))
                || !(response.get("secure_url") instanceof String secureUrl)
                || !isDeliveryUrl(secureUrl, type)) {
            return ApiResponse.error("Cloudinary did not return valid HTTPS media delivery details. Please retry the upload.");
        }
        MediaUploadResult result = mediaResult(response, secureUrl, publicId, type);
        if (result == null) {
            // The provider already accepted an upload, so preserve its validated identity for retryable cleanup.
            cleanupService.queue(publicId, "video".equals(type) ? MediaResourceType.VIDEO : MediaResourceType.IMAGE);
            return ApiResponse.error("Cloudinary returned media that exceeds SalonHub's allowed format or limits.");
        }
        return ApiResponse.success("Media uploaded successfully", result);
    }

    private MediaUploadResult mediaResult(Map<String, Object> response, String secureUrl, String publicId, String type) {
        boolean video = "video".equals(type);
        String format = response.get("format") instanceof String value ? value.toLowerCase(Locale.ROOT) : "";
        if (!(video ? Set.of("mp4", "webm") : Set.of("jpg", "jpeg", "png", "webp", "gif")).contains(format)) return null;
        Integer width = positiveInteger(response.get("width"));
        Integer height = positiveInteger(response.get("height"));
        Long bytes = positiveLong(response.get("bytes"));
        if (width == null || height == null || bytes == null || width > MAX_MEDIA_DIMENSION || height > MAX_MEDIA_DIMENSION
                || bytes > (video ? MAX_VIDEO_BYTES : MAX_IMAGE_BYTES)) return null;
        Double duration = video ? durationSeconds(response.get("duration")) : null;
        if (video && (duration == null || duration > MAX_VIDEO_DURATION_SECONDS)) return null;
        return new MediaUploadResult(secureUrl, publicId,
                video ? MediaResourceType.VIDEO : MediaResourceType.IMAGE, width, height, bytes, duration);
    }

    private boolean isDeliveryUrl(String value, String resourceType) {
        try {
            if (value.length() > 1000) return false;
            URI uri = URI.create(value);
            String prefix = "/" + cloudName + "/" + resourceType + "/upload/";
            String path = uri.getRawPath();
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || !"res.cloudinary.com".equalsIgnoreCase(uri.getHost())
                    || uri.getUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443)
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || path == null || !path.startsWith(prefix) || path.length() <= prefix.length()
                    || path.endsWith("/") || !uri.normalize().equals(uri)) return false;
            // Reject encoded traversal as well as literal traversal, without rewriting the asset URL.
            for (String segment : uri.getPath().split("/")) {
                if (".".equals(segment) || "..".equals(segment) || segment.contains("\\")) return false;
            }
            return true;
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private String validateFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            return "Choose an image or video file to upload.";
        }
        String contentType = file.getContentType() == null
                ? ""
                : file.getContentType().toLowerCase(Locale.ROOT);
        boolean image = IMAGE_TYPES.contains(contentType);
        boolean video = VIDEO_TYPES.contains(contentType);
        if (!image && !video) {
            return "Only JPG, PNG, WEBP, GIF, MP4, and WEBM files are supported.";
        }
        long limit = image ? MAX_IMAGE_BYTES : MAX_VIDEO_BYTES;
        if (file.getSize() > limit) {
            return image ? "Images must be 8 MB or smaller." : "Videos must be 40 MB or smaller.";
        }
        try {
            byte[] header;
            try (var input = file.getInputStream()) {
                header = input.readNBytes(16);
            }
            if (!matchesSignature(header, contentType)) {
                return "The selected file contents do not match its declared media type.";
            }
        } catch (Exception exception) {
            return "The selected file could not be inspected.";
        }
        return null;
    }

    private boolean matchesSignature(byte[] bytes, String type) {
        if (bytes.length < 4) return false;
        if ("image/jpeg".equals(type)) return unsigned(bytes[0]) == 0xff && unsigned(bytes[1]) == 0xd8 && unsigned(bytes[2]) == 0xff;
        if ("image/png".equals(type)) return bytes.length >= 8
                && unsigned(bytes[0]) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4e && bytes[3] == 0x47
                && bytes[4] == 0x0d && bytes[5] == 0x0a && bytes[6] == 0x1a && bytes[7] == 0x0a;
        if ("image/gif".equals(type)) return bytes.length >= 6
                && bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F'
                && bytes[3] == '8' && (bytes[4] == '7' || bytes[4] == '9') && bytes[5] == 'a';
        if ("image/webp".equals(type)) return bytes.length >= 12
                && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P';
        if ("video/mp4".equals(type)) return bytes.length >= 8 && bytes[4] == 'f' && bytes[5] == 't' && bytes[6] == 'y' && bytes[7] == 'p';
        return "video/webm".equals(type) && unsigned(bytes[0]) == 0x1a && unsigned(bytes[1]) == 0x45 && unsigned(bytes[2]) == 0xdf && unsigned(bytes[3]) == 0xa3;
    }

    private String normalizeRemoteUrl(String value) {
        try {
            URI uri = URI.create(value == null ? "" : value.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443)
                    || uri.getRawFragment() != null) return null;
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if (!REMOTE_HOSTS.contains(host)) return null;

            // Never forward a caller-controlled path, query or redirect target to the provider.
            // Share URLs identify a file only; all accepted forms become this fixed endpoint.
            String fileId = null;
            Matcher matcher = DRIVE_FILE_PATH.matcher(uri.getRawPath() == null ? "" : uri.getRawPath());
            if (matcher.matches()) {
                fileId = matcher.group(1);
            } else if ("/open".equals(uri.getRawPath()) || "/uc".equals(uri.getRawPath())) {
                String query = uri.getRawQuery();
                if (query == null) return null;
                for (String parameter : query.split("&", -1)) {
                    String[] pair = parameter.split("=", 2);
                    if ("id".equals(URLDecoder.decode(pair[0], StandardCharsets.UTF_8))) {
                        if (fileId != null || pair.length != 2) return null;
                        fileId = URLDecoder.decode(pair[1], StandardCharsets.UTF_8);
                    }
                }
            }
            if (fileId == null || !fileId.matches("[A-Za-z0-9_-]+")) return null;
            return "https://drive.google.com/uc?export=download&id=" + fileId;
        } catch (Exception exception) {
            return null;
        }
    }

    private String sha1(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA-1 is unavailable", exception);
        }
    }

    private int unsigned(byte value) { return value & 0xff; }
    private Integer positiveInteger(Object value) {
        if (!(value instanceof Number number) || number.doubleValue() != Math.rint(number.doubleValue())) return null;
        double numberValue = number.doubleValue();
        return Double.isFinite(numberValue) && numberValue > 0 && numberValue <= Integer.MAX_VALUE ? (int) numberValue : null;
    }
    private Long positiveLong(Object value) {
        if (!(value instanceof Number number) || number.doubleValue() != Math.rint(number.doubleValue())) return null;
        double numberValue = number.doubleValue();
        return Double.isFinite(numberValue) && numberValue > 0 && numberValue <= Long.MAX_VALUE ? (long) numberValue : null;
    }
    private Double durationSeconds(Object value) {
        if (!(value instanceof Number number)) return null;
        double duration = number.doubleValue();
        return Double.isFinite(duration) && duration > 0 ? duration : null;
    }
}
