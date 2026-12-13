package io.github.gennady73.castle.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class HttpSchemaRegistryTest {

    @Test
    void interpretsTheConfluentAnswers() {
        assertEquals(SchemaRegistry.Result.COMPATIBLE,
                HttpSchemaRegistry.interpret(200, "{\"is_compatible\":true}").result());
        SchemaRegistry.Answer no = HttpSchemaRegistry.interpret(200,
                "{\"is_compatible\":false,\"messages\":[\"READER_FIELD_MISSING_DEFAULT_VALUE: currency\"]}");
        assertEquals(SchemaRegistry.Result.INCOMPATIBLE, no.result());
        assertEquals(List.of("READER_FIELD_MISSING_DEFAULT_VALUE: currency"), no.messages());
        assertEquals(SchemaRegistry.Result.NEW_SUBJECT,
                HttpSchemaRegistry.interpret(404, "{\"error_code\":40401,\"message\":\"Subject not found\"}").result());
        assertEquals(SchemaRegistry.Result.NEW_SUBJECT,
                HttpSchemaRegistry.interpret(404, "{\"error_code\":40402,\"message\":\"Version not found\"}").result());
        assertEquals(SchemaRegistry.Result.INCOMPATIBLE,
                HttpSchemaRegistry.interpret(422, "{\"error_code\":42201,\"message\":\"Invalid schema\"}").result());
        SchemaRegistry.Answer down = HttpSchemaRegistry.interpret(503, "Service Unavailable");
        assertEquals(SchemaRegistry.Result.UNAVAILABLE, down.result());
        assertEquals(List.of("HTTP 503"), down.messages());
        // A 404 without a registry error code is a wrong URL, not a new subject.
        assertEquals(SchemaRegistry.Result.UNAVAILABLE, HttpSchemaRegistry.interpret(404, "<html>").result());
    }

    @Test
    void postsToTheCompatibilityEndpointWithBasicAuth() throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            if (ex.getRequestMethod().equals("GET")) {
                byte[] v = "[1]".getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, v.length);
                ex.getResponseBody().write(v);
                ex.close();
                return;
            }
            seen.add(ex.getRequestMethod() + " " + ex.getRequestURI() + " "
                    + ex.getRequestHeaders().getFirst("Authorization") + " "
                    + new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] b = "{\"is_compatible\":true}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        try {
            HttpSchemaRegistry r = new HttpSchemaRegistry("http://127.0.0.1:" + server.getAddress().getPort()
                    + "/apis/ccompat/v7/", "u", "p");
            SchemaRegistry.Answer a = r.test(new Subjects.Subject("orders.created.v1-value", "orders.created.v1",
                    "AVRO", "{\"schemaType\":\"AVRO\",\"schema\":\"{}\"}", "/channels/x"));
            assertEquals(SchemaRegistry.Result.COMPATIBLE, a.result());
            assertEquals(1, seen.size());
            assertTrue(seen.get(0).startsWith("POST /apis/ccompat/v7/compatibility/subjects/orders.created.v1-value"
                    + "/versions/latest?verbose=true Basic dTpw {\"schemaType\""), seen.get(0));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void asksApicurioForTheReasonWhenItsCompatibilityAnswerHasNone() throws Exception {
        // Apicurio before 3.4 ignores verbose=true; its own API's dry run gives the causes.
        List<String> seen = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            seen.add(ex.getRequestMethod() + " " + ex.getRequestURI() + " " + body);
            boolean dryRun = ex.getRequestURI().getPath().startsWith("/apis/registry/v3/");
            byte[] b = (dryRun
                    ? "{\"causes\":[{\"description\":\"FIELD_NO_DEFAULT\",\"context\":\"/fields/2\"}],\"status\":400,"
                            + "\"name\":\"RuleViolationException\"}"
                    : "{\"is_compatible\":false}").getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(dryRun ? 400 : 200, b.length); // as Apicurio 3.3.4 answers
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        try {
            SchemaRegistry.Answer a = new HttpSchemaRegistry("http://127.0.0.1:" + server.getAddress().getPort()
                    + "/apis/ccompat/v7", null, null).test(new Subjects.Subject("orders created-value", "orders",
                    "AVRO", "{\"schemaType\":\"AVRO\",\"schema\":\"{\\\"type\\\":\\\"record\\\"}\"}", "/channels/x"));
            assertEquals(SchemaRegistry.Result.INCOMPATIBLE, a.result());
            assertEquals(List.of("FIELD_NO_DEFAULT at /fields/2"), a.messages());
            assertEquals(2, seen.size());
            assertEquals("POST /apis/registry/v3/groups/default/artifacts/orders%20created-value/versions?dryRun=true "
                    + "{\"content\":{\"content\":\"{\\\"type\\\":\\\"record\\\"}\",\"contentType\":\"application/json\"}}",
                    seen.get(1));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aConfluentRegistryWithoutAReasonKeepsTheDefaultMessage() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            byte[] b = "{\"is_compatible\":false}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        try {
            SchemaRegistry.Answer a = new HttpSchemaRegistry("http://127.0.0.1:" + server.getAddress().getPort(), null, null)
                    .test(new Subjects.Subject("s-value", "s", "AVRO", "{\"schema\":\"{}\"}", "/channels/x"));
            assertEquals(List.of(HttpSchemaRegistry.NO_REASON), a.messages());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void anUnreachableRegistryIsUnavailable() {
        SchemaRegistry.Answer a = new HttpSchemaRegistry("http://127.0.0.1:1", null, null)
                .test(new Subjects.Subject("s-value", "s", "JSON", "{}", "/channels/x"));
        assertEquals(SchemaRegistry.Result.UNAVAILABLE, a.result());
        assertTrue(a.messages().get(0).startsWith("cannot reach http://127.0.0.1:1: "), a.messages().toString());
        assertTrue(!a.messages().get(0).endsWith("null"), a.messages().toString());
    }

    @Test
    void aCompatibleAnswerForASubjectWithoutVersionsIsANewSubject() throws Exception {
        // Apicurio answers 200 {"is_compatible":true} for a subject it doesn't have.
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            boolean get = ex.getRequestMethod().equals("GET");
            byte[] b = (get ? "{\"error_code\":40401,\"message\":\"Subject not found\"}" : "{\"is_compatible\":true}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(get ? 404 : 200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        try {
            SchemaRegistry.Answer a = new HttpSchemaRegistry("http://127.0.0.1:" + server.getAddress().getPort(), null, null)
                    .test(new Subjects.Subject("s-value", "s", "JSON", "{}", "/channels/x"));
            assertEquals(SchemaRegistry.Result.NEW_SUBJECT, a.result());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aConnectionErrorWithoutAMessageStillSaysWhy() {
        assertEquals("connection refused", HttpSchemaRegistry.reason(new java.io.IOException(new java.net.ConnectException())));
        assertEquals("ClosedChannelException", HttpSchemaRegistry.reason(new java.nio.channels.ClosedChannelException()));
    }
}
