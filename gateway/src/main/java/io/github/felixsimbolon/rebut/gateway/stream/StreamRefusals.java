package io.github.felixsimbolon.rebut.gateway.stream;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import tools.jackson.databind.json.JsonMapper;

/** Answers a stream request that gets no stream, from inside the response's write function. */
public final class StreamRefusals {

    private static final JsonMapper JSON = new JsonMapper();

    private StreamRefusals() {
    }

    /** 503 with Retry-After: the client keeps polling, which stays fully supported. */
    public static void unavailable(HttpServletResponse response, String detail, Duration retryAfter) throws IOException {
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(Math.max(1, retryAfter.toSeconds())));
        Map<String, Object> problem = new LinkedHashMap<>();
        problem.put("title", HttpStatus.SERVICE_UNAVAILABLE.getReasonPhrase());
        problem.put("status", HttpStatus.SERVICE_UNAVAILABLE.value());
        problem.put("detail", detail);
        relay(response, HttpStatus.SERVICE_UNAVAILABLE.value(), JSON.writeValueAsString(problem));
    }

    static void relay(HttpServletResponse response, int status, String problemJson) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getOutputStream().write(problemJson.getBytes(StandardCharsets.UTF_8));
    }
}
