package org.las.sso.logout;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.Set;
import java.util.UUID;
import org.las.sso.api.ApiProblems;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping(path = C2StreamSecurity.PREFIX, consumes = MediaType.APPLICATION_JSON_VALUE)
class C2StreamController {
    private static final int MAX_BODY = 4096;
    private static final int MAX_PAGE = 200;
    private static final Set<String> PAGE = Set.of("epoch", "after", "through", "limit");
    private static final Set<String> ACK = Set.of("epoch", "appliedThrough");
    private static final Set<String> SNAPSHOT_ACK = Set.of("epoch", "appliedThrough", "snapshotId");
    private static final Set<String> SNAPSHOT_START = Set.of("epoch", "limit");
    private static final Set<String> SNAPSHOT_NEXT =
            Set.of("epoch", "snapshotId", "after", "limit");
    private static final JsonMapper JSON =
            JsonMapper.builder(
                            JsonFactory.builder()
                                    .streamReadConstraints(
                                            StreamReadConstraints.builder()
                                                    .maxNestingDepth(3)
                                                    .maxNumberLength(20)
                                                    .maxStringLength(512)
                                                    .build())
                                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                                    .build())
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .build();

    private final C2StreamService service;

    C2StreamController(C2StreamService service) {
        this.service = service;
    }

    @PostMapping(path = "/head", produces = MediaType.APPLICATION_JSON_VALUE)
    C2StreamService.HeadResponse head(Principal machine, HttpServletRequest request) {
        fields(body(request), Set.of());
        return service.head(machine.getName());
    }

    @PostMapping(path = "/page", produces = MediaType.APPLICATION_JSON_VALUE)
    C2StreamService.PageResponse page(Principal machine, HttpServletRequest request) {
        JsonNode body = body(request);
        fields(body, PAGE);
        return service.page(
                machine.getName(),
                epoch(body),
                number(body, "after", 0, Long.MAX_VALUE),
                number(body, "through", 0, Long.MAX_VALUE),
                (int) number(body, "limit", 1, MAX_PAGE));
    }

    @PostMapping(path = "/ack")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void ack(Principal machine, HttpServletRequest request) {
        JsonNode body = body(request);
        boolean snapshot = body.has("snapshotId");
        fields(body, snapshot ? SNAPSHOT_ACK : ACK);
        service.ack(
                machine.getName(),
                epoch(body),
                number(body, "appliedThrough", 0, Long.MAX_VALUE),
                snapshot ? snapshotId(body) : null);
    }

    @PostMapping(path = "/snapshot", produces = MediaType.APPLICATION_JSON_VALUE)
    C2StreamService.SnapshotResponse snapshot(Principal machine, HttpServletRequest request) {
        JsonNode body = body(request);
        boolean continuation = body.has("snapshotId");
        fields(body, continuation ? SNAPSHOT_NEXT : SNAPSHOT_START);
        return service.snapshot(
                machine.getName(),
                epoch(body),
                continuation ? snapshotId(body) : null,
                continuation ? (int) number(body, "after", 0, Integer.MAX_VALUE) : 0,
                (int) number(body, "limit", 1, MAX_PAGE));
    }

    @ExceptionHandler(C2StreamService.Conflict.class)
    void conflict(
            C2StreamService.Conflict failure,
            HttpServletRequest request,
            HttpServletResponse response)
            throws IOException {
        ApiProblems.write(
                request, response, 409, failure.getMessage(), "Formal stream state conflict");
    }

    @ExceptionHandler(C2StreamService.NotEnrolled.class)
    void notEnrolled(HttpServletRequest request, HttpServletResponse response) throws IOException {
        ApiProblems.write(
                request,
                response,
                403,
                "C2_RECIPIENT_NOT_ENROLLED",
                "Formal stream recipient is not enrolled");
    }

    @ExceptionHandler(InvalidRequest.class)
    void invalid(HttpServletRequest request, HttpServletResponse response) throws IOException {
        ApiProblems.write(
                request, response, 400, "C2_INVALID_REQUEST", "Invalid formal stream request");
    }

    private static JsonNode body(HttpServletRequest request) {
        try {
            byte[] data = request.getInputStream().readNBytes(MAX_BODY + 1);
            if (data.length > MAX_BODY) throw new InvalidRequest();
            String text =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(data))
                            .toString();
            JsonNode object = JSON.readTree(text);
            if (object == null || !object.isObject()) throw new InvalidRequest();
            return object;
        } catch (IOException | tools.jackson.core.JacksonException invalid) {
            throw new InvalidRequest();
        }
    }

    private static void fields(JsonNode body, Set<String> expected) {
        if (!body.propertyNames().equals(expected)) throw new InvalidRequest();
    }

    private static String epoch(JsonNode body) {
        JsonNode node = body.get("epoch");
        if (!node.isString() || !node.stringValue().matches("[A-Za-z0-9._~-]{1,64}")) {
            throw new InvalidRequest();
        }
        return node.stringValue();
    }

    private static UUID snapshotId(JsonNode body) {
        JsonNode node = body.get("snapshotId");
        if (!node.isString()
                || !node.stringValue()
                        .matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new InvalidRequest();
        }
        return UUID.fromString(node.stringValue());
    }

    private static long number(JsonNode body, String name, long min, long max) {
        JsonNode node = body.get(name);
        if (!node.isIntegralNumber() || !node.canConvertToLong()) throw new InvalidRequest();
        long value = node.longValue();
        if (value < min || value > max) throw new InvalidRequest();
        return value;
    }

    private static final class InvalidRequest extends RuntimeException {}
}
