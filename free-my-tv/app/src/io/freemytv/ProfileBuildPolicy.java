package io.freemytv;

/** Checkpoint and retry timing for the on-TV profile build. */
final class ProfileBuildPolicy {
    static final long DAY = 86_400_000L;

    private ProfileBuildPolicy() {}

    static boolean checkpointDue(int newlyFetched) {
        return newlyFetched > 0 && newlyFetched % 25 == 0;
    }

    static long nextTryAt(long now, boolean nothingToPublish) {
        return now + (nothingToPublish ? DAY : 10 * 60_000L);
    }
}
