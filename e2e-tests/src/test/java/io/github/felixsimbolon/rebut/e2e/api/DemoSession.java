package io.github.felixsimbolon.rebut.e2e.api;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.util.HashMap;
import java.util.Map;

/**
 * One browser's cookies against the demo service: the session cookie and the XSRF-TOKEN cookie, which the page's
 * script copies into X-XSRF-TOKEN on every write. Reading /api/me first is what makes the server issue the token.
 */
final class DemoSession {

    private final Map<String, String> cookies = new HashMap<>();

    DemoSession() {
        remember(Rest.demo().get("/api/me"));
    }

    String csrfToken() {
        return cookies.get("XSRF-TOKEN");
    }

    /** A request that carries the cookies and, unless told otherwise, the matching CSRF header. */
    RequestSpecification request() {
        RequestSpecification request = Rest.demo().cookies(cookies);
        if (csrfToken() != null) {
            request.header("X-XSRF-TOKEN", csrfToken());
        }
        return request;
    }

    RequestSpecification requestWithoutCsrfHeader() {
        return Rest.demo().cookies(cookies);
    }

    Response get(String path, Object... pathParams) {
        return remember(request().get(path, pathParams));
    }

    Response post(String path, String body, Object... pathParams) {
        return remember(request().contentType(ContentType.JSON).body(body).post(path, pathParams));
    }

    Response postEmpty(String path, Object... pathParams) {
        return remember(request().post(path, pathParams));
    }

    private Response remember(Response response) {
        cookies.putAll(response.cookies());
        return response;
    }
}
