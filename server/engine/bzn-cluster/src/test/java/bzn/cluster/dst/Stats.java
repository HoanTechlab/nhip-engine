package bzn.cluster.dst;

/** Số đếm của một lần chạy (cộng dồn qua nhiều seed để báo cáo độ phủ của kịch bản). */
final class Stats {
    long seeds;
    long steps;
    long bets;
    long held;
    long rejected;
    long excluded;
    long closed;
    long movedReplies;
    long fences;
    long handoffs;
    long lostAppends;
    long unknownAppends;
    long recoveriesFromSnapshot;
    long staleWalletCalls;
    long lateHoldsBlocked;
    long selfOrLostStops;
    long crashes;
    long partitions;

    void add(Stats o) {
        seeds += o.seeds;
        steps += o.steps;
        bets += o.bets;
        held += o.held;
        rejected += o.rejected;
        excluded += o.excluded;
        closed += o.closed;
        movedReplies += o.movedReplies;
        fences += o.fences;
        handoffs += o.handoffs;
        lostAppends += o.lostAppends;
        unknownAppends += o.unknownAppends;
        recoveriesFromSnapshot += o.recoveriesFromSnapshot;
        staleWalletCalls += o.staleWalletCalls;
        lateHoldsBlocked += o.lateHoldsBlocked;
        selfOrLostStops += o.selfOrLostStops;
        crashes += o.crashes;
        partitions += o.partitions;
    }

    @Override
    public String toString() {
        return String.format("seeds=%d steps=%d bets=%d (held=%d rejected=%d excluded=%d closed=%d) movedReplies=%d "
                        + "fences=%d handoffs=%d lostAppends=%d unknownAppends=%d snapshotRecoveries=%d "
                        + "staleOwnerWalletCalls=%d lateHoldsBlockedByTombstone=%d stops=%d crashes=%d partitions=%d",
                seeds, steps, bets, held, rejected, excluded, closed, movedReplies, fences, handoffs, lostAppends,
                unknownAppends, recoveriesFromSnapshot, staleWalletCalls, lateHoldsBlocked, selfOrLostStops, crashes,
                partitions);
    }
}
