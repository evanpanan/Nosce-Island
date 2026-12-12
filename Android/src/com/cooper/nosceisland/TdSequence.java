package com.cooper.nosceisland;

final class TdSequence {
    private TdSequence() {}

    static int[] counts(double[] closes) {
        int[] result = new int[closes.length];
        int run = 0;
        for (int i = 4; i < closes.length; i++) {
            int direction = Double.compare(closes[i], closes[i - 4]);
            if (direction == 0 || Integer.signum(run) != direction) {
                run = direction;
            } else if (Math.abs(run) <= 13) {
                run += direction;
            }
            if (Math.abs(run) <= 13) result[i] = run;
        }
        return result;
    }

    static boolean isMilestone(int count) {
        int value = Math.abs(count);
        return value == 9 || value == 13;
    }

    static boolean shouldShow(int count, double spacingDp) {
        return count != 0 && (spacingDp >= 18 || isMilestone(count));
    }
}
