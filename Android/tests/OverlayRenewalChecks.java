package com.cooper.nosceisland;

// Run with the app classes and android.jar on the classpath.
public final class OverlayRenewalChecks {
    private static void expect(long actual, long expected) {
        if (actual != expected) throw new AssertionError(actual + " != " + expected);
    }

    public static void main(String[] args) {
        long start = 1_000_000L;
        long end = start + 300_000;
        expect(BenefitClient.renewalDelay(false, end, start, start), -1);
        expect(BenefitClient.renewalDelay(true, 0, start, start), -1);
        expect(BenefitClient.renewalDelay(true, end, start, start), 60_000);
        expect(BenefitClient.renewalDelay(true, end, start, end - 91_000), 1_000);
        expect(BenefitClient.renewalDelay(true, end, start, end - 90_000), 0);
        expect(BenefitClient.renewalDelay(true, end, 0, end + 1), 0);
        expect(BenefitClient.renewalDelay(true, start + 60_000, start, start), 30_000);
        expect(BenefitClient.renewalDelay(true, end + 300_000, end, end), 60_000);
        if (BenefitClient.needsRecovery(false, true, 0, start)
                || BenefitClient.needsRecovery(true, false, 0, start)
                || BenefitClient.needsRecovery(true, true, end, start)
                || !BenefitClient.needsRecovery(true, true, 0, start)
                || !BenefitClient.needsRecovery(true, true, end, end)
                || !BenefitClient.needsRecovery(true, true, end, end + 60_000)) {
            throw new AssertionError("Wake/reconnect must recheck expired or empty device grants");
        }
        System.out.println("Overlay device renewal checks passed");
    }
}
