package bzn.cluster.room;

/** Luật ván cược mã hoá kết quả bằng một số nguyên để journal có thể phát lại. */
public interface RoundRules {
    int version();

    long bettingMillis();

    boolean accepts(int selection, long amount);

    int draw();

    long payout(BetIntent bet, int result);
}
