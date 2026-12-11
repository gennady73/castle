package io.github.gennady73.castle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.gennady73.castle.approval.ApprovalResult;
import io.github.gennady73.castle.approval.Approvals;
import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.policy.Verdict;
import java.util.List;
import org.junit.jupiter.api.Test;

class ApprovalTest {

    private final Castle castle = new Castle();
    private final Catalog catalog = Fixtures.catalog();
    private final Verdict verdict = castle.check("w", Fixtures.warehouse(), Fixtures.profile(), catalog);

    @Test
    void teammateApprovalDoesNotSatisfyTheDataOwner() {
        ApprovalResult r = castle.approvals(verdict, new Approvals("wen", null, List.of("will")), catalog);
        assertEquals(ApprovalResult.Outcome.WAITING, r.outcome());
        assertTrue(r.messages().contains("Not counted, not a member of team-orders: will."), r.messages().toString());
    }

    @Test
    void dataOwnerApprovalMakesItMergeable() {
        ApprovalResult r = castle.approvals(verdict, new Approvals("wen", null, List.of("will", "olivia")), catalog);
        assertEquals(ApprovalResult.Outcome.MERGEABLE, r.outcome());
        assertEquals("olivia", r.items().get(0).satisfiedBy());
        assertTrue(r.messages().stream().anyMatch(m -> m.contains("will")), r.messages().toString());
    }

    @Test
    void requesterNeverCountsEvenWhenInTheRightTeam() {
        ApprovalResult r = castle.approvals(verdict, new Approvals("olivia", null, List.of("olivia")), catalog);
        assertEquals(ApprovalResult.Outcome.WAITING, r.outcome());
        assertTrue(r.messages().stream().anyMatch(m -> m.contains("requester")));
    }

    @Test
    void approvalsForAnotherModelVersionAreStale() {
        ApprovalResult r = castle.approvals(verdict, new Approvals("wen", "sha256:old", List.of("olivia")), catalog);
        assertEquals(ApprovalResult.Outcome.BLOCKED, r.outcome());
    }

    @Test
    void failedCheckBlocksRegardlessOfApprovals() {
        Verdict failed = castle.check("w", Fixtures.warehouse().replace("team-warehouse", "team-nobody"),
                Fixtures.profile(), catalog);
        ApprovalResult r = castle.approvals(failed, new Approvals("wen", null, List.of("olivia")), catalog);
        assertEquals(ApprovalResult.Outcome.BLOCKED, r.outcome());
    }

    @Test
    void levelFourNeedsAnIndependentApprovalAndSecurity() {
        Verdict v = castle.check("w", Fixtures.warehouse().replace("x-castle-classification: internal",
                "x-castle-classification: sensitive"), Fixtures.profile(), catalog);
        assertEquals(ApprovalResult.Outcome.WAITING,
                castle.approvals(v, new Approvals("wen", null, List.of("olivia")), catalog).outcome());
        assertEquals(ApprovalResult.Outcome.MERGEABLE,
                castle.approvals(v, new Approvals("wen", null, List.of("olivia", "sam")), catalog).outcome());
    }
}
