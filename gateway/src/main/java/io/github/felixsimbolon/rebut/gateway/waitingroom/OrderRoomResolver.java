package io.github.felixsimbolon.rebut.gateway.waitingroom;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Finds out which room, if any, a POST is for by reading {@code categoryId} from its body, then hands the same
 * bytes on to the proxy. It sits in front of routing because the proxy streams the servlet body and a route filter
 * cannot put back what it has read. It keys on the method only, not the path, so odd spellings of /orders cannot
 * slip past it; only the order route acts on the result. While no room is open it does nothing at all.
 */
@Component
class OrderRoomResolver extends OncePerRequestFilter {

    /** Request attribute holding the event id when the body's category belongs to an open room. */
    static final String EVENT_ATTRIBUTE = OrderRoomResolver.class.getName() + ".event";

    private final RoomDirectory directory;
    private final JsonMapper mapper;
    private final WaitingRoomProperties properties;

    OrderRoomResolver(RoomDirectory directory, JsonMapper mapper, WaitingRoomProperties properties) {
        this.directory = directory;
        this.mapper = mapper;
        this.properties = properties;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod()) || !directory.hasRooms();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long limit = properties.maxOrderBody().toBytes();
        byte[] body = request.getInputStream().readNBytes((int) limit + 1);
        if (body.length > limit) {
            response.setStatus(HttpStatus.CONTENT_TOO_LARGE.value());
            response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            response.getWriter().write("{\"title\":\"Content Too Large\",\"status\":413}");
            return;
        }
        String eventId = eventOf(body);
        if (eventId != null) {
            request.setAttribute(EVENT_ATTRIBUTE, eventId);
        }
        chain.doFilter(new CachedBodyRequest(request, body), response);
    }

    /** A body that is not JSON, or has no usable categoryId, is Order's to refuse; it is not for any room. */
    private String eventOf(byte[] body) {
        if (body.length == 0) {
            return null;
        }
        try {
            JsonNode category = mapper.readTree(body).path("categoryId");
            String canonical = category.isString() ? EventIds.canonical(category.stringValue()) : null;
            return canonical == null ? null : directory.eventOf(canonical);
        } catch (JacksonException e) {
            return null;
        }
    }

    private static final class CachedBodyRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream source = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public int read() {
                    return source.read();
                }

                @Override
                public int read(byte[] target, int offset, int length) {
                    return source.read(target, offset, length);
                }

                @Override
                public boolean isFinished() {
                    return source.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new IllegalStateException("Asynchronous reads are not supported");
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            String encoding = getCharacterEncoding();
            Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
            return new BufferedReader(new InputStreamReader(getInputStream(), charset));
        }
    }
}
