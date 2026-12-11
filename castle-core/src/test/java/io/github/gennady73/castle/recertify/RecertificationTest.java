package io.github.gennady73.castle.recertify;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.policy.Profile;
import java.util.List;
import org.junit.jupiter.api.Test;

class RecertificationTest {

    private static final Catalog CATALOG = new Catalog(null, "prod", List.of(),
            List.of(new Catalog.Topic("orders.created.v1", "team-orders", 6, "internal"),
                    new Catalog.Topic("orders.payments.v1", "team-orders", 6, "secret")),
            List.of(), List.of(), List.of());

    private static final List<Grant> GRANTS = List.of(
            new Grant("orders-service", "team-orders", "topic", "orders.created.v1", "literal", List.of("Write"), "a"),
            new Grant("warehouse-service", "team-warehouse", "topic", "orders.created.v1", "literal", List.of("Read"), "b"),
            new Grant("warehouse-service", "team-warehouse", "topic", "orders.created.v1", "literal", List.of("Describe"), "b"),
            new Grant("warehouse-service", "team-warehouse", "group", "warehouse-group", "literal", List.of("Read"), "b"),
            new Grant("billing", "team-billing", "topic", "orders.payments.v1", "literal", List.of("Read"), "c"),
            new Grant("billing", "team-billing", "topic", "legacy.thing", "literal", List.of("Read"), "c"));

    @Test
    void grantsAreGroupedByTheTopicsOwnerWithoutTheOwnersOwnServices() {
        List<Recertification.TeamReview> reviews = Recertification.reviews(GRANTS, CATALOG, Profile.defaults());
        assertEquals(2, reviews.size());
        Recertification.TeamReview orders = reviews.get(0);
        assertEquals("team-orders", orders.team());
        assertEquals(List.of("billing", "warehouse-service"), orders.items().stream()
                .map(Recertification.Item::principal).sorted().toList());
        Recertification.Item w = orders.items().stream().filter(i -> i.principal().equals("warehouse-service")).findFirst().orElseThrow();
        assertEquals(List.of("Describe", "Read"), w.operations());
        assertEquals(List.of("warehouse-group"), w.groups());
        assertEquals(null, reviews.get(1).team()); // legacy.thing has no owner in the catalog
        assertEquals("Castle access recertification: topics without an owner", reviews.get(1).title());
    }

    @Test
    void theShortestClassificationPeriodSetsTheTeamsPeriod() {
        Profile p = Profile.fromYaml("recertify:\n  days: 120\n  byClassification: { secret: 30 }\n");
        assertEquals(30, Recertification.reviews(GRANTS, CATALOG, p).get(0).periodDays());
        assertEquals(90, Recertification.reviews(GRANTS, CATALOG, Profile.defaults()).get(0).periodDays());
    }

    @Test
    void periodsAreCappedAt365Days() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> Profile.fromYaml("recertify: { days: 3650 }\n"));
        assertTrue(e.getMessage().contains("1 to 365"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> Profile.fromYaml("recertify: { days: 0 }\n"));
        assertThrows(IllegalArgumentException.class,
                () -> Profile.fromYaml("recertify: { byClassification: { top-secret: 10 } }\n"));
        assertEquals(365, Profile.fromYaml("recertify: { days: 365 }\n").recertify().days());
    }

    @Test
    void theIssueBodyHasOneCheckboxPerGrantAndTheMarker() {
        String md = Recertification.markdown(Recertification.reviews(GRANTS, CATALOG, Profile.defaults()).get(0));
        assertTrue(md.startsWith("<!-- castle-recertify team=team-orders -->"), md);
        assertTrue(md.contains("- [ ] `warehouse-service` (team-warehouse): Describe, Read; group `warehouse-group`"), md);
        assertTrue(md.contains("**orders.payments.v1** (secret)"), md);
    }
}
