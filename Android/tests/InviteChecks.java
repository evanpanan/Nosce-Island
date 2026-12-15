package com.cooper.nosceisland;

public final class InviteChecks {
    public static void main(String[] args) {
        String hash = BenefitClient.referralHash("test-device");
        if (!hash.matches("[0-9a-f]{64}") || !hash.equals(BenefitClient.referralHash("test-device"))
                || hash.equals(BenefitClient.referralHash("other")) || BenefitClient.referralHash(null) != null)
            throw new AssertionError("Invalid invitation device digest");
        if (!"https://island.nosce.xyz/invite?invite=012345abcdef".equals(BenefitClient.inviteLink("012345abcdef"))
                || !"https://island.nosce.xyz/#download".equals(BenefitClient.inviteLink(null))
                || BenefitClient.inviteLink("012345abcdef&extra") != null || BenefitClient.inviteLink("") != null)
            throw new AssertionError("Invalid invitation link");
        String pending = BenefitClient.invitationNotice("pending");
        String accepted = BenefitClient.invitationNotice("accepted");
        if (!pending.contains("Telegram") || pending.equals(accepted)
                || BenefitClient.invitationNotice("rejected").equals(accepted)
                || BenefitClient.invitationNotice("") != null)
            throw new AssertionError("Only accepted invitations should confirm an unlock");
        System.out.println("Invitation receipt and scoped device checks passed");
    }
}
