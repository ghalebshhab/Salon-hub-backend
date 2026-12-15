package com.salon.backend.Services.Media;

import com.salon.backend.Entities.media.MediaResourceType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.Arguments;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import java.util.HexFormat;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class CloudinaryMediaStorageServiceTest {
    // Non-credential test fixtures; all HTTP requests are intercepted by the mock server.
    private static final String TEST_KEY = "test-key";
    private static final String TEST_SECRET = "test-signing-value";
    private MockRestServiceServer server;
    private CloudinaryMediaStorageService service;
    private MediaCleanupService cleanupService;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        cleanupService = mock(MediaCleanupService.class);
        service = new CloudinaryMediaStorageService("test-cloud", TEST_KEY, TEST_SECRET, builder, cleanupService);
    }

    @Test
    void signedDeviceUploadMapsProviderMetadataWithoutReturningCredentials() {
        server.expect(requestTo("https://api.cloudinary.com/v1_1/test-cloud/auto/upload"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.MULTIPART_FORM_DATA))
                .andExpect(request -> {
                    String body = ((MockClientHttpRequest) request).getBodyAsString();
                    String timestamp = multipartField(body, "timestamp");
                    assertTrue(Long.parseLong(timestamp) > 0);
                    assertEquals("salonhub/employee-work", multipartField(body, "folder"));
                    assertEquals(TEST_KEY, multipartField(body, "api_key"));
                    assertEquals(sha1("folder=salonhub/employee-work&timestamp=" + timestamp + TEST_SECRET),
                            multipartField(body, "signature"));
                    assertTrue(body.contains("filename=\"work.png\""));
                    assertFalse(body.contains(TEST_SECRET));
                })
                .andRespond(withSuccess("""
                        {"secure_url":"https://res.cloudinary.com/test-cloud/image/upload/work.png",
                         "public_id":"salonhub/work", "resource_type":"image", "format":"png",
                         "width":1200,"height":800,"bytes":4500}
                        """, MediaType.APPLICATION_JSON));

        var response = service.upload(image(), "salonhub/employee-work");

        assertTrue(response.isSuccess());
        assertEquals("salonhub/work", response.getData().publicId());
        assertEquals(MediaResourceType.IMAGE, response.getData().resourceType());
        assertEquals(1200, response.getData().width());
        assertEquals(800, response.getData().height());
        assertEquals(4500L, response.getData().bytes());
        server.verify();
    }

    @Test
    void remoteDriveShareLinkUsesTheSameSignedUploadContract() {
        server.expect(requestTo("https://api.cloudinary.com/v1_1/test-cloud/auto/upload"))
                .andExpect(request -> {
                    String body = ((MockClientHttpRequest) request).getBodyAsString();
                    assertEquals("https://drive.google.com/uc?export=download&id=abc_123",
                            multipartField(body, "file"));
                    assertEquals(sha1("folder=salonhub&timestamp=" + multipartField(body, "timestamp") + TEST_SECRET),
                            multipartField(body, "signature"));
                })
                .andRespond(withSuccess("""
                        {"secure_url":"https://res.cloudinary.com/test-cloud/video/upload/work.mp4",
                         "public_id":"salonhub/work", "resource_type":"video", "format":"mp4",
                         "width":1920,"height":1080,"bytes":4500,"duration":12.75}
                        """, MediaType.APPLICATION_JSON));

        var response = service.uploadRemote("https://drive.google.com/file/d/abc_123/view", null);

        assertTrue(response.isSuccess());
        assertEquals(MediaResourceType.VIDEO, response.getData().resourceType());
        assertEquals(12.75, response.getData().durationSeconds());
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "\"not-a-number\"", "601"})
    void invalidOrOverlongVideoDurationIsRejectedAndQueuedForCleanup(String duration) {
        server.expect(requestTo("https://api.cloudinary.com/v1_1/test-cloud/auto/upload"))
                .andRespond(withSuccess("""
                        {"secure_url":"https://res.cloudinary.com/test-cloud/video/upload/work.mp4",
                         "public_id":"salonhub/work", "resource_type":"video", "format":"mp4",
                         "width":1920,"height":1080,"bytes":4500,"duration":%s}
                        """.formatted(duration), MediaType.APPLICATION_JSON));

        var response = service.uploadRemote("https://drive.google.com/file/d/abc/view", "salonhub");

        assertFalse(response.isSuccess());
        assertNull(response.getData());
        verify(cleanupService).queue("salonhub/work", MediaResourceType.VIDEO);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ok", "not found"})
    void deletionRequiresSignedRequestAndConfirmedOrAlreadyAbsentAsset(String result) {
        server.expect(requestTo("https://api.cloudinary.com/v1_1/test-cloud/video/destroy"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(request -> {
                    Map<String, String> form = formFields(((MockClientHttpRequest) request).getBodyAsString());
                    assertEquals("salonhub/work + original", form.get("public_id"));
                    assertEquals("true", form.get("invalidate"));
                    assertEquals(TEST_KEY, form.get("api_key"));
                    assertEquals(sha1("invalidate=true&public_id=salonhub/work + original&timestamp="
                            + form.get("timestamp") + TEST_SECRET), form.get("signature"));
                    assertFalse(form.containsValue(TEST_SECRET));
                })
                .andRespond(withSuccess("{\"result\":\"" + result + "\"}", MediaType.APPLICATION_JSON));

        assertTrue(service.delete("salonhub/work + original", "VIDEO").isSuccess());
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"result\":\"pending\"}", "{\"error\":{\"message\":\"private provider detail\"}}", "not-json", ""})
    void ambiguousOrMalformedDeletionResponseMustNotReportSuccess(String body) {
        server.expect(requestTo("https://api.cloudinary.com/v1_1/test-cloud/image/destroy"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        var response = service.delete("salonhub/work", "image");

        assertFalse(response.isSuccess());
        assertNull(response.getData());
        assertFalse(response.getMessage().contains("private provider detail"));
        server.verify();
    }

    @Test
    void providerHttpFailuresReturnSafeErrorsForUploadAndDeletion() {
        server.expect(requestTo("https://api.cloudinary.com/v1_1/test-cloud/auto/upload"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).body(TEST_SECRET));
        server.expect(requestTo("https://api.cloudinary.com/v1_1/test-cloud/image/destroy"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).body(TEST_SECRET));

        var upload = service.upload(image(), "salonhub");
        var deletion = service.delete("salonhub/work", "image");

        assertFalse(upload.isSuccess());
        assertFalse(deletion.isSuccess());
        assertFalse(upload.getMessage().contains(TEST_SECRET));
        assertFalse(deletion.getMessage().contains(TEST_SECRET));
        server.verify();
    }

    @Test
    void missingConfigurationNeverReportsSuccessfulDeletionOrCallsProvider() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer unconfiguredServer = MockRestServiceServer.bindTo(builder).build();
        var unconfigured = new CloudinaryMediaStorageService("", "", "", builder, mock(MediaCleanupService.class));

        assertFalse(unconfigured.isConfigured());
        assertFalse(unconfigured.upload(image(), "salonhub").isSuccess());
        assertFalse(unconfigured.uploadRemote("https://drive.google.com/file/d/abc/view", "salonhub").isSuccess());
        assertFalse(unconfigured.delete("salonhub/work", "image").isSuccess());
        unconfiguredServer.verify();
    }

    @Test
    void invalidStoredIdentifiersAndTypesCannotTriggerTheWrongDeletion() {
        assertFalse(service.delete(null, "image").isSuccess());
        assertFalse(service.delete(" ", "image").isSuccess());
        assertFalse(service.delete("salonhub/work", null).isSuccess());
        assertFalse(service.delete("salonhub/work", "raw").isSuccess());
        server.verify();
    }

    @Test
    void localValidationAndInvalidRemoteUrlsNeverCallProvider() {
        assertFalse(service.upload(null, "salonhub").isSuccess());
        assertFalse(service.upload(new MockMultipartFile("file", "fake.png", "image/png", new byte[]{1, 2, 3, 4}), "salonhub").isSuccess());
        assertFalse(service.upload(new MockMultipartFile("file", "file.svg", "image/svg+xml", new byte[]{1}), "salonhub").isSuccess());
        assertFalse(service.upload(new MockMultipartFile("file", "large.png", "image/png", new byte[8 * 1024 * 1024 + 1]), "salonhub").isSuccess());
        assertFalse(service.uploadRemote("http://drive.google.com/file/d/abc/view", "salonhub").isSuccess());
        assertFalse(service.uploadRemote("https://example.com/work.png", "salonhub").isSuccess());
        server.verify();
    }

    @Test
    void missingUploadMetadataIsAnError() {
        server.expect(requestTo("https://api.cloudinary.com/v1_1/test-cloud/auto/upload"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        assertFalse(service.upload(image(), "salonhub").isSuccess());
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://drive.google.com/file/d/abc_123/view?usp=sharing",
            "https://docs.google.com/file/d/abc_123/preview",
            "https://DRIVE.GOOGLE.COM:443/file/d/abc_123/",
            "https://drive.google.com/open?id=abc_123&redirect=https%3A%2F%2F127.0.0.1",
            "https://drive.google.com/uc?export=download&id=abc_123&confirm=anything"
    })
    void acceptedDriveLinksDiscardUntrustedUrlComponents(String url) {
        server.expect(requestTo("https://api.cloudinary.com/v1_1/test-cloud/auto/upload"))
                .andExpect(request -> assertEquals("https://drive.google.com/uc?export=download&id=abc_123",
                        multipartField(((MockClientHttpRequest) request).getBodyAsString(), "file")))
                .andRespond(withSuccess("""
                        {"secure_url":"https://res.cloudinary.com/test-cloud/image/upload/work.png",
                         "public_id":"salonhub/work", "resource_type":"image", "format":"png",
                         "width":1200,"height":800,"bytes":4500}
                        """, MediaType.APPLICATION_JSON));

        assertTrue(service.uploadRemote(url, "salonhub").isSuccess());
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://drive.google.com:8443/file/d/abc/view",
            "https://drive.google.com:0/file/d/abc/view",
            "https://user:password@drive.google.com/file/d/abc/view",
            "https://drive.google.com.evil.example/file/d/abc/view",
            "https://evil.drive.google.com/file/d/abc/view",
            "https://lh3.googleusercontent.com/arbitrary",
            "https://googleusercontent.com/arbitrary",
            "https://drive.google.com/url?url=http://127.0.0.1",
            "https://docs.google.com/document/d/abc/edit",
            "https://drive.google.com/file/d/abc/view/extra",
            "https://drive.google.com/prefix/file/d/abc/view",
            "https://drive.google.com/file/d/abc/view#fragment",
            "https://drive.google.com/file/d/abc%2Fdef/view",
            "https://drive.google.com/open?id=abc&id=def",
            "https://drive.google.com/open?id=abc&%69d=def",
            "https://drive.google.com/open?id=",
            "https://drive.google.com/open?id=abc%26url%3Dhttp%3A%2F%2F127.0.0.1",
            "https://drive.google.com/uc?export=download",
            "https://127.0.0.1/file/d/abc/view",
            "https://[::1]/file/d/abc/view",
            "file:///etc/passwd",
            "not a URI"
    })
    void unsafeOrUnsupportedRemoteLinksNeverReachProvider(String url) {
        var response = service.uploadRemote(url, "salonhub");
        assertFalse(response.isSuccess());
        assertNull(response.getData());
        assertTrue(response.getMessage().contains("Google Drive file share link"));
        server.verify();
    }

    private MockMultipartFile image() {
        return new MockMultipartFile("file", "work.png", "image/png",
                HexFormat.of().parseHex("89504e470d0a1a0a"));
    }

    @ParameterizedTest
    @MethodSource("invalidImageSignatures")
    void incompleteOrCorruptImageSignaturesNeverReachProvider(String type, byte[] bytes) {
        var response = service.upload(new MockMultipartFile("file", "work", type, bytes), "salonhub");

        assertFalse(response.isSuccess());
        assertNull(response.getData());
        assertTrue(response.getMessage().contains("do not match"));
        server.verify();
    }

    private static Stream<Arguments> invalidImageSignatures() {
        List<Arguments> cases = new ArrayList<>();
        byte[][] headers = {
                HexFormat.of().parseHex("89504e470d0a1a0a"),
                "GIF89a".getBytes(StandardCharsets.US_ASCII),
                HexFormat.of().parseHex("524946461000000057454250")
        };
        String[] types = {"image/png", "image/gif", "image/webp"};
        for (int format = 0; format < headers.length; format++) {
            byte[] header = headers[format];
            for (int length = 4; length < header.length; length++) {
                cases.add(Arguments.of(types[format], Arrays.copyOf(header, length)));
            }
            for (int index = 0; index < header.length; index++) {
                if (format == 2 && index >= 4 && index <= 7) continue; // RIFF size is variable.
                byte[] corrupted = header.clone();
                corrupted[index] ^= 1;
                cases.add(Arguments.of(types[format], corrupted));
            }
        }
        return cases.stream();
    }

    @ParameterizedTest
    @ValueSource(strings = {"89504e470d0a1a0a", "474946383761", "474946383961",
            "524946461000000057454250", "52494646ffffffff57454250"})
    void completeImageSignaturesAllowProviderInspection(String hex) {
        byte[] bytes = HexFormat.of().parseHex(hex);
        String type = hex.startsWith("89") ? "image/png" : hex.startsWith("47") ? "image/gif" : "image/webp";
        server.expect(requestTo("https://api.cloudinary.com/v1_1/test-cloud/auto/upload"))
                .andRespond(withSuccess("""
                        {"secure_url":"https://res.cloudinary.com/test-cloud/image/upload/work",
                         "public_id":"salonhub/work", "resource_type":"image", "format":"png",
                         "width":1200,"height":800,"bytes":4500}
                        """, MediaType.APPLICATION_JSON));

        assertTrue(service.upload(new MockMultipartFile("file", "work", type, bytes), "salonhub").isSuccess());
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://res.cloudinary.com/test-cloud/image/upload/work.png",
            "file:///tmp/work.png", "blob:https://example.com/work", "/images/work.png",
            "https://example.com/work.png",
            "https://res.cloudinary.com.evil.example/test-cloud/image/upload/work.png",
            "https://res.cloudinary.com@evil.example/test-cloud/image/upload/work.png",
            "https://user@res.cloudinary.com/test-cloud/image/upload/work.png",
            "https://res.cloudinary.com:8443/test-cloud/image/upload/work.png",
            "https://res.cloudinary.com/other-cloud/image/upload/work.png",
            "https://res.cloudinary.com/test-cloud/video/upload/work.png",
            "https://res.cloudinary.com/test-cloud/image/fetch/work.png",
            "https://res.cloudinary.com/test-cloud/image/upload/",
            "https://res.cloudinary.com/test-cloud/image/upload/../work.png",
            "https://res.cloudinary.com/test-cloud/image/upload/%2e%2e/work.png",
            "https://res.cloudinary.com/test-cloud/image/upload/work.png?token=private",
            "https://res.cloudinary.com/test-cloud/image/upload/work.png#fragment",
            "not a URL", ""
    })
    void unsafeDeliveryUrlsNeverBecomeSuccessfulUploads(String url) {
        server.expect(requestTo("https://api.cloudinary.com/v1_1/test-cloud/auto/upload"))
                .andRespond(withSuccess("{\"secure_url\":\"" + url
                        + "\",\"public_id\":\"salonhub/work\",\"resource_type\":\"image\"}", MediaType.APPLICATION_JSON));

        var response = service.upload(image(), "salonhub");

        assertFalse(response.isSuccess());
        assertNull(response.getData());
        assertTrue(response.getMessage().contains("HTTPS media delivery details"));
        assertFalse(response.getMessage().contains(url.isEmpty() ? "private" : url));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"public_id\":null,\"resource_type\":\"image\"",
            "\"public_id\":123,\"resource_type\":\"image\"",
            "\"public_id\":{},\"resource_type\":\"image\"",
            "\"public_id\":\"  \",\"resource_type\":\"image\"",
            "\"public_id\":\"salonhub/work\\n\",\"resource_type\":\"image\"",
            "\"public_id\":\"salonhub/work\"",
            "\"public_id\":\"salonhub/work\",\"resource_type\":null",
            "\"public_id\":\"salonhub/work\",\"resource_type\":123",
            "\"public_id\":\"salonhub/work\",\"resource_type\":\"raw\"",
            "\"public_id\":\"salonhub/work\",\"resource_type\":\"audio\""
    })
    void missingOrInvalidAssetIdentityDoesNotDefaultToAnImage(String fields) {
        server.expect(requestTo("https://api.cloudinary.com/v1_1/test-cloud/auto/upload"))
                .andRespond(withSuccess("{\"secure_url\":\"https://res.cloudinary.com/test-cloud/image/upload/work.png\","
                        + fields + "}", MediaType.APPLICATION_JSON));

        var response = service.uploadRemote("https://drive.google.com/file/d/abc/view", "salonhub");

        assertFalse(response.isSuccess());
        assertNull(response.getData());
        assertTrue(response.getMessage().contains("HTTPS media delivery details"));
        server.verify();
    }

    @Test
    void validVersionedDeliveryAndUnknownProviderFieldsArePreserved() {
        String url = "https://res.cloudinary.com/test-cloud/image/upload/v123/salonhub/work%20photo.png";
        server.expect(requestTo("https://api.cloudinary.com/v1_1/test-cloud/auto/upload"))
                .andRespond(withSuccess("{\"secure_url\":\"" + url
                        + "\",\"public_id\":\"salonhub/work photo\",\"resource_type\":\"image\",\"format\":\"png\",\"width\":1200,\"height\":800,\"bytes\":4500,"
                        + "\"future_provider_field\":{\"enabled\":true}}", MediaType.APPLICATION_JSON));

        var response = service.upload(image(), "salonhub");

        assertTrue(response.isSuccess());
        assertEquals(url, response.getData().secureUrl());
        assertEquals("salonhub/work photo", response.getData().publicId());
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"format\":\"svg\",\"width\":1200,\"height\":800,\"bytes\":4500}",
            "{\"format\":\"png\",\"width\":0,\"height\":800,\"bytes\":4500}",
            "{\"format\":\"png\",\"width\":6001,\"height\":800,\"bytes\":4500}",
            "{\"format\":\"png\",\"width\":1200,\"height\":800,\"bytes\":8388609}"
    })
    void invalidImageProviderMetadataIsRejectedAndQueuedForCleanup(String metadata) {
        server.expect(requestTo("https://api.cloudinary.com/v1_1/test-cloud/auto/upload"))
                .andRespond(withSuccess("{\"secure_url\":\"https://res.cloudinary.com/test-cloud/image/upload/work.png\","
                        + "\"public_id\":\"salonhub/work\",\"resource_type\":\"image\"," + metadata.substring(1), MediaType.APPLICATION_JSON));

        var response = service.uploadRemote("https://drive.google.com/file/d/abc/view", "salonhub");

        assertFalse(response.isSuccess());
        assertNull(response.getData());
        verify(cleanupService).queue("salonhub/work", MediaResourceType.IMAGE);
        server.verify();
    }

    private String multipartField(String body, String name) {
        var matcher = Pattern.compile("name=\"" + name + "\"[^\\r\\n]*\\r\\n(?:[^\\r\\n]+\\r\\n)*\\r\\n([^\\r\\n]*)").matcher(body);
        assertTrue(matcher.find(), "Missing multipart field " + name);
        return matcher.group(1);
    }

    private Map<String, String> formFields(String body) {
        Map<String, String> fields = new HashMap<>();
        for (String part : body.split("&")) {
            String[] pair = part.split("=", 2);
            fields.put(URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
                    URLDecoder.decode(pair[1], StandardCharsets.UTF_8));
        }
        return fields;
    }

    private String sha1(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new AssertionError(exception);
        }
    }
}
