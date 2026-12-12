package io.github.gennady73.castle.atlassian;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

class AdfTest {

    @Test
    void convertsWhatCastleWrites() {
        String md = """
                <!-- castle-recertify team=team-orders -->
                ### Recertify **team-orders**

                Every 90 days the owner confirms. See [docs](https://example.com/d).

                **orders.created.v1** (internal)

                - [ ] `warehouse-service` (team-warehouse): Read
                - [x] `billing`: Read
                - plain item

                | Topic | Owner |
                |---|---|
                | `a.b` | team-a |

                ```yaml
                key: value
                ```
                """;
        JsonNode doc = Adf.fromMarkdown(md, true);
        assertEquals("doc", doc.path("type").asText());
        JsonNode c = doc.path("content");
        assertEquals("paragraph", c.get(0).path("type").asText());
        assertEquals("code", c.get(0).path("content").get(0).path("marks").get(0).path("type").asText());
        assertEquals("heading", c.get(1).path("type").asText());
        assertEquals(3, c.get(1).path("attrs").path("level").asInt());
        assertEquals("strong", c.get(1).path("content").get(1).path("marks").get(0).path("type").asText());
        assertEquals("link", c.get(2).path("content").get(1).path("marks").get(0).path("type").asText());
        assertEquals("taskList", c.get(4).path("type").asText());
        assertEquals("DONE", c.get(4).path("content").get(1).path("attrs").path("state").asText());
        assertEquals("bulletList", c.get(5).path("type").asText());
        assertEquals("table", c.get(6).path("type").asText());
        assertEquals("tableHeader", c.get(6).path("content").get(0).path("content").get(0).path("type").asText());
        assertEquals(2, c.get(6).path("content").size());
        assertEquals("codeBlock", c.get(7).path("type").asText());
        assertEquals("key: value", c.get(7).path("content").get(0).path("text").asText());

        String text = Adf.toText(doc);
        assertTrue(text.startsWith("castle-recertify team=team-orders\nRecertify team-orders"), text);
        assertTrue(text.contains("warehouse-service (team-warehouse): Read"), text);
    }

    @Test
    void textIgnoresRandomIdsSoTheSameMarkdownComparesEqual() {
        String md = "- [ ] a\n- [ ] b\n";
        assertEquals(Adf.toText(Adf.fromMarkdown(md, true)), Adf.toText(Adf.fromMarkdown(md, true)));
    }

    @Test
    void bulletsInsteadOfTasksWhenAsked() {
        JsonNode doc = Adf.fromMarkdown("- [ ] a\n", false);
        assertEquals("bulletList", doc.path("content").get(0).path("type").asText());
        assertTrue(Adf.toText(doc).contains("☐ a"));
    }
}
