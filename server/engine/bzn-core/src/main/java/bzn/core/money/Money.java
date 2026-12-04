package bzn.core.money;

import java.util.Objects;

/**
 * Một lượng tiền theo đơn vị nhỏ nhất của loại tiền. Không bao giờ dùng số thực cho tiền.
 * Phép cộng/trừ kiểm tràn số và kiểm cùng loại tiền.
 */
public record Money(Currency currency, long amount) {

    public Money {
        Objects.requireNonNull(currency, "currency");
    }

    public static Money of(Currency currency, long amount) {
        return new Money(currency, amount);
    }

    public static Money zero(Currency currency) {
        return new Money(currency, 0);
    }

    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(currency, Math.addExact(amount, other.amount));
    }

    public Money minus(Money other) {
        requireSameCurrency(other);
        return new Money(currency, Math.subtractExact(amount, other.amount));
    }

    public Money negate() {
        return new Money(currency, Math.negateExact(amount));
    }

    public boolean isNegative() {
        return amount < 0;
    }

    public boolean isZero() {
        return amount == 0;
    }

    private void requireSameCurrency(Money other) {
        if (other.currency != currency) {
            throw new IllegalArgumentException("currency mismatch: " + currency + " vs " + other.currency);
        }
    }
}
