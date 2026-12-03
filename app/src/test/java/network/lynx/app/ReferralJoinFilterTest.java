package network.lynx.app;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/**
 * ReferralJoinFilter is the pure core of the "New Squad Member Joined" highlight banner:
 * picking the first unseen entry so a dismissed join never reappears on the next render.
 */
public class ReferralJoinFilterTest {

    private static UserRepository.ReferralJoin join(String pushId, boolean seen) {
        UserRepository.ReferralJoin j = new UserRepository.ReferralJoin();
        j.pushId = pushId;
        j.inviteeUsername = "Pioneer_" + pushId;
        j.seen = seen;
        return j;
    }

    @Test
    public void emptyList_returnsNull() {
        assertNull(ReferralJoinFilter.firstUnseen(new ArrayList<>()));
    }

    @Test
    public void nullList_returnsNull() {
        assertNull(ReferralJoinFilter.firstUnseen(null));
    }

    @Test
    public void allSeen_returnsNull() {
        List<UserRepository.ReferralJoin> joins = new ArrayList<>();
        joins.add(join("a", true));
        joins.add(join("b", true));
        assertNull(ReferralJoinFilter.firstUnseen(joins));
    }

    @Test
    public void oneUnseen_returnsIt() {
        List<UserRepository.ReferralJoin> joins = new ArrayList<>();
        joins.add(join("a", true));
        joins.add(join("b", false));
        joins.add(join("c", true));
        UserRepository.ReferralJoin result = ReferralJoinFilter.firstUnseen(joins);
        assertNotNull(result);
        assertEquals("b", result.pushId);
    }

    @Test
    public void multipleUnseen_returnsFirstInListOrder() {
        // UserRepository.attachUserListener() sorts recentReferralJoins newest-first before
        // this is ever called, so "first in list order" is "most recent unseen join".
        List<UserRepository.ReferralJoin> joins = new ArrayList<>();
        joins.add(join("newest", false));
        joins.add(join("older", false));
        UserRepository.ReferralJoin result = ReferralJoinFilter.firstUnseen(joins);
        assertNotNull(result);
        assertEquals("newest", result.pushId);
    }
}
