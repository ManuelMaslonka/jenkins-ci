package com.maslonka.jenkins;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.stream.Collectors;

final class Urls {
    private Urls() {}

    static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    static String decode(String value) {
        try {
            return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            // A percent sign that belongs to the name.
            return value;
        }
    }

    static String encodePath(String path) {
        return Arrays.stream(path.split("/")).map(Urls::encode).collect(Collectors.joining("/"));
    }

    static String job(String path) {
        return Arrays.stream(path.split("/")).map(it -> "/job/" + encode(it)).collect(Collectors.joining());
    }

    /** {@code app/feature%2Fx} is shown as {@code app/feature/x}. */
    static String label(String path) {
        return decode(path);
    }

    /** The address of a server without a slash at the end, or null when it is not one. */
    static String server(String text) {
        String address = text.trim().replaceAll("/+$", "");
        try {
            URI uri = URI.create(address);
            boolean web = "http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme());
            boolean plain = uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null;
            return web && plain && uri.getHost() != null ? address : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
