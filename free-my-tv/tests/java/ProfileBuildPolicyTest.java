package io.freemytv;

public final class ProfileBuildPolicyTest {
    public static void main(String[] args) {
        check(!ProfileBuildPolicy.checkpointDue(0), "cached titles are not new fetches");
        check(!ProfileBuildPolicy.checkpointDue(24), "no checkpoint before 25 new titles");
        check(ProfileBuildPolicy.checkpointDue(25), "checkpoint at 25 new titles");
        check(!ProfileBuildPolicy.checkpointDue(26), "don't rewrite at 26");
        check(ProfileBuildPolicy.checkpointDue(50), "checkpoint again at 50");
        long finished = 123_000L;
        check(ProfileBuildPolicy.nextTryAt(finished, false) == finished + 600_000L, "failed build retries in ten minutes");
        check(ProfileBuildPolicy.nextTryAt(finished, true) == finished + 86_400_000L, "nothing to publish waits a day");
        System.out.println("ProfileBuildPolicyTest: ok");
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
